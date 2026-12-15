package com.vyomyn.ai

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.AutoStudioConfig
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.ReplayDiagnostics
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.creative.Direction
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.ScanReview
import com.vyomyn.ai.ghost.edit.ScanReviewDecision
import com.vyomyn.ai.ghost.sniper.SniperImpact
import com.vyomyn.ai.ghost.sniper.SniperMotion
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class AutoStudioMontageTest {
    private val source = "a".repeat(64)
    private val evidence = "e".repeat(64)
    private val video = MediaAssetRef(uriString = "content://gameplay", displayName = "Gameplay",
        kind = MediaAssetKind.VIDEO, durationUs = 20_000_000L)
    private val pts = LongArray(800) { it * 25_000L }
    private val frame = 150_000L

    private fun event(id: String, at: Int, before: Int, after: Int, status: String = "kill_candidate") =
        CounterChange(id, before, after, (at - 1) * frame, at * frame, (at + 2) * frame,
            3, status, status != "kill_candidate", (at - 1) * frame - 6, (at + 3) * frame + 6)

    private val supported = event("$source:1", 160, 2, 3)
    private val ambiguous = event("$source:2", 500, 3, 4)
    private val reversal = event("issue-1", 499, 8, 2, "unexpected_transition")
    private val scan = ReplayEvidence(source, EditNet.MODEL, 0, video.durationUs, pts,
        listOf(CounterObservation(0, 0L, 0L, 6f, 2, 0)), emptyList(),
        true, emptyList(), listOf(supported, ambiguous), listOf(reversal),
        ReplayDiagnostics("fixture", false, "", 0, 0, 0, 0, 0, 0))

    private fun assemble(mode: AutoMontageMode, selection: ScanReviewDecision): ProjectDocument {
        val doc = ProjectDocument(name = "Montage", assets = listOf(video), autoConfig = AutoStudioConfig(mode = mode))
        val plan = EditNet.fromScan(video.id, source, evidence, scan, 2L, selection)
        return EditNet.assemble(doc, plan).also { EditNet.verifyTimeline(it, plan) }
    }

    @Test fun scannerConflictLeavesSupportedHighlightsAvailableAndReviewIsRevisionBound() {
        val queue = ScanReview.inspect(scan)
        assertEquals(listOf(supported), queue.ready)
        assertEquals(listOf(ambiguous.id), queue.reviewable.map { it.id })
        assertEquals(listOf(reversal), queue.conflicts)
        val normal = assemble(AutoMontageMode.NORMAL, ScanReviewDecision())
        assertEquals(listOf(supported), normal.montagePlan!!.candidates)
        val reviewed = assemble(AutoMontageMode.NORMAL, ScanReviewDecision(listOf(ambiguous.id)))
        val persisted = Json.decodeFromString<ProjectDocument>(Json.encodeToString(ProjectDocument.serializer(), reviewed))
        val expected = EditNet.fromScan(video.id, source, evidence, scan, 2, persisted.montagePlan!!.scanReview)
        EditNet.verifyTimeline(persisted, expected)
        assertTrue(expected.candidates.last().reviewRequired)
        assertThrows(IllegalArgumentException::class.java) {
            assemble(AutoMontageMode.NORMAL, ScanReviewDecision(listOf(reversal.id)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            assemble(AutoMontageMode.NORMAL, ScanReviewDecision(listOf("stale")))
        }
    }

    @Test fun shortReturnToTheSameCountIsQuarantinedWithoutBlockingCleanMontage() {
        val jump = event("issue-2", 499, 5, 8, "unexpected_transition")
        val back = event("issue-3", 502, 8, 5, "unexpected_transition")
        val queue = ScanReview.inspect(scan.copy(issues = listOf(jump, back)))
        assertTrue(queue.conflicts.isEmpty())
        assertEquals(2, queue.transientConflicts)
        assertEquals(listOf(supported), queue.ready)
        assertEquals(listOf(ambiguous.id), queue.reviewable.map { it.id })
    }

    @Test fun sniperEffectsRequireQualifiedImpactAndRateChangesLeaveProtectedClockUntouched() {
        val original = assemble(AutoMontageMode.SNIPER, ScanReviewDecision())
        assertTrue(Direction.plan(original).pulses.isEmpty())
        assertTrue(SniperMotion.ramps(original).isEmpty())
        val impactUs = pts[159]
        val doc = original.copy(sniperVisualImpacts = listOf(SniperImpact(supported.id, impactUs * 6, 0, "fixture")))
        val ramp = SniperMotion.ramps(doc).values.single()
        assertTrue(ramp.outputStartUs * 6 > supported.protectEndExclusiveTick)
        assertEquals(1f, ramp.rateAt(ramp.startOffsetUs - 1), 0f)
        assertEquals(1f, ramp.rateAt(ramp.endOffsetUs), 0f)
        assertTrue(ramp.rateAt(ramp.startOffsetUs + 144_000) < 0.85f)
        assertTrue(ramp.rateAt(ramp.startOffsetUs + 480_000) > 1.1f)
        assertEquals(impactUs.toDouble(), ramp.sourceTime(impactUs.toDouble()), 0.0)
        val end = ramp.outputStartUs + SniperMotion.durationUs
        assertEquals(end.toDouble(), ramp.sourceTime(end.toDouble()), 0.0)
        assertEquals(end - 1.0, ramp.sourceTime(end - 1.0), 0.6)
        assertEquals(1, Direction.plan(doc).pulses.size)
        val normal = doc.copy(autoConfig = doc.autoConfig.copy(mode = AutoMontageMode.NORMAL))
        assertTrue(Direction.plan(normal).pulses.isEmpty())
        assertTrue(SniperMotion.ramps(normal).isEmpty())
    }
}
