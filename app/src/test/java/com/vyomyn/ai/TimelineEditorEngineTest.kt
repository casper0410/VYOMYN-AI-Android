package com.vyomyn.ai

import com.vyomyn.ai.core.performance.CodecCapabilityReport
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.domain.editing.EditResult
import com.vyomyn.ai.domain.editing.EditorHistoryManager
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.editing.TimelineTimeMap
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.ClipTransition
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.LayerTransform
import com.vyomyn.ai.domain.model.MaskConfig
import com.vyomyn.ai.domain.model.MaskShape
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MotionEffectConfig
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.NormalizedCrop
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextOverlayItem
import com.vyomyn.ai.domain.model.TransformKeyframe
import com.vyomyn.ai.domain.model.TransitionType
import com.vyomyn.ai.media.audio.VyomynMultiTrackAudioMixer
import com.vyomyn.ai.media.timeline.CompositionPreflightValidator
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

        // Merge contiguous clips from same asset BEFORE reordering
        doc = TimelineEditorEngine.mergeWithNextClip(doc, doc.videoClips[0].id)
        assertEquals(1, doc.videoClips.size)
        assertEquals(10_000_000L, doc.videoClips.first().timelineDurationUs)

        // Split again and test reorder + non-contiguous merge rejection (Audit E04)
        doc = TimelineEditorEngine.splitClipAt(doc, doc.videoClips[0].id, 4_000_000L)
        val secondId = doc.videoClips[1].id
        doc = TimelineEditorEngine.reorderClip(doc, secondId, -1)
        assertEquals(secondId, doc.videoClips[0].id)
        assertEquals(0L, doc.videoClips[0].timelineStartUs)
        assertEquals(6_000_000L, doc.videoClips[1].timelineStartUs)

        // Reordered clips are NOT contiguous in source (6s..10s followed by 0s..4s) -> MUST be rejected (Audit E04)
        val nonContiguousMerge = TimelineEditorEngine.mergeWithNextClipResult(doc, doc.videoClips[0].id)
        assertTrue(nonContiguousMerge is EditResult.Rejected)

        // Invalid split near edge -> MUST return Rejected (Audit E02)
        val edgeSplit = TimelineEditorEngine.splitClipAtResult(doc, doc.videoClips[0].id, 50_000L)
        assertTrue(edgeSplit is EditResult.Rejected)

        // Trim first clip (source 4s..10s -> trim to 5s..8s = 3s duration)
        val firstId = doc.videoClips[0].id
        doc = TimelineEditorEngine.trimClip(doc, firstId, 5_000_000L, 8_000_000L)
        assertEquals(3_000_000L, doc.videoClips[0].timelineDurationUs)

        // Duplicate & Delete
        doc = TimelineEditorEngine.duplicateClip(doc, firstId)
        assertEquals(3, doc.videoClips.size)
        doc = TimelineEditorEngine.deleteClip(doc, doc.videoClips[1].id)
        assertEquals(2, doc.videoClips.size)
    }

    @Test
    fun timelineTimeMap_exactIntegralOfPiecewiseSpeedRamp_matchesAnalytical12Point5Seconds() {
        val asset = sampleVideoAsset(durationUs = 10_000_000L)
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "Ramp Math"), asset)
        val id = doc.videoClips.first().id

        // Step-like ramp: first half 0.5x (5s source -> 10s output), second half 2.0x (5s source -> 2.5s output) => 12.5s exact (Audit E09)
        doc = TimelineEditorEngine.setSpeedRamp(
            doc,
            id,
            listOf(
                SpeedRampPoint(0.0f, 0.5f),
                SpeedRampPoint(0.499999f, 0.5f),
                SpeedRampPoint(0.500001f, 2.0f),
                SpeedRampPoint(1.0f, 2.0f)
            )
        )
        val clip = doc.videoClips.first()
        val exactDur = TimelineTimeMap.computeTimelineDurationUs(
            sourceDurationUs = clip.sourceDurationUs,
            constantSpeed = clip.speed,
            rampPoints = clip.speedRampPoints,
            isFreezeFrame = clip.isFreezeFrame
        )
        assertEquals(12_500_000.0, exactDur.toDouble(), 25_000.0)

        // Round-trip sourceOffset -> editOffset -> sourceOffset
        val editAt5sSource = TimelineTimeMap.sourceOffsetToEditOffsetUs(clip, 5_000_000L)
        assertEquals(10_000_000L.toDouble(), editAt5sSource.toDouble(), 25_000.0)
        val backToSource = TimelineTimeMap.editOffsetToSourceOffsetUs(clip, editAt5sSource)
        assertEquals(5_000_000L.toDouble(), backToSource.toDouble(), 25_000.0)
    }

    @Test
    fun exportDimensions_areStrictlyEvenAlignedWithoutRoundTo16Distortion() {
        // Audit X1: exact aspect ratios without macroblock-16 distortion
        assertEquals(1920 to 1080, AspectRatio.RATIO_16_9.resolveDimensions(1080))
        assertEquals(1080 to 1920, AspectRatio.RATIO_9_16.resolveDimensions(1080))
        assertEquals(1080 to 1080, AspectRatio.RATIO_1_1.resolveDimensions(1080))
        assertEquals(1080 to 1350, AspectRatio.RATIO_4_5.resolveDimensions(1080))
        assertEquals(2520 to 1080, AspectRatio.RATIO_21_9.resolveDimensions(1080))

        // Verify all outputs are even numbers across all resolutions
        for (ar in AspectRatio.entries) {
            for (shortEdge in listOf(720, 1080, 1440, 2160)) {
                val (w, h) = ar.resolveDimensions(shortEdge)
                assertEquals("Width must be even for $ar/$shortEdge", 0, w % 2)
                assertEquals("Height must be even for $ar/$shortEdge", 0, h % 2)
            }
        }
    }

    @Test
    fun multiTrackAudioMixer_sumsOverlappingVoiceAndMusicAtExactTimelineOffset() {
        // Audit E18: 20s music bed (0..20s, constant +0.25) + 5s voice-over placed at 5s..10s (constant +0.35)
        val sr = VyomynMultiTrackAudioMixer.TARGET_SAMPLE_RATE
        val musicSamples = FloatArray(sr * 20) { 0.25f } // mono 20s
        val voiceSamples = FloatArray(sr * 5) { 0.35f }  // mono 5s

        val mixed = VyomynMultiTrackAudioMixer.mixPcmTracks(
            tracks = listOf(
                VyomynMultiTrackAudioMixer.PcmTrackInput(
                    timelineStartUs = 0L,
                    sampleRate = sr,
                    channelCount = 1,
                    interleavedSamples = musicSamples,
                    volume = 1.0f
                ),
                VyomynMultiTrackAudioMixer.PcmTrackInput(
                    timelineStartUs = 5_000_000L,
                    sampleRate = sr,
                    channelCount = 1,
                    interleavedSamples = voiceSamples,
                    volume = 1.0f
                )
            ),
            totalDurationUs = 20_000_000L
        )

        // At t = 2s: music only -> 0.25f on both L & R
        val idx2s = (2 * sr) * 2
        assertEquals(0.25f, mixed[idx2s], 0.005f)
        assertEquals(0.25f, mixed[idx2s + 1], 0.005f)

        // At t = 7s: music + voice summed -> 0.60f on both L & R
        val idx7s = (7 * sr) * 2
        assertEquals(0.60f, mixed[idx7s], 0.005f)
        assertEquals(0.60f, mixed[idx7s + 1], 0.005f)

        // At t = 12s: voice ended, music only -> 0.25f
        val idx12s = (12 * sr) * 2
        assertEquals(0.25f, mixed[idx12s], 0.005f)
    }

    @Test
    fun compositionPreflightValidator_blocksMissingAssetsAndPrimaryNonNormalBlend() {
        val asset = sampleVideoAsset()
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "Preflight"), asset)
        val clipId = doc.videoClips.first().id
        doc = TimelineEditorEngine.setBlendMode(doc, clipId, LayerBlendMode.SCREEN)

        val caps = DeviceMediaCapabilities(
            h264 = CodecCapabilityReport("video/avc", true, true, true, "c2.test", 3840, 2160, 80_000_000, true, true, true, true, true),
            hevc = CodecCapabilityReport("video/hevc", true, true, true, "c2.hevc", 3840, 2160, 80_000_000, true, true, true, true, true),
            deviceModel = "Test",
            sdkInt = 35
        )

        // Primary track clip with SCREEN blend has no lower track -> preflight MUST block cleanly (Audit H1, E27)
        val reportBlend = CompositionPreflightValidator.validate(doc, caps)
        assertFalse(reportBlend.isValid)
        assertTrue(reportBlend.blockingIssues.any { it.operation.contains("Blend Mode") })

        // Reset blend to NORMAL -> valid
        val fixedDoc = TimelineEditorEngine.setBlendMode(doc, clipId, LayerBlendMode.NORMAL)
        val reportOk = CompositionPreflightValidator.validate(fixedDoc, caps)
        assertTrue(reportOk.isValid)
    }

    @Test
    fun speedRampRotateFlipCropReverseFreezeFrame_workDeterministically() {
        val asset = sampleVideoAsset(durationUs = 8_000_000L)
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "FX Edit"), asset)
        val id = doc.videoClips.first().id

        doc = TimelineEditorEngine.setClipSpeed(doc, id, 2.0f)
        assertEquals(4_000_000L, doc.videoClips.first().timelineDurationUs)

        doc = TimelineEditorEngine.rotateClip90(doc, id)
        doc = TimelineEditorEngine.flipClip(doc, id, horizontal = true)
        doc = TimelineEditorEngine.toggleReverseClip(doc, id)
        doc = TimelineEditorEngine.setCrop(doc, id, NormalizedCrop(0.1f, 0.1f, 0.9f, 0.9f))
        val c = doc.videoClips.first()
        assertEquals(90, c.rotationDegrees)
        assertTrue(c.flipHorizontal)
        assertTrue(c.isReversed)
        assertEquals(0.1f, c.crop.left, 0.001f)

        doc = TimelineEditorEngine.insertFreezeFrame(doc, id, 1_500_000L, "/tmp/frame.png", 2_000_000L)
        assertTrue(doc.videoClips.any { it.isFreezeFrame && it.freezeFrameImagePath == "/tmp/frame.png" })
    }

    @Test
    fun keyframesColorTransitionsMotionMaskBlendAudioTextAndSnapping_behaveAccurately() {
        val asset = sampleVideoAsset(durationUs = 10_000_000L)
        var doc = TimelineEditorEngine.appendVideoClip(ProjectDocument(name = "Pro Tools"), asset)
        val clipId = doc.videoClips.first().id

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

        doc = TimelineEditorEngine.setTransition(doc, clipId, incoming = true, ClipTransition(TransitionType.SLIDE, 1_000_000L))
        doc = TimelineEditorEngine.setMotionEffect(doc, clipId, MotionEffectConfig(MotionEffectType.GLITCH, 0.8f, 1_500_000L))
        doc = TimelineEditorEngine.setColorGrade(doc, clipId, ColorGradeSettings(brightness = 0.2f, contrast = 0.3f, hslHueShift = 45f, lutPresetId = "obsidian_cinema"))
        doc = TimelineEditorEngine.setMask(doc, clipId, MaskConfig(MaskShape.CIRCLE, 0.5f, 0.5f, 0.6f, 0.6f, feather = 0.15f, inverted = true))
        doc = TimelineEditorEngine.setBlendMode(doc, clipId, LayerBlendMode.ADD)

        val clip = doc.videoClips.first()
        assertEquals(TransitionType.SLIDE, clip.transitionIn.type)
        assertEquals(MotionEffectType.GLITCH, clip.motionEffect.type)
        assertEquals("obsidian_cinema", clip.colorGrade.lutPresetId)
        assertEquals(45f, clip.colorGrade.hslHueShift, 0.01f)
        assertEquals(MaskShape.CIRCLE, clip.mask.shape)
        assertTrue(clip.mask.inverted)
        assertEquals(LayerBlendMode.ADD, clip.blendMode)

        val audioAsset = MediaAssetRef(id = "a1", displayName = "Beat.mp3", uriString = "file:///beat.mp3", kind = MediaAssetKind.AUDIO, durationUs = 6_000_000L)
        doc = TimelineEditorEngine.addAudioClip(doc, audioAsset, AudioClip(assetId = "a1", label = "Beat.mp3", sourceEndUs = 6_000_000L))
        doc = TimelineEditorEngine.addBeatMarker(doc, 3_000_000L, "Drop")
        assertEquals(3_000_000L, TimelineEditorEngine.snapTimeUs(doc, 3_120_000L, snapThresholdUs = 200_000L))
        val markerId = doc.beatMarkers.first().id
        doc = TimelineEditorEngine.removeBeatMarker(doc, markerId)
        assertTrue(doc.beatMarkers.isEmpty())

        doc = TimelineEditorEngine.addTextOverlay(doc, TextOverlayItem(text = "QUAD KILL", startUs = 0L, endUs = 2_000_000L))
        val imgAsset = MediaAssetRef(id = "i1", displayName = "Logo.png", uriString = "file:///logo.png", kind = MediaAssetKind.IMAGE)
        doc = TimelineEditorEngine.addImageOverlay(doc, imgAsset, ImageOverlayItem(assetId = "i1", label = "Logo.png", startUs = 0L, endUs = 3_000_000L))
        assertEquals(1, doc.textOverlays.size)
        assertEquals(1, doc.imageOverlays.size)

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
