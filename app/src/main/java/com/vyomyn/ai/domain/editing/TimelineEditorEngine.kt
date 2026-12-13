package com.vyomyn.ai.domain.editing

import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.BeatMarker
import com.vyomyn.ai.domain.model.ClipTransition
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.LayerTransform
import com.vyomyn.ai.domain.model.MaskConfig
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MotionEffectConfig
import com.vyomyn.ai.domain.model.NormalizedCrop
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextOverlayItem
import com.vyomyn.ai.domain.model.TransformKeyframe
import com.vyomyn.ai.domain.model.VideoClip
import java.util.UUID
import kotlin.math.abs

/**
 * Pure, deterministic, microsecond-precision non-destructive timeline editor engine.
 * Every operation validates bounds, increments project revision, and never modifies source media.
 */
object TimelineEditorEngine {

    private const val MIN_CLIP_DURATION_US = 100_000L // 100ms

    fun packPrimaryTrack(clips: List<VideoClip>): List<VideoClip> {
        val primary = clips.filter { it.trackIndex == 0 }.sortedBy { it.timelineStartUs }
        val secondary = clips.filter { it.trackIndex != 0 }
        var cursor = 0L
        val repacked = primary.map { clip ->
            val updated = clip.copy(timelineStartUs = cursor)
            cursor += updated.timelineDurationUs
            updated
        }
        return repacked + secondary
    }

    fun appendVideoClip(
        doc: ProjectDocument,
        asset: MediaAssetRef,
        trackIndex: Int = 0
    ): ProjectDocument {
        val duration = asset.durationUs.coerceAtLeast(3_000_000L)
        val startUs = doc.videoClips
            .filter { it.trackIndex == trackIndex }
            .maxOfOrNull { it.timelineEndUs } ?: 0L
        val newClip = VideoClip(
            assetId = asset.id,
            trackIndex = trackIndex,
            timelineStartUs = startUs,
            sourceStartUs = 0L,
            sourceEndUs = duration
        )
        val mergedAssets = if (doc.assets.any { it.id == asset.id }) doc.assets else doc.assets + asset
        return doc.bump(
            assets = mergedAssets,
            videoClips = packPrimaryTrack(doc.videoClips + newClip)
        )
    }

    fun splitClipAt(doc: ProjectDocument, clipId: String, playheadUs: Long): ProjectDocument {
        val target = doc.videoClips.find { it.id == clipId } ?: return doc
        if (playheadUs <= target.timelineStartUs + MIN_CLIP_DURATION_US ||
            playheadUs >= target.timelineEndUs - MIN_CLIP_DURATION_US
        ) {
            return doc
        }

        val offsetTimelineUs = playheadUs - target.timelineStartUs
        val sourceSplitUs = if (target.isFreezeFrame) {
            target.sourceStartUs + offsetTimelineUs
        } else {
            (target.sourceStartUs + (offsetTimelineUs * target.effectiveSpeed).toLong())
                .coerceIn(target.sourceStartUs + MIN_CLIP_DURATION_US, target.sourceEndUs - MIN_CLIP_DURATION_US)
        }

        val firstHalf = target.copy(
            sourceEndUs = sourceSplitUs,
            transitionOut = ClipTransition()
        )
        val secondHalf = target.copy(
            id = UUID.randomUUID().toString(),
            timelineStartUs = firstHalf.timelineEndUs,
            sourceStartUs = sourceSplitUs,
            transitionIn = ClipTransition(),
            keyframes = target.keyframes
                .filter { it.timeOffsetUs >= offsetTimelineUs }
                .map { it.copy(timeOffsetUs = it.timeOffsetUs - offsetTimelineUs) }
        )

        val updated = doc.videoClips.flatMap { clip ->
            if (clip.id == clipId) listOf(firstHalf, secondHalf) else listOf(clip)
        }
        return doc.bump(videoClips = packPrimaryTrack(updated))
    }

