package com.vyomyn.ai.media.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.VideoClip
import java.io.File

/**
 * Isolated media preview interface so standard ExoPlayer playback or future verified
 * CompositionPlayer/custom compositor implementations can swap cleanly behind one contract.
 */
interface MediaPreviewController {
    val player: Player?
    fun prepareForProject(doc: ProjectDocument)
    fun seekToTimelineUs(timelineUs: Long, doc: ProjectDocument)
    fun setPlaying(play: Boolean)
    fun togglePlayPause(): Boolean
    fun applyClipPlaybackParams(clip: VideoClip)
    fun currentTimelinePositionUs(doc: ProjectDocument): Long
    fun release()
}

class ExoPlayerPreviewController(
    private val context: Context
) : MediaPreviewController {

    private var exoPlayer: ExoPlayer? = null
    private var lastPreparedSignature: String? = null
    private var orderedClips: List<VideoClip> = emptyList()

    override val player: Player?
        get() = exoPlayer

    private fun ensurePlayer(): ExoPlayer {
        return exoPlayer ?: ExoPlayer.Builder(context).build().also {
            exoPlayer = it
        }
    }

    override fun prepareForProject(doc: ProjectDocument) {
        val primary = doc.videoClips
            .filter { it.trackIndex == 0 && !it.isFreezeFrame }
            .sortedBy { it.timelineStartUs }
        orderedClips = primary

        val assetsById = doc.assets.associateBy { it.id }
        val signature = primary.joinToString("|") { c ->
            "${c.id}:${c.assetId}:${c.sourceStartUs}:${c.sourceEndUs}:${c.effectiveSpeed}:${c.muted}:${c.volume}"
        }
        if (signature == lastPreparedSignature && exoPlayer != null) return
        lastPreparedSignature = signature

        val p = ensurePlayer()
        val mediaItems = primary.mapNotNull { clip ->
            val asset = assetsById[clip.assetId] ?: return@mapNotNull null
            if (asset.isMissing) return@mapNotNull null
            val uri = if (!asset.managedCopyPath.isNullOrBlank()) {
                Uri.fromFile(File(asset.managedCopyPath))
            } else {
                Uri.parse(asset.uriString)
            }
            MediaItem.Builder()
                .setMediaId(clip.id)
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.sourceStartUs / 1000L)
                        .setEndPositionMs(clip.sourceEndUs / 1000L)
                        .build()
                )
                .build()
        }

        if (mediaItems.isEmpty()) {
            p.clearMediaItems()
            return
        }

        val wasPlaying = p.isPlaying
        p.setMediaItems(mediaItems, /* resetPosition = */ true)
        p.prepare()
        primary.firstOrNull()?.let { applyClipPlaybackParams(it) }
        p.playWhenReady = wasPlaying
    }

    override fun seekToTimelineUs(timelineUs: Long, doc: ProjectDocument) {
        val p = exoPlayer ?: return
        if (orderedClips.isEmpty()) return
        val targetIndex = orderedClips.indexOfFirst { clip ->
            timelineUs >= clip.timelineStartUs && timelineUs < clip.timelineEndUs
        }.takeIf { it >= 0 } ?: orderedClips.lastIndex

        val clip = orderedClips[targetIndex]
        val offsetInClipUs = (timelineUs - clip.timelineStartUs).coerceAtLeast(0L)
        val sourceOffsetMs = ((offsetInClipUs * clip.effectiveSpeed).toLong() / 1000L)
            .coerceIn(0L, (clip.sourceDurationUs / 1000L).coerceAtLeast(0L))

        if (targetIndex < p.mediaItemCount) {
            p.seekTo(targetIndex, sourceOffsetMs)
            applyClipPlaybackParams(clip)
        }
    }

    override fun setPlaying(play: Boolean) {
        exoPlayer?.playWhenReady = play
    }

    override fun togglePlayPause(): Boolean {
        val p = exoPlayer ?: return false
        val next = !p.isPlaying
        p.playWhenReady = next
        return next
    }

    override fun applyClipPlaybackParams(clip: VideoClip) {
        val p = exoPlayer ?: return
        p.playbackParameters = PlaybackParameters(clip.effectiveSpeed.coerceIn(0.25f, 4.0f))
        p.volume = if (clip.muted) 0f else clip.volume.coerceIn(0f, 1f)
    }

    override fun currentTimelinePositionUs(doc: ProjectDocument): Long {
        val p = exoPlayer ?: return 0L
        val idx = p.currentMediaItemIndex
        val clip = orderedClips.getOrNull(idx) ?: return 0L
        val sourceElapsedUs = p.currentPosition.coerceAtLeast(0L) * 1000L
        val timelineOffsetUs = (sourceElapsedUs / clip.effectiveSpeed).toLong()
        return (clip.timelineStartUs + timelineOffsetUs).coerceIn(0L, doc.totalDurationUs.coerceAtLeast(0L))
    }

    override fun release() {
        runCatching { exoPlayer?.release() }
        exoPlayer = null
        lastPreparedSignature = null
        orderedClips = emptyList()
    }
}
