package com.vyomyn.ai

import com.vyomyn.ai.domain.editing.EditorHistoryManager
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.ClipTransition
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.LayerTransform
import com.vyomyn.ai.domain.model.MaskConfig
import com.vyomyn.ai.domain.model.MaskShape
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MotionEffectConfig
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.NormalizedCrop
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextOverlayItem
import com.vyomyn.ai.domain.model.TransformKeyframe
import com.vyomyn.ai.domain.model.TransitionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineEditorEngineTest {

    private fun sampleVideoAsset(id: String = "v1", durationUs: Long = 10_000_000L): MediaAssetRef =
        MediaAssetRef(
            id = id,
            displayName = "RankClip.mp4",
            uriString = "content://media/external/video/1",
            kind = MediaAssetKind.VIDEO,
            durationUs = durationUs,
            width = 1920,
            height = 1080,
            frameRate = 60f,
            sizeBytes = 25_000_000L
        )

    @Test
    fun splitTrimMergeDuplicateReorderAndDelete_preserveNonDestructivePrecision() {
        val asset = sampleVideoAsset()
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "Rank Edit"), asset)
        assertEquals(1, doc.videoClips.size)
        assertEquals(10_000_000L, doc.totalDurationUs)

        // Split at 4 seconds
        val clipId = doc.videoClips.first().id
        doc = TimelineEditorEngine.splitClipAt(doc, clipId, 4_000_000L)
        assertEquals(2, doc.videoClips.size)
        assertEquals(4_000_000L, doc.videoClips[0].timelineDurationUs)
        assertEquals(6_000_000L, doc.videoClips[1].timelineDurationUs)
        assertEquals(10_000_000L, doc.totalDurationUs)

        // Reorder second clip before first
        val secondId = doc.videoClips[1].id
        doc = TimelineEditorEngine.reorderClip(doc, secondId, -1)
        assertEquals(secondId, doc.videoClips[0].id)
        assertEquals(0L, doc.videoClips[0].timelineStartUs)
        assertEquals(6_000_000L, doc.videoClips[1].timelineStartUs)

        // Merge contiguous clips from same asset
        doc = TimelineEditorEngine.mergeWithNextClip(doc, doc.videoClips[0].id)
        assertEquals(1, doc.videoClips.size)
        assertEquals(10_000_000L, doc.videoClips.first().timelineDurationUs)

        // Trim clip to 2s..7s
        val mergedId = doc.videoClips.first().id
        doc = TimelineEditorEngine.trimClip(doc, mergedId, 2_000_000L, 7_000_000L)
        assertEquals(5_000_000L, doc.videoClips.first().timelineDurationUs)

        // Duplicate clip
        doc = TimelineEditorEngine.duplicateClip(doc, mergedId)
        assertEquals(2, doc.videoClips.size)
        assertEquals(10_000_000L, doc.totalDurationUs)

        // Delete duplicated clip
        doc = TimelineEditorEngine.deleteClip(doc, doc.videoClips[1].id)
        assertEquals(1, doc.videoClips.size)
        assertEquals(5_000_000L, doc.totalDurationUs)
    }

    @Test
    fun speedRampRotateFlipCropReverseFreezeFrame_workDeterministically() {
        val asset = sampleVideoAsset(durationUs = 8_000_000L)
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "FX Edit"), asset)
        val id = doc.videoClips.first().id

        // 2x speed halves timeline duration
        doc = TimelineEditorEngine.setClipSpeed(doc, id, 2.0f)
        assertEquals(4_000_000L, doc.videoClips.first().timelineDurationUs)

        // Speed ramp overrides constant speed average
        doc = TimelineEditorEngine.setSpeedRamp(
            doc,
            id,
            listOf(
                SpeedRampPoint(0f, 1.0f),
                SpeedRampPoint(0.5f, 3.0f),
                SpeedRampPoint(1f, 2.0f)
            )
        )
        assertEquals(2.0f, doc.videoClips.first().effectiveSpeed, 0.01f)

        // Rotate, Flip, Crop, Reverse
        doc = TimelineEditorEngine.rotateClip90(doc, id)
        doc = TimelineEditorEngine.flipClip(doc, id, horizontal = true)
        doc = TimelineEditorEngine.toggleReverseClip(doc, id)
        doc = TimelineEditorEngine.setCrop(doc, id, NormalizedCrop(0.1f, 0.1f, 0.9f, 0.9f))
        val c = doc.videoClips.first()
        assertEquals(90, c.rotationDegrees)
        assertTrue(c.flipHorizontal)
        assertTrue(c.isReversed)
        assertEquals(0.1f, c.crop.left, 0.001f)

        // Freeze frame insertion
        doc = TimelineEditorEngine.insertFreezeFrame(doc, id, 1_500_000L, "/tmp/frame.png", 2_000_000L)
        assertTrue(doc.videoClips.any { it.isFreezeFrame && it.freezeFrameImagePath == "/tmp/frame.png" })
    }

    @Test
    fun keyframesColorTransitionsMotionMaskBlendAudioTextAndSnapping_behaveAccurately() {
        val asset = sampleVideoAsset(durationUs = 10_000_000L)
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "Pro Tools"), asset)
        val clipId = doc.videoClips.first().id

        // Keyframes + midpoint interpolation
        doc = TimelineEditorEngine.upsertKeyframe(
            doc,
            clipId,
            TransformKeyframe(timeOffsetUs = 0L, transform = LayerTransform(positionX = 0f, scale = 1f, opacity = 1f))
        )
        doc = TimelineEditorEngine.upsertKeyframe(
            doc,
            clipId,
            TransformKeyframe(timeOffsetUs = 4_000_000L, transform = LayerTransform(positionX = 0.4f, scale = 2f, opacity = 0.5f))
        )
        val mid = TimelineEditorEngine.interpolateTransform(doc.videoClips.first(), 2_000_000L)
        assertEquals(0.2f, mid.positionX, 0.001f)
        assertEquals(1.5f, mid.scale, 0.001f)
        assertEquals(0.75f, mid.opacity, 0.001f)

        // Transitions, Motion FX, Color Grade, Mask, Blend Mode
        doc = TimelineEditorEngine.setTransition(doc, clipId, incoming = true, ClipTransition(TransitionType.SLIDE, 1_000_000L))
        doc = TimelineEditorEngine.setMotionEffect(doc, clipId, MotionEffectConfig(MotionEffectType.SHAKE, 0.8f, 1_500_000L))
        doc = TimelineEditorEngine.setColorGrade(doc, clipId, ColorGradeSettings(brightness = 0.2f, contrast = 0.3f, lutPresetId = "obsidian_cinema"))
        doc = TimelineEditorEngine.setMask(doc, clipId, MaskConfig(MaskShape.CIRCLE, 0.5f, 0.5f, 0.6f, 0.6f))
        doc = TimelineEditorEngine.setBlendMode(doc, clipId, LayerBlendMode.SCREEN)

        val clip = doc.videoClips.first()
        assertEquals(TransitionType.SLIDE, clip.transitionIn.type)
        assertEquals(MotionEffectType.SHAKE, clip.motionEffect.type)
        assertEquals("obsidian_cinema", clip.colorGrade.lutPresetId)
        assertEquals(MaskShape.CIRCLE, clip.mask.shape)
        assertEquals(LayerBlendMode.SCREEN, clip.blendMode)

        // Audio clip + Beat Marker + Magnetic Snap
        val audioAsset = MediaAssetRef(id = "a1", displayName = "Beat.mp3", uriString = "file:///beat.mp3", kind = MediaAssetKind.AUDIO, durationUs = 6_000_000L)
        doc = TimelineEditorEngine.addAudioClip(doc, audioAsset, AudioClip(assetId = "a1", label = "Beat.mp3", sourceEndUs = 6_000_000L))
        doc = TimelineEditorEngine.addBeatMarker(doc, 3_000_000L, "Drop")
        assertEquals(3_000_000L, TimelineEditorEngine.snapTimeUs(doc, 3_120_000L, snapThresholdUs = 200_000L))
        assertEquals(3_500_000L, TimelineEditorEngine.snapTimeUs(doc, 3_500_000L, snapThresholdUs = 200_000L))

        // Text & Image overlays
        doc = TimelineEditorEngine.addTextOverlay(doc, TextOverlayItem(text = "QUAD KILL", startUs = 0L, endUs = 2_000_000L))
        val imgAsset = MediaAssetRef(id = "i1", displayName = "Logo.png", uriString = "file:///logo.png", kind = MediaAssetKind.IMAGE)
        doc = TimelineEditorEngine.addImageOverlay(doc, imgAsset, ImageOverlayItem(assetId = "i1", label = "Logo.png", startUs = 0L, endUs = 3_000_000L))
        assertEquals(1, doc.textOverlays.size)
        assertEquals(1, doc.imageOverlays.size)

        // Missing asset relinking
        doc = doc.copy(assets = doc.assets.map { if (it.id == "v1") it.copy(isMissing = true) else it })
        assertTrue(doc.hasMissingAssets)
        doc = TimelineEditorEngine.relinkAsset(doc, "v1", "content://relinked/1", "/files/media/1.mp4")
        assertFalse(doc.hasMissingAssets)
    }

    @Test
    fun boundedUndoRedoHistory_respectsDepthCapAndRestoresRevisions() {
        val history = EditorHistoryManager(maxHistoryDepth = 3)
        var current = ProjectDocument(name = "Rev 0", revision = 0L)

        repeat(5) { step ->
            history.recordBeforeMutation(current)
            current = current.copy(name = "Rev ${step + 1}", revision = (step + 1).toLong())
        }

        // Depth capped at 3
        assertEquals(3, history.undoDepth)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        val prev = history.undo(current)
        assertNotNull(prev)
        assertEquals(4L, prev!!.revision)
        assertTrue(history.canRedo)

        val redone = history.redo(prev)
        assertNotNull(redone)
        assertEquals(5L, redone!!.revision)
    }
}