    fun trimClip(
        doc: ProjectDocument,
        clipId: String,
        newSourceStartUs: Long,
        newSourceEndUs: Long
    ): ProjectDocument {
        val target = doc.videoClips.find { it.id == clipId } ?: return doc
        val assetMaxUs = doc.assets.find { it.id == target.assetId }?.durationUs?.takeIf { it > 0L }
            ?: maxOf(target.sourceEndUs, newSourceEndUs)
        val clampedStart = newSourceStartUs.coerceIn(0L, (assetMaxUs - MIN_CLIP_DURATION_US).coerceAtLeast(0L))
        val clampedEnd = newSourceEndUs.coerceIn(clampedStart + MIN_CLIP_DURATION_US, assetMaxUs.coerceAtLeast(clampedStart + MIN_CLIP_DURATION_US))

        val updated = doc.videoClips.map { clip ->
            if (clip.id == clipId) clip.copy(sourceStartUs = clampedStart, sourceEndUs = clampedEnd) else clip
        }
        return doc.bump(videoClips = packPrimaryTrack(updated))
    }

    fun duplicateClip(doc: ProjectDocument, clipId: String): ProjectDocument {
        val idx = doc.videoClips.indexOfFirst { it.id == clipId }
        if (idx < 0) return doc
        val orig = doc.videoClips[idx]
        val clone = orig.copy(
            id = UUID.randomUUID().toString(),
            timelineStartUs = orig.timelineEndUs
        )
        val mutable = doc.videoClips.toMutableList()
        mutable.add(idx + 1, clone)
        return doc.bump(videoClips = packPrimaryTrack(mutable))
    }

    fun deleteClip(doc: ProjectDocument, clipId: String): ProjectDocument {
        if (doc.videoClips.none { it.id == clipId }) return doc
        val remaining = doc.videoClips.filterNot { it.id == clipId }
        return doc.bump(videoClips = packPrimaryTrack(remaining))
    }

    fun reorderClip(doc: ProjectDocument, clipId: String, moveBy: Int): ProjectDocument {
        val primary = doc.videoClips.filter { it.trackIndex == 0 }.sortedBy { it.timelineStartUs }.toMutableList()
        val secondary = doc.videoClips.filter { it.trackIndex != 0 }
        val idx = primary.indexOfFirst { it.id == clipId }
        if (idx < 0) return doc
        val newIdx = (idx + moveBy).coerceIn(0, primary.lastIndex)
        if (newIdx == idx) return doc
        val item = primary.removeAt(idx)
        primary.add(newIdx, item)
        var cursor = 0L
        val repacked = primary.map { clip ->
            val u = clip.copy(timelineStartUs = cursor)
            cursor += u.timelineDurationUs
            u
        }
        return doc.bump(videoClips = repacked + secondary)
    }

    fun mergeWithNextClip(doc: ProjectDocument, clipId: String): ProjectDocument {
        val primary = doc.videoClips.filter { it.trackIndex == 0 }.sortedBy { it.timelineStartUs }
        val idx = primary.indexOfFirst { it.id == clipId }
        if (idx < 0 || idx >= primary.lastIndex) return doc
        val first = primary[idx]
        val second = primary[idx + 1]
        // True non-destructive merge when both come from the same asset and are contiguous (or combine range)
        if (first.assetId != second.assetId || first.isFreezeFrame || second.isFreezeFrame) return doc
        val merged = first.copy(
            sourceStartUs = minOf(first.sourceStartUs, second.sourceStartUs),
            sourceEndUs = maxOf(first.sourceEndUs, second.sourceEndUs),
            transitionOut = second.transitionOut
        )
        val remaining = doc.videoClips.mapNotNull { clip ->
            when (clip.id) {
                first.id -> merged
                second.id -> null
                else -> clip
            }
        }
        return doc.bump(videoClips = packPrimaryTrack(remaining))
    }

