package com.vyomyn.ai.media.playback

import android.annotation.SuppressLint
import android.content.Context
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import com.vyomyn.ai.media.timeline.mediaRange
import com.vyomyn.ai.media.timeline.Media3CompositionCompiler
import androidx.media3.transformer.CompositionPlayer
import com.vyomyn.ai.ghost.sniper.SniperMotion
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.vyomyn.ai.domain.editing.TimelineTimeMap
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.VideoClip
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class PreviewPlaybackEvents(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val ended: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Isolated media preview interface supporting proxy-backed smooth preview, canonical TimelineTimeMap
 * seeking, frame stepping, playhead preservation across edits, and real ExoPlayer events (Audit E10, D2, P1).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
interface MediaPreviewController {
    val player: Player?
    val events: StateFlow<PreviewPlaybackEvents>
    fun prepareForProject(doc: ProjectDocument, proxyPathsByAssetId: Map<String, String> = emptyMap(), preservePlayheadUs: Long? = null)
    fun seekToTimelineUs(timelineUs: Long, doc: ProjectDocument)
    fun stepFrame(deltaFrames: Int, doc: ProjectDocument, currentTimelineUs: Long): Long
    fun setPlaying(play: Boolean)
    fun togglePlayPause(): Boolean
    fun applyClipPlaybackParams(clip: VideoClip)
    fun currentTimelinePositionUs(doc: ProjectDocument): Long
    fun setMontageAudio(file: File?, effect: androidx.media3.common.Effect? = null) = Unit
    fun release()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@SuppressLint("RestrictedApi")
class ExoPlayerPreviewController(
    private val context: Context, private val montage: Boolean = false
) : MediaPreviewController {

    private val transport by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var fadingOut = false

    // Only transport edges use a player gain ramp. All creative gain is in PCM.
    private fun ramp(p: Player, to: Float, done: () -> Unit = {}) {
        transport.removeCallbacksAndMessages(null)
        val from = p.volume
        fadingOut = to == 0f
        fun step(n: Int) {
            if (player !== p) return
            p.volume = from + (to-from)*n/6f
            if (n == 6) {
                fadingOut = false
                done()
            } else transport.postDelayed({ step(n+1) },5)
        }
        step(1)
    }

    private val automaticTransport get() = montage || mix != null
    private var mix: File? = null
    private var creative: androidx.media3.common.Effect? = null
    override fun setMontageAudio(file: File?, effect: androidx.media3.common.Effect?) {
        if (mix != file) lastPreparedSignature = null
        creative = effect
        mix = file
    }
    private var exoPlayer: ExoPlayer? = null
    private var compositionPlayer: CompositionPlayer? = null
    private var lastPreparedSignature: String? = null
    private var orderedClips: List<VideoClip> = emptyList()

    private val _events = MutableStateFlow(PreviewPlaybackEvents())
    override val events: StateFlow<PreviewPlaybackEvents> = _events.asStateFlow()

    override val player: Player?
        get() = compositionPlayer ?: exoPlayer

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (automaticTransport && isPlaying && !fadingOut) player?.let { p ->
                if (p.volume < 1f) ramp(p,1f)
            }
            _events.value = _events.value.copy(isPlaying = isPlaying, ended = false)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _events.value = _events.value.copy(
                isBuffering = playbackState == Player.STATE_BUFFERING,
                ended = playbackState == Player.STATE_ENDED,
                isPlaying = if (playbackState == Player.STATE_ENDED) false else _events.value.isPlaying
            )
            if (playbackState == Player.STATE_ENDED) {
                player?.playWhenReady = false
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _events.value = _events.value.copy(
                isPlaying = false,
                isBuffering = false,
                errorMessage = error.message ?: "Preview playback error"
            )
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        return exoPlayer ?: ExoPlayer.Builder(context)
            .apply {
                if (montage || mix != null) setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setTargetBufferBytes(16 * 1024 * 1024).build())
            }
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also {
                it.addListener(playerListener)
                exoPlayer = it
            }
    }

    override fun prepareForProject(
        doc: ProjectDocument,
        proxyPathsByAssetId: Map<String, String>,
        preservePlayheadUs: Long?
    ) {
        val primary = doc.videoClips
            .filter { it.trackIndex == 0 && !it.isFreezeFrame }
            .sortedBy { it.timelineStartUs }
        orderedClips = primary

        val assetsById = doc.assets.associateBy { it.id }
        // Signature includes asset URI, availability, managed copy, and proxy path so relinking or
        // proxy generation immediately refreshes playback (Audit D2, P1).
        val signature = primary.joinToString("|",prefix = "${doc.montagePlan?.revision == doc.revision}|") { c ->
            val a = assetsById[c.assetId]
            val proxy = proxyPathsByAssetId[c.assetId].orEmpty()
            "${c.id}:${c.assetId}:${a?.isMissing}:${a?.uriString}:${a?.managedCopyPath}:$proxy:${c.sourceStartUs}:${c.sourceEndUs}:${c.speed}:${c.speedRampPoints.size}:${c.muted}:${c.volume}"
        }
        if (signature == lastPreparedSignature && player != null) return
        lastPreparedSignature = signature
        if (SniperMotion.ramps(doc).isNotEmpty()) {
            val audio = requireNotNull(mix) { "Prepare the montage mix before playing the sniper timeline." }
            val compiled = Media3CompositionCompiler.compileForExport(doc, context,
                mixedAudioTrackFile = audio, creative = creative, montagePreview = true).getOrThrow()
            val wasPlaying = player?.isPlaying == true
            releasePlayers()
            val arranged = CompositionPlayer.Builder(context).build()
            compositionPlayer = arranged
            try {
                arranged.setComposition(compiled.composition)
                arranged.addListener(playerListener)
                arranged.prepare()
                if ((preservePlayheadUs ?: 0L) > 0) arranged.seekTo(requireNotNull(preservePlayheadUs) / 1_000)
                arranged.playWhenReady = wasPlaying
            } catch (failure: Throwable) {
                releasePlayers()
                throw failure
            }
            return
        }
        if (compositionPlayer != null) releasePlayers()
        val p = ensurePlayer()
        val mediaItems = primary.mapNotNull { clip ->
            val asset = assetsById[clip.assetId] ?: return@mapNotNull null
            if (asset.isMissing) return@mapNotNull null
            val proxyPath = proxyPathsByAssetId[clip.assetId]?.takeIf { doc.montagePlan?.revision != doc.revision && File(it).exists() && File(it).length() > 0L }
            val uri = when {
                proxyPath != null -> Uri.fromFile(File(proxyPath))
                !asset.managedCopyPath.isNullOrBlank() -> Uri.fromFile(File(asset.managedCopyPath))
                else -> Uri.parse(asset.uriString)
            }
            MediaItem.Builder()
                .setMediaId(clip.id)
                .setUri(uri)
                .setClippingConfiguration(clip.mediaRange())
                .build()
        }

        if (mediaItems.isEmpty()) {
            p.clearMediaItems()
            _events.value = PreviewPlaybackEvents()
            return
        }

        val wasPlaying = p.isPlaying
        _events.value = _events.value.copy(errorMessage = null, ended = false)
        val automatic = doc.montagePlan?.revision == doc.revision
        val wav = mix.takeIf { automatic }
        if (automatic || creative != null) p.setVideoEffects(listOfNotNull(creative.takeIf { automatic }))
        if (wav != null) {
            require(wav.length() > 44 && primary.size == mediaItems.size) { "Reopen montage to rebuild audio." }
            val factory = DefaultMediaSourceFactory(context)
            // One clock, one audio renderer, one focus owner. ClippingMediaSource
            // exposes a negative period offset for each independent source trim.
            val sources = mediaItems.mapIndexed { index, item ->
                val clip = primary[index]
                val audio = MediaItem.Builder().setUri(Uri.fromFile(wav))
                    .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(clip.timelineStartUs)
                        .setEndPositionUs(clip.timelineEndUs).build()).build()
                MergingMediaSource(true, false,
                    FilteringMediaSource(factory.createMediaSource(item), C.TRACK_TYPE_VIDEO),
                    factory.createMediaSource(audio))
            }
            p.setMediaSources(sources, true)
        } else {
            p.setMediaItems(mediaItems, true)
        }
        p.prepare()
        if (preservePlayheadUs != null && preservePlayheadUs > 0L) {
            seekToTimelineUs(preservePlayheadUs, doc)
        } else {
            primary.firstOrNull()?.let { applyClipPlaybackParams(it) }
        }
        p.playWhenReady = wasPlaying
    }

    override fun seekToTimelineUs(timelineUs: Long, doc: ProjectDocument) {
        compositionPlayer?.let {
            fun seek() {
                transport.removeCallbacksAndMessages(null)
                fadingOut = false
                it.seekTo(timelineUs.coerceIn(0L, doc.totalDurationUs) / 1_000L)
                if (it.isPlaying) ramp(it, 1f)
            }
            if (it.isPlaying) ramp(it, 0f, ::seek) else seek()
            return
        }
        val p = exoPlayer ?: return
        if (orderedClips.isEmpty()) return
        val targetIndex = orderedClips.indexOfFirst { clip ->
            timelineUs >= clip.timelineStartUs && timelineUs < clip.timelineEndUs
        }.takeIf { it >= 0 } ?: orderedClips.lastIndex

        val clip = orderedClips[targetIndex]
        val offsetInClipUs = (timelineUs - clip.timelineStartUs).coerceIn(0L, clip.timelineDurationUs)
        val sourceOffsetUs = TimelineTimeMap.editOffsetToSourceOffsetUs(clip, offsetInClipUs)
        val sourceOffsetMs = (sourceOffsetUs / 1000L).coerceIn(0L, (clip.sourceDurationUs / 1000L).coerceAtLeast(0L))

        if (targetIndex < p.mediaItemCount) {
            if (automaticTransport) {
                fun seek() {
                    transport.removeCallbacksAndMessages(null)
                    fadingOut = false
                    p.volume = 0f
                    p.seekTo(targetIndex,sourceOffsetMs)
                    if (p.isPlaying) ramp(p,1f)
                }
                if (p.isPlaying) ramp(p,0f,::seek) else seek()
            } else {
                p.seekTo(targetIndex, sourceOffsetMs)
                applyClipPlaybackParams(clip)
            }
        }
    }

    /**
     * Exact single-frame stepping (Audit E10) based on the active clip's real frame rate.
     */
    override fun stepFrame(deltaFrames: Int, doc: ProjectDocument, currentTimelineUs: Long): Long {
        setPlaying(false)
        val clip = orderedClips.find { currentTimelineUs in it.timelineStartUs..it.timelineEndUs }
            ?: orderedClips.firstOrNull()
        val fps = clip?.let { c -> doc.assets.find { it.id == c.assetId }?.frameRate }
            ?.coerceIn(15f, 120f) ?: 30f
        val frameUs = (1_000_000L / fps.toLong().coerceAtLeast(1L))
        val target = (currentTimelineUs + deltaFrames * frameUs).coerceIn(0L, doc.totalDurationUs.coerceAtLeast(0L))
        seekToTimelineUs(target, doc)
        return target
    }

    override fun setPlaying(play: Boolean) {
        val p = player ?: return
        if (play && p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0, 0L)
        }
        if (automaticTransport && !play && p.isPlaying) {
            ramp(p,0f) { p.pause() }
        } else {
            if (automaticTransport) {
                transport.removeCallbacksAndMessages(null)
                fadingOut = false
                if (play && !p.isPlaying) p.volume = 0f
                if (play && p.isPlaying) ramp(p,1f)
            }
            p.playWhenReady = play
        }
    }

    override fun togglePlayPause(): Boolean {
        val p = player ?: return false
        if (automaticTransport) {
            val play = fadingOut || !p.playWhenReady || p.playbackState == Player.STATE_ENDED
            setPlaying(play)
            return play
        }
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0, 0L)
            p.playWhenReady = true
            return true
        }
        val next = !p.playWhenReady
        p.playWhenReady = next
        return next
    }

    override fun applyClipPlaybackParams(clip: VideoClip) {
        val p = exoPlayer ?: return
        val sourcePosUs = p.currentPosition.coerceAtLeast(0L) * 1000L
        val spd = TimelineTimeMap.speedAtSourceOffsetUs(clip, sourcePosUs).coerceIn(0.25f, 4.0f)
        p.playbackParameters = PlaybackParameters(spd)
        p.volume = if (clip.muted) 0f else clip.volume.coerceIn(0f, 1f)
    }

    override fun currentTimelinePositionUs(doc: ProjectDocument): Long {
        compositionPlayer?.let { return (it.currentPosition * 1_000L).coerceIn(0L, doc.totalDurationUs) }
        val p = exoPlayer ?: return 0L
        val idx = p.currentMediaItemIndex
        val clip = orderedClips.getOrNull(idx) ?: return 0L
        val sourceElapsedUs = p.currentPosition.coerceAtLeast(0L) * 1000L
        val timelineOffsetUs = TimelineTimeMap.sourceOffsetToEditOffsetUs(clip, sourceElapsedUs)
        return (clip.timelineStartUs + timelineOffsetUs).coerceIn(0L, doc.totalDurationUs.coerceAtLeast(0L))
    }

    private fun releasePlayers() {
        transport.removeCallbacksAndMessages(null)
        fadingOut = false
        runCatching {
            player?.removeListener(playerListener)
            player?.release()
        }
        compositionPlayer = null
        exoPlayer = null
    }

    override fun release() {
        if (automaticTransport) transport.removeCallbacksAndMessages(null)
        fadingOut = false
        creative = null
        mix = null
        releasePlayers()
        lastPreparedSignature = null
        orderedClips = emptyList()
        _events.value = PreviewPlaybackEvents()
    }
}
