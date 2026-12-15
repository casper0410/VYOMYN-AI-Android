package com.vyomyn.ai

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.CreativeSample
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.creative.*
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.edit.MontageSpan
import com.vyomyn.ai.ghost.sniper.SniperImpact
import com.vyomyn.ai.ghost.sniper.SniperMotion
import org.junit.Assert.*
import org.junit.Test

class GemmaCreativePlanTest {
    private val event = CounterChange("shot", 6, 7, 19_200_000, 19_800_000,
        19_900_000, 3, "kill_candidate", false, 19_180_000, 20_000_000)
    private val shot = SniperImpact("shot", 18_060_000, 60_000, "pixels", 18_000_000)
    private val plan = MontagePlan("video", "a".repeat(64), "b".repeat(64), EditNet.MODEL, 42_000_000,
        1, listOf(event), listOf(MontageSpan(6_000_000, 24_000_000, listOf("shot"))),
        policy = "editnet/52.4.4", ownedPovRanges = listOf(PovRange(6_000_000, 30_000_000)),
        grades = listOf(ColorGradeSettings(exposure = .05f, contrast = .04f, shadows = .02f)))
    private val pts = LongArray(421) { it * 100_000L }
    private fun doc() = EditNet.assemble(ProjectDocument(name = "Gemma fixture", assets = listOf(MediaAssetRef(id = "video",
        displayName = "Gameplay", kind = MediaAssetKind.VIDEO, uriString = "content://video",
        durationUs = 7_000_000)), autoConfig = AutoStudioConfig(mode = AutoMontageMode.SNIPER)), plan)
        .copy(sniperVisualImpacts = listOf(shot))

    @Test fun modelContractAcceptsAllFiveCapabilitiesWithBoundedNumbers() {
        val raw = """{"edits":[{"clip":0,"headMs":60,"tailMs":-120,"beatMs":2050,
          "ramp":{"offsetMs":-950,"durationMs":480,"ratePercent":83},
          "transition":"pan","transitionPercent":60,"gradePercent":75}]}"""
        val edit = requireNotNull(GemmaCreativeContract.parse(raw, setOf(0))).single()
        assertEquals(60, edit.headMs)
        assertEquals(2050, edit.beatMs)
        assertEquals(GemmaRamp(-950,480,83), edit.ramp)
        assertEquals("pan", edit.transition)
        assertEquals(75, edit.gradePercent)
        assertEquals(emptyList<GemmaClipEdit>(), GemmaCreativeContract.parse("""{"edits":[]}""", setOf(0)))
    }

    @Test fun malformedAndOverreachingPlansCannotChangeMedia() {
        for (body in listOf("""{"edits":[{"clip":2,"headMs":10}]}""",
            """{"edits":[{"clip":0,"headMs":181}]}""", """{"edits":[{"clip":0,"headMs":"40"}]}""",
            """{"edits":[{"clip":0,"headMs":null}]}""", """{"edits":[{"clip":0,"filename":"other.mp4"}]}""",
            """{"edits":[{"clip":0,"transition":"hard","transitionPercent":50}]}""",
            """{"edits":[{"clip":0,"tailMs":0},{"clip":0,"headMs":0}]}""",
            """{"edits":[{"clip":0,"ramp":{"offsetMs":-400,"durationMs":576,"ratePercent":50}}]}""")) {
            assertNull(body, GemmaCreativeContract.parse(body, setOf(0)))
        }
        val bound = GemmaCreativeContract.bound(plan, listOf(GemmaClipEdit(0, headMs = 80)))
        assertThrows(IllegalArgumentException::class.java) {
            GemmaCreativeContract.apply(plan.copy(evidenceSha256 = "c".repeat(64)), bound, pts, listOf(shot), emptyList())
        }
    }

    @Test fun cutSnapsToPresentationAndCannotCrossOwnershipScenesOrProtection() {
        val proposal = GemmaCreativeContract.bound(plan, listOf(GemmaClipEdit(0, headMs = 55, tailMs = -72, gradePercent = 60)))
        val changed = GemmaCreativeContract.apply(plan, proposal, pts, listOf(shot), emptyList())
        assertEquals(6_300_000L, changed.spans.single().start)
        assertEquals(23_600_000L, changed.spans.single().endExclusive)
        assertEquals(.03f, changed.grades.single().exposure, .000001f)
        assertEquals(plan.candidates, changed.candidates)
        val cut = CreativeSample(6_200_000L, .3f, .1f, .5f, .9f, .1f, true)
        val extension = GemmaCreativeContract.bound(plan, listOf(GemmaClipEdit(0, headMs = -120)))
        assertEquals(plan, GemmaCreativeContract.apply(plan, extension, pts, listOf(shot), emptyList()))
        assertEquals(plan.spans, GemmaCreativeContract.apply(plan, proposal, pts, listOf(shot), listOf(cut)).spans)
        val atProtection = plan.copy(spans = listOf(plan.spans.single().copy(endExclusive = 20_100_000)))
        assertEquals(atProtection.spans, GemmaCreativeContract.apply(atProtection, proposal, pts, listOf(shot), emptyList()).spans)
    }

    @Test fun validatedRampChangesRateWhileLeavingShotOnTheOriginalClock() {
        val base = doc()
        val desired = GemmaRamp(-980, 480, 83)
        val spec = GemmaCreativeContract.bound(plan, listOf(GemmaClipEdit(0, ramp = desired)))
        val ramp = SniperMotion.ramps(base.copy(gemmaCreativePlan = spec)).values.single()
        assertEquals(desired, ramp.proposal)
        assertTrue(ramp.neutralDuration())
        assertEquals(2_000_000.0, ramp.sourceTime(2_000_000.0), 0.0)
        val unsafe = GemmaCreativeContract.bound(plan, listOf(GemmaClipEdit(0, ramp = desired.copy(offsetMs = 0))))
        assertNull(SniperMotion.ramps(base.copy(gemmaCreativePlan = unsafe)).values.single().proposal)
    }

    @Test fun storyboardUsesOwnedSourcePtsOnly() {
        val presentation = LongArray(560) { it * 12_500L }
        val frames = GemmaStoryboard.frames(doc(), presentation)
        assertTrue(frames.size in 4..GemmaStoryboard.MAX_IMAGES)
        assertTrue(frames.zipWithNext().all { (a, b) -> a.ptsUs < b.ptsUs })
        assertTrue(frames.all { it.ptsUs in presentation && it.ptsUs * 6 in 6_000_000L until 24_000_000L })
        assertTrue(frames.any { it.role == "verified visual impact frame" })
    }
}