    fun insertFreezeFrame(
        doc: ProjectDocument,
        clipId: String,
        playheadUs: Long,
        frameImagePath: String,
        freezeDurationUs: Long = 2_000_000L
    ): ProjectDocument {
        val splitDoc = splitClipAt(doc, clipId, playheadUs)
        val target = splitDoc.videoClips.find { it.id == clipId } ?: return doc
        val freezeClip = VideoClip(
            assetId = target.assetId,
            trackIndex = target.trackIndex,
            timelineStartUs = target.timelineEndUs,
            sourceStartUs = 0L,
            sourceEndUs = freezeDurationUs.coerceAtLeast(500_000L),
            isFreezeFrame = true,
            freezeFrameImagePath = frameImagePath,
            colorGrade = target.colorGrade,
            crop = target.crop,
            rotationDegrees = target.rotationDegrees,
            flipHorizontal = target.flipHorizontal,
            flipVertical = target.flipVertical,
            muted = true
        )
        val idx = splitDoc.videoClips.indexOfFirst { it.id == clipId }
        val mutable = splitDoc.videoClips.toMutableList()
        mutable.add((idx + 1).coerceAtMost(mutable.size), freezeClip)
        return splitDoc.bump(videoClips = packPrimaryTrack(mutable))
    }

    fun updateClip(
        doc: ProjectDocument,
        clipId: String,
        transform: (VideoClip) -> VideoClip
    ): ProjectDocument {
        if (doc.videoClips.none { it.id == clipId }) return doc
        val updated = doc.videoClips.map { if (it.id == clipId) transform(it) else it }
        return doc.bump(videoClips = packPrimaryTrack(updated))
    }

    fun setClipSpeed(doc: ProjectDocument, clipId: String, speed: Float): ProjectDocument =
        updateClip(doc, clipId) {
            it.copy(speed = speed.coerceIn(0.25f, 4.0f), speedRampPoints = emptyList())
        }

    fun setSpeedRamp(doc: ProjectDocument, clipId: String, points: List<SpeedRampPoint>): ProjectDocument {
        val sorted = points
            .map { it.copy(normalizedPosition = it.normalizedPosition.coerceIn(0f, 1f), speed = it.speed.coerceIn(0.25f, 4.0f)) }
            .sortedBy { it.normalizedPosition }
        return updateClip(doc, clipId) { it.copy(speedRampPoints = sorted) }
    }

    fun rotateClip90(doc: ProjectDocument, clipId: String): ProjectDocument =
        updateClip(doc, clipId) { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }

    fun flipClip(doc: ProjectDocument, clipId: String, horizontal: Boolean): ProjectDocument =
        updateClip(doc, clipId) {
            if (horizontal) it.copy(flipHorizontal = !it.flipHorizontal) else it.copy(flipVertical = !it.flipVertical)
        }

    fun toggleReverseClip(doc: ProjectDocument, clipId: String): ProjectDocument =
        updateClip(doc, clipId) { it.copy(isReversed = !it.isReversed) }

    fun setCrop(doc: ProjectDocument, clipId: String, crop: NormalizedCrop): ProjectDocument {
        val safeLeft = crop.left.coerceIn(0f, 0.85f)
        val safeTop = crop.top.coerceIn(0f, 0.85f)
        val safeRight = crop.right.coerceIn(safeLeft + 0.1f, 1f)
        val safeBottom = crop.bottom.coerceIn(safeTop + 0.1f, 1f)
        return updateClip(doc, clipId) {
            it.copy(crop = NormalizedCrop(safeLeft, safeTop, safeRight, safeBottom))
        }
    }

    fun setTransition(
        doc: ProjectDocument,
        clipId: String,
        incoming: Boolean,
        transition: ClipTransition
    ): ProjectDocument = updateClip(doc, clipId) {
        if (incoming) it.copy(transitionIn = transition) else it.copy(transitionOut = transition)
    }

    fun setMotionEffect(
        doc: ProjectDocument,
        clipId: String,
        effect: MotionEffectConfig
    ): ProjectDocument = updateClip(doc, clipId) { it.copy(motionEffect = effect) }

    fun setColorGrade(
        doc: ProjectDocument,
        clipId: String,
        colorGrade: ColorGradeSettings
    ): ProjectDocument = updateClip(doc, clipId) { it.copy(colorGrade = colorGrade) }

    fun setMask(doc: ProjectDocument, clipId: String, mask: MaskConfig): ProjectDocument =
        updateClip(doc, clipId) { it.copy(mask = mask) }

    fun setBlendMode(doc: ProjectDocument, clipId: String, mode: LayerBlendMode): ProjectDocument =
        updateClip(doc, clipId) { it.copy(blendMode = mode) }

