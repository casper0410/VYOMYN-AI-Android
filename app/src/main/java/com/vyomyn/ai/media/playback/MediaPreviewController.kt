package com.vyomyn.ai.media.playback

import android.content.Context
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
    fun syncMusic(doc: ProjectDocument) = Unit
    fun release()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ExoPlayerPreviewController(
    private val context: Context, private val montage: Boolean = false
) : MediaPreviewController {

    private var music: ExoPlayer? = null
    private var exoPlayer: ExoPlayer? = null
    private var lastPreparedSignature: String? = null
    private var orderedClips: List<VideoClip> = emptyList()

    private val _events = MutableStateFlow(PreviewPlaybackEvents())
    override val events: StateFlow<PreviewPlaybackEvents> = _events.asStateFlow()

    override val player: Player?
        get() = exoPlayer

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _events.value = _events.value.copy(isPlaying = isPlaying, ended = false)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _events.value = _events.value.copy(
                isBuffering = playbackState == Player.STATE_BUFFERING,
                ended = playbackState == Player.STATE_ENDED,
                isPlaying = if (playbackState == Player.STATE_ENDED) false else _events.value.isPlaying
            )
            if (playbackState == Player.STATE_ENDED) {
                exoPlayer?.playWhenReady = false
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
                if (montage) setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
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
        val signature = primary.joinToString("|") { c ->
            val a = assetsById[c.assetId]
            val proxy = proxyPathsByAssetId[c.assetId].orEmpty()
            "${c.id}:${c.assetId}:${a?.isMissing}:${a?.uriString}:${a?.managedCopyPath}:$proxy:${c.sourceStartUs}:${c.sourceEndUs}:${c.speed}:${c.speedRampPoints.size}:${c.muted}:${c.volume}"
        }
        if (signature == lastPreparedSignature && exoPlayer != null) return
        lastPreparedSignature = signature

        val p = ensurePlayer()
        val mediaItems = primary.mapNotNull { clip ->
            val asset = assetsById[clip.assetId] ?: return@mapNotNull null
            if (asset.isMissing) return@mapNotNull null
            val proxyPath = proxyPathsByAssetId[clip.assetId]?.takeIf { File(it).exists() && File(it).length() > 0L }
            val uri = when {
                proxyPath != null -> Uri.fromFile(File(proxyPath))
                !asset.managedCopyPath.isNullOrBlank() -> Uri.fromFile(File(asset.managedCopyPath))
                else -> Uri.parse(asset.uriString)
            }
            MediaItem.Builder()
                .setMediaId(clip.id)
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(clip.sourceStartUs)
                        .setEndPositionUs(clip.sourceEndUs)
                        .build()
                )
                .build()
        }

        if (mediaItems.isEmpty()) {
            p.clearMediaItems()
            _events.value = PreviewPlaybackEvents()
            return
        }

        val wasPlaying = p.isPlaying
        _events.value = _events.value.copy(errorMessage = null, ended = false)
        p.setMediaItems(mediaItems, /* resetPosition = */ true)
        p.prepare()
        if (preservePlayheadUs != null && preservePlayheadUs > 0L) {
            seekToTimelineUs(preservePlayheadUs, doc)
        } else {
            primary.firstOrNull()?.let { applyClipPlaybackParams(it) }
        }
        p.playWhenReady = wasPlaying
        if (montage) {
            val clip = doc.audioClips.singleOrNull { !it.muted } ?: return
            val asset = assetsById.getValue(clip.assetId)
            val uri = asset.managedCopyPath?.let { Uri.fromFile(File(it)) } ?: Uri.parse(asset.uriString)
            music = ExoPlayer.Builder(context).setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setTargetBufferBytes(2 * 1024 * 1024).build()).build()
            music?.apply {
                volume = clip.volume.coerceIn(0f, 1f)
                setMediaItem(MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionUs(clip.sourceStartUs)
                        .setEndPositionUs(clip.sourceEndUs).build()).build())
                prepare()
            }
        }
    }

    override fun seekToTimelineUs(timelineUs: Long, doc: ProjectDocument) {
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
            p.seekTo(targetIndex, sourceOffsetMs)
            applyClipPlaybackParams(clip)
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
        val p = exoPlayer ?: return
        if (play && p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0, 0L)
        }
        p.playWhenReady = play
    }

    override fun togglePlayPause(): Boolean {
        val p = exoPlayer ?: return false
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
        val p = exoPlayer ?: return 0L
        val idx = p.currentMediaItemIndex
        val clip = orderedClips.getOrNull(idx) ?: return 0L
        val sourceElapsedUs = p.currentPosition.coerceAtLeast(0L) * 1000L
        val timelineOffsetUs = TimelineTimeMap.sourceOffsetToEditOffsetUs(clip, sourceElapsedUs)
        return (clip.timelineStartUs + timelineOffsetUs).coerceIn(0L, doc.totalDurationUs.coerceAtLeast(0L))
    }

    // Music follows the video clock through clip changes, stalls and scrubs. Export uses the PCM mixer.
    override fun syncMusic(doc: ProjectDocument) {
        val audio = music ?: return
        val clip = doc.audioClips.single()
        val offset = currentTimelinePositionUs(doc) - clip.timelineStartUs
        val active = offset in 0 until clip.timelineDurationUs
        if (active && kotlin.math.abs(audio.currentPosition - offset / 1000) > 120) audio.seekTo(offset / 1000)
        audio.playWhenReady = active && exoPlayer?.isPlaying == true
    }

    override fun release() {
        runCatching { music?.release() }
        music = null
        runCatching {
            exoPlayer?.removeListener(playerListener)
            exoPlayer?.release()
        }
        exoPlayer = null
        lastPreparedSignature = null
        orderedClips = emptyList()
        _events.value = PreviewPlaybackEvents()
    }
}
