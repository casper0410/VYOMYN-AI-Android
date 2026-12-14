package com.vyomyn.ai

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.edit.MontageSpan
import com.vyomyn.ai.ghost.sniper.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class SniperSyncTest {
    private val second = BeatSync.CLOCK
    private val frame = 240_000L
    private val hash = "a".repeat(64)
    private val pts = (0L..250L).map { it * frame }.toLongArray()
    private val event = CounterChange("known", 4, 5, 3 * second + 2 * frame,
        3 * second + 5 * frame, null, 2, "kill_candidate", false, 3 * second + 2 * frame - 6,
        3 * second + 6 * frame + 6)
    private val flagged = event.copy(id = "unresolved", before = 5, after = 6,
        previousReadTick = 6 * second, firstChangedTick = 6 * second + frame,
        status = "gap_review", reviewRequired = true, protectStartTick = 6 * second - 6,
        protectEndExclusiveTick = 6 * second + frame * 2 + 6)
    private val plan = MontagePlan("video", hash, hash, EditNet.MODEL, pts.last(), 2, listOf(event, flagged),
        listOf(MontageSpan(2 * second, 4 * second, listOf(event.id)),
            MontageSpan(5 * second, 7 * second, listOf(flagged.id))))
    private val impact = SniperImpact(event.id, 3 * second, 12_000, "verified-shot-frame")
    private val request = SniperRequest(hash, hash, listOf(impact), mapOf(0 to SniperHandles(frame, frame)))
    private val drop = BeatSync.Cue(.96, "drop", 1.0, 1)

    private fun compile(cue: List<BeatSync.Cue> = listOf(drop), req: SniperRequest = request,
                        base: MontagePlan = plan, index: LongArray = pts) =
        SniperSync.compile(base, index, req, "music", hash, cue)

    @Test fun slipMovesShotOntoDropWithoutChangingInternalMotionOrDuration() {
        val compiled = compile()
        assertEquals(listOf(frame, 0L), compiled.shifts)
        val aligned = compiled.alignments.single()
        assertEquals(SniperAnchor.SHOT_IMPACT, aligned.anchor)
        assertEquals(impact.sourceTick, aligned.sourceTick)
        assertEquals(aligned.outputTick, aligned.cueTick)
        assertEquals("drop", aligned.cueKind)
        val adjusted = SniperSync.apply(plan, pts, compiled)
        assertEquals(plan.candidates, adjusted.candidates)
        assertEquals(plan.spans.map { it.endExclusive - it.start },
            adjusted.spans.map { it.endExclusive - it.start })
        assertEquals(plan.spans[0].start + frame, adjusted.spans[0].start)
        assertEquals(listOf(event.id, flagged.id), adjusted.spans.flatMap { it.eventIds })
        assertTrue(adjusted.spans[0].start <= event.protectStartTick)
        assertTrue(adjusted.spans[0].endExclusive >= event.protectEndExclusiveTick)
        assertEquals(2 * second, SniperSync.targets(plan, listOf(impact)).last().tick)
        assertEquals(second, SniperSync.targets(plan, listOf(impact)).first().tick)
        assertEquals(compiled, compile())
    }

    @Test fun counterDelayIsNeverTreatedAsAnImpactOrUsedToSlipFootage() {
        val proxyCue = BeatSync.Cue(1.2, "accent", 1.0, 0)
        val compiled = compile(listOf(proxyCue), request.copy(impacts = emptyList()))
        assertEquals(listOf(0L, 0L), compiled.shifts)
        assertEquals(SniperAnchor.COUNTER_PROXY, compiled.alignments.single().anchor)
        assertNull(compiled.alignments.single().uncertaintyTicks)
        assertEquals(event.firstChangedTick, compiled.alignments.single().sourceTick)
        val targets = SniperSync.targets(plan, emptyList())
        assertEquals(1, targets.count { it.tick == second + 5 * frame && !it.candidate })
        assertTrue(targets.none { it.candidate })
    }

    @Test fun missingGridAndUncertifiedHandlesAllowCleanTiming() {
        assertEquals(listOf(0L, 0L), compile(emptyList()).shifts)
        assertEquals(listOf(0L, 0L), compile(req = request.copy(handles = emptyMap())).shifts)
        assertEquals(listOf(0L, 0L), compile(listOf(drop.copy(weight = Double.NaN))).shifts)
        assertNull(compile(listOf(drop.copy(sec = 1.4))).alignments.single().cueTick)
    }

    @Test fun takesTheBetterCueOnlyWhenShiftCanPreserveBothFrameEdges() {
        val accent = drop.copy(sec = 1.04, kind = "strong")
        val onBeat = drop.copy(sec = 1.0, kind = "beat")
        assertEquals(-frame, compile(listOf(accent, onBeat)).shifts.first())
        assertEquals(frame, compile(listOf(accent, drop, onBeat)).shifts.first())
        val sparseVfr = pts.filter { it != plan.spans[0].endExclusive + frame }.toLongArray()
        assertEquals(0L, compile(index = sparseVfr).shifts.first())
        val nearTail = event.copy(protectEndExclusiveTick = 4 * second - 6)
        val tighter = plan.copy(candidates = listOf(nearTail, flagged))
        assertEquals(0L, compile(listOf(accent), base = tighter).shifts.first())
    }

    @Test fun aCueMustContainTheImpactUncertaintyAndExistOnTheRenderedClock() {
        val uncertain = request.copy(impacts = listOf(impact.copy(uncertaintyTicks = 200_000)), handles = emptyMap())
        assertNull(compile(listOf(drop.copy(sec = .975)), uncertain).alignments.single().cueTick)
        val aligned = compile()
        SniperSync.verifyCues(plan, aligned, listOf(drop))
        assertThrows(IllegalArgumentException::class.java) {
            SniperSync.verifyCues(plan, aligned, listOf(drop.copy(sec = .975)))
        }
        assertNull(compile(listOf(drop.copy(sec = 1.0, kind = "accent"))).alignments.single().cueTick)
    }

    @Test fun aLegalFrameSlipCannotExtendIntoUnownedFootage() {
        val locked = plan.copy(ownedPovRanges = plan.spans.map { PovRange(it.start, it.endExclusive) })
        assertEquals(listOf(0L, 0L), compile(base = locked).shifts)
    }

    @Test fun staleAndUnresolvedEvidenceFailsClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            compile(req = request.copy(sourceSha256 = "b".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            compile(req = request.copy(impacts = listOf(impact.copy(eventId = flagged.id))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            compile(req = request.copy(impacts = listOf(impact.copy(sourceTick = impact.sourceTick + 1))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SniperSync.apply(plan.copy(revision = 3), pts, compile())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SniperSync.apply(plan, pts, compile().copy(shifts = listOf(0L, frame)))
        }
        assertThrows(CancellationException::class.java) {
            SniperSync.compile(plan, pts, request, "music", hash, listOf(drop)) { throw CancellationException() }
        }
    }

    @Test fun exactEditNetTimelineValidationUsesTheAdjustedProtectedRevision() {
        val video = MediaAssetRef(id = "video", uriString = "content://game", displayName = "Game", kind = MediaAssetKind.VIDEO)
        val song = video.copy(id = "music", kind = MediaAssetKind.AUDIO, durationUs = 8000000)
        val draft = ProjectDocument(name = "fixture", assets = listOf(video, song),
            autoConfig = AutoStudioConfig(musicAssetId = song.id))
        val synced = compile()
        val adjusted = SniperSync.apply(plan, pts, synced)
        val normal = EditNet.assemble(draft, plan)
        val sniper = EditNet.assemble(draft, adjusted).copy(sniperSync = synced)
        EditNet.verifyTimeline(normal, plan)
        EditNet.verifyTimeline(sniper, adjusted)
        assertNull(normal.sniperSync)
        val codec = Json { ignoreUnknownKeys = true }
        val stored = codec.encodeToString(sniper)
        val restored = codec.decodeFromString<ProjectDocument>(stored)
        assertEquals(sniper, restored)
        val replayed = SniperSync.apply(plan, pts, requireNotNull(restored.sniperSync))
        EditNet.verifyTimeline(restored, replayed)
        assertNull(codec.decodeFromString<ProjectDocument>(codec.encodeToString(normal)).sniperSync)
        assertEquals(normal.totalDurationUs, sniper.totalDurationUs)
        assertEquals(normal.videoClips.map { it.timelineStartUs }, sniper.videoClips.map { it.timelineStartUs })
        assertThrows(IllegalArgumentException::class.java) { EditNet.verifyTimeline(sniper, plan) }
    }
}