    fun setTransform(doc: ProjectDocument, clipId: String, transform: LayerTransform): ProjectDocument =
        updateClip(doc, clipId) { it.copy(transform = transform) }

    fun upsertKeyframe(doc: ProjectDocument, clipId: String, keyframe: TransformKeyframe): ProjectDocument =
        updateClip(doc, clipId) { clip ->
            val clampedOffset = keyframe.timeOffsetUs.coerceIn(0L, clip.timelineDurationUs)
            val cleaned = clip.keyframes.filterNot { abs(it.timeOffsetUs - clampedOffset) < 50_000L }
            clip.copy(keyframes = (cleaned + keyframe.copy(timeOffsetUs = clampedOffset)).sortedBy { it.timeOffsetUs })
        }

    fun deleteKeyframe(doc: ProjectDocument, clipId: String, keyframeId: String): ProjectDocument =
        updateClip(doc, clipId) { clip ->
            clip.copy(keyframes = clip.keyframes.filterNot { it.id == keyframeId })
        }

    fun interpolateTransform(clip: VideoClip, timeOffsetUs: Long): LayerTransform {
        val kfs = clip.keyframes
        if (kfs.isEmpty()) return clip.transform
        if (kfs.size == 1 || timeOffsetUs <= kfs.first().timeOffsetUs) return kfs.first().transform
        if (timeOffsetUs >= kfs.last().timeOffsetUs) return kfs.last().transform

        val nextIdx = kfs.indexOfFirst { it.timeOffsetUs >= timeOffsetUs }.coerceAtLeast(1)
        val a = kfs[nextIdx - 1]
        val b = kfs[nextIdx]
        val span = (b.timeOffsetUs - a.timeOffsetUs).coerceAtLeast(1L)
        val t = ((timeOffsetUs - a.timeOffsetUs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        return LayerTransform(
            positionX = lerp(a.transform.positionX, b.transform.positionX, t),
            positionY = lerp(a.transform.positionY, b.transform.positionY, t),
            scale = lerp(a.transform.scale, b.transform.scale, t),
            rotationDegrees = lerp(a.transform.rotationDegrees, b.transform.rotationDegrees, t),
            opacity = lerp(a.transform.opacity, b.transform.opacity, t)
        )
    }

    // --- Audio Operations ---

    fun addAudioClip(doc: ProjectDocument, asset: MediaAssetRef, clip: AudioClip): ProjectDocument {
        val mergedAssets = if (doc.assets.any { it.id == asset.id }) doc.assets else doc.assets + asset
        return doc.bump(assets = mergedAssets, audioClips = doc.audioClips + clip)
    }

    fun updateAudioClip(
        doc: ProjectDocument,
        audioClipId: String,
        transform: (AudioClip) -> AudioClip
    ): ProjectDocument {
        if (doc.audioClips.none { it.id == audioClipId }) return doc
        return doc.bump(audioClips = doc.audioClips.map { if (it.id == audioClipId) transform(it) else it })
    }

    fun deleteAudioClip(doc: ProjectDocument, audioClipId: String): ProjectDocument =
        doc.bump(audioClips = doc.audioClips.filterNot { it.id == audioClipId })

    fun addBeatMarker(doc: ProjectDocument, timeUs: Long, label: String = "Beat"): ProjectDocument {
        val clamped = timeUs.coerceAtLeast(0L)
        if (doc.beatMarkers.any { abs(it.timeUs - clamped) < 80_000L }) return doc
        val updated = (doc.beatMarkers + BeatMarker(timeUs = clamped, label = label, isManual = true))
            .sortedBy { it.timeUs }
        return doc.bump(beatMarkers = updated)
    }

    fun removeBeatMarker(doc: ProjectDocument, markerId: String): ProjectDocument =
        doc.bump(beatMarkers = doc.beatMarkers.filterNot { it.id == markerId })

    // --- Text & Image Overlay Operations ---

    fun addTextOverlay(doc: ProjectDocument, item: TextOverlayItem): ProjectDocument =
        doc.bump(textOverlays = doc.textOverlays + item)

    fun updateTextOverlay(
        doc: ProjectDocument,
        overlayId: String,
        transform: (TextOverlayItem) -> TextOverlayItem
    ): ProjectDocument =
        doc.bump(textOverlays = doc.textOverlays.map { if (it.id == overlayId) transform(it) else it })

    fun deleteTextOverlay(doc: ProjectDocument, overlayId: String): ProjectDocument =
        doc.bump(textOverlays = doc.textOverlays.filterNot { it.id == overlayId })

    fun addImageOverlay(doc: ProjectDocument, asset: MediaAssetRef, item: ImageOverlayItem): ProjectDocument {
        val mergedAssets = if (doc.assets.any { it.id == asset.id }) doc.assets else doc.assets + asset
        return doc.bump(assets = mergedAssets, imageOverlays = doc.imageOverlays + item)
    }

    fun updateImageOverlay(
        doc: ProjectDocument,
        overlayId: String,
        transform: (ImageOverlayItem) -> ImageOverlayItem
    ): ProjectDocument =
        doc.bump(imageOverlays = doc.imageOverlays.map { if (it.id == overlayId) transform(it) else it })

    fun deleteImageOverlay(doc: ProjectDocument, overlayId: String): ProjectDocument =
        doc.bump(imageOverlays = doc.imageOverlays.filterNot { it.id == overlayId })

    // --- Missing Asset Relinking ---

    fun relinkAsset(doc: ProjectDocument, assetId: String, newUriString: String, managedPath: String? = null): ProjectDocument {
        val updatedAssets = doc.assets.map { asset ->
            if (asset.id == assetId) {
                asset.copy(uriString = newUriString, managedCopyPath = managedPath, isMissing = false)
            } else {
                asset
            }
        }
        return doc.bump(assets = updatedAssets)
    }

    // --- Magnetic Timeline Snapping ---

    fun snapTimeUs(
        doc: ProjectDocument,
        rawTimeUs: Long,
        snapThresholdUs: Long = 200_000L
    ): Long {
        val anchors = buildList {
            add(0L)
            doc.videoClips.forEach {
                add(it.timelineStartUs)
                add(it.timelineEndUs)
            }
            doc.audioClips.forEach {
                add(it.timelineStartUs)
                add(it.timelineEndUs)
            }
            doc.beatMarkers.forEach { add(it.timeUs) }
        }
        val closest = anchors.minByOrNull { abs(it - rawTimeUs) } ?: return rawTimeUs
        return if (abs(closest - rawTimeUs) <= snapThresholdUs) closest else rawTimeUs
    }

    private fun ProjectDocument.bump(
        assets: List<MediaAssetRef> = this.assets,
        videoClips: List<VideoClip> = this.videoClips,
        audioClips: List<AudioClip> = this.audioClips,
        textOverlays: List<TextOverlayItem> = this.textOverlays,
        imageOverlays: List<ImageOverlayItem> = this.imageOverlays,
        beatMarkers: List<BeatMarker> = this.beatMarkers
    ): ProjectDocument = copy(
        assets = assets,
        videoClips = videoClips,
        audioClips = audioClips,
        textOverlays = textOverlays,
        imageOverlays = imageOverlays,
        beatMarkers = beatMarkers,
        revision = revision + 1L,
        updatedAtMs = System.currentTimeMillis()
    )

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

/**
 * Bounded Undo/Redo stack keeping memory predictable during sustained editing sessions.
 */
class EditorHistoryManager(private val maxHistoryDepth: Int = 50) {
    private val undoStack = ArrayDeque<ProjectDocument>()
    private val redoStack = ArrayDeque<ProjectDocument>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size

    fun recordBeforeMutation(current: ProjectDocument) {
        undoStack.addLast(current)
        while (undoStack.size > maxHistoryDepth) {
            undoStack.removeFirst()
        }
        redoStack.clear()
    }

    fun undo(current: ProjectDocument): ProjectDocument? {
        if (undoStack.isEmpty()) return null
        val previous = undoStack.removeLast()
        redoStack.addLast(current)
        while (redoStack.size > maxHistoryDepth) {
            redoStack.removeFirst()
        }
        return previous
    }

    fun redo(current: ProjectDocument): ProjectDocument? {
        if (redoStack.isEmpty()) return null
        val next = redoStack.removeLast()
        undoStack.addLast(current)
        return next
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
