package com.vyomyn.ai

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.creative.Direction
import com.vyomyn.ai.ghost.edit.*
import com.vyomyn.ai.media.audio.MontageAudio
import org.junit.Assert.*
import org.junit.Test

class MontageEncodingRevisionTest {
    private fun montage(): ProjectDocument {
        val h = EditNet.H
        val video = MediaAssetRef(id="video",uriString="content://video",displayName="video",kind=MediaAssetKind.VIDEO)
        val song = MediaAssetRef(id="music",uriString="content://music",displayName="music",kind=MediaAssetKind.AUDIO,durationUs=2_000_000L)
        val draft = ProjectDocument(name="test",assets=listOf(video,song),autoConfig=AutoStudioConfig(musicAssetId=song.id))
        val event = CounterChange("kill",0,1,h,2*h,2*h+6,2,"kill_candidate",false,h-6,2*h+12)
        return EditNet.assemble(draft,MontagePlan(video.id,"a".repeat(64),"b".repeat(64),EditNet.MODEL,
            4*h,2,listOf(event),listOf(MontageSpan(0,4*h,listOf(event.id)))))
    }

    @Test fun encodingOnlyKeepsPlanAndAudioWithNewProjectRevision() {
        val original = montage()
        val changed = original.withExportSettings(original.exportSettings.copy(codec=ExportCodec.HEVC,
            resolution=ExportResolution.HD_720, frameRate=30, customBitrateMbps=20f), original.aspectRatio)
        assertEquals(original.revision+1,changed.revision)
        assertEquals(original.revision,changed.pinnedMontageRevision)
        assertEquals(original.montagePlan,changed.montagePlan)
        assertEquals(original.audioClips,changed.audioClips)
        assertEquals(original.videoClips,changed.videoClips)
        assertTrue(MontageAudio.active(changed))
        EditNet.verifyTimeline(changed,checkNotNull(original.montagePlan))
        assertEquals(Direction.plan(original),Direction.plan(changed))
        val again=changed.withExportSettings(changed.exportSettings.copy(frameRate=60),changed.aspectRatio)
        assertEquals(original.revision,again.pinnedMontageRevision)
        EditNet.verifyTimeline(again,checkNotNull(original.montagePlan))
        assertEquals(again,again.withExportSettings(again.exportSettings,again.aspectRatio))
    }

    @Test fun realTimelineMutationDoesNotInheritEncodingApproval() {
        val original=montage()
        val changed=original.withExportSettings(original.exportSettings.copy(frameRate=30),original.aspectRatio)
        val edited=changed.copy(revision=changed.revision+1,
            videoClips=listOf(changed.videoClips.single().copy(sourceEndUs=3_000_000L)))
        assertFalse(edited.hasPinnedMontage)
        assertFalse(MontageAudio.active(edited))
        assertThrows(IllegalArgumentException::class.java) { EditNet.verifyTimeline(edited,checkNotNull(original.montagePlan)) }
        // Even an incorrectly carried approval cannot bypass exact clip verification.
        val invalid=edited.copy(montageEncodingRevision=edited.revision)
        assertThrows(IllegalArgumentException::class.java) { EditNet.verifyTimeline(invalid,checkNotNull(original.montagePlan)) }
    }

    @Test fun reelsOutputKeepsTimelineMusicAndCreativeRevision() {
        val doc = montage()
        for ((ratio, dimensions) in listOf(AspectRatio.RATIO_9_16 to (1080 to 1920),
            AspectRatio.RATIO_1_1 to (1080 to 1080))) {
            val formatted = doc.withExportSettings(doc.exportSettings.copy(
                aspectRatio = ratio, resolution = ExportResolution.FHD_1080, frameRate = 60), doc.aspectRatio)
            assertEquals(doc.aspectRatio, formatted.aspectRatio)
            assertEquals(dimensions, ratio.resolveDimensions(formatted.exportSettings.resolution.shortEdge))
            assertEquals(doc.montagePlan, formatted.montagePlan)
            assertEquals(doc.audioClips, formatted.audioClips)
            assertEquals(Direction.plan(doc), Direction.plan(formatted))
            EditNet.verifyTimeline(formatted, checkNotNull(doc.montagePlan))
        }
    }

    @Test fun aspectRatioChangeDoesNotClaimEncodingOnlyApproval() {
        val doc=montage()
        val changed=doc.withExportSettings(doc.exportSettings.copy(aspectRatio=AspectRatio.RATIO_9_16),AspectRatio.RATIO_9_16)
        assertFalse(changed.hasPinnedMontage)
    }
}
