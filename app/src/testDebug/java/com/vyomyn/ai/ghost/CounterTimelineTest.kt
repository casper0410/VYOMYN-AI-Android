package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.ReviewWindow
import com.vyomyn.ai.ghost.api.counterField
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class CounterTimelineTest {
    private fun rows(vararg values: Int?, stepUs: Long = 500_000) = values.mapIndexed { i, v ->
        CounterObservation(i, stepUs * i, ticks(stepUs * i), 0f, v, null)
    }
    private fun timeline(rows: List<CounterObservation>) =
        CounterTimeline("source", rows.map { it.ptsUs }.toLongArray(), rows.last().ptsUs + 40_000)

    @Test fun firstValueAndUnknownsAbstain() {
        for (r in listOf(rows(19,19,19), rows(null,0,null), rows(null,null))) {
            assertTrue(timeline(r).baseline(correct(r)).isEmpty())
        }
        assertTrue(CounterPixels().ratio(ByteArray(RGB_SIZE)) < HUD_THRESHOLD)
        assertThrows(IllegalArgumentException::class.java) { CounterPixels().ratio(ByteArray(13)) }
    }

    @Test fun simultaneousSpikeCorrectionKeepsRaw() {
        val r = rows(4,5,4,5,4)
        val fixed = correct(r)
        assertEquals(List(5) { 4 }, fixed.map { it.corrected })
        assertEquals(5, fixed[1].raw)
        assertTrue(timeline(r).baseline(fixed).isEmpty())
        val gap = rows(4,5,4, stepUs = 750_001)
        assertEquals(gap, correct(gap))
    }

    @Test fun rapidChangesRemainSeparate() {
        val r = rows(7,8,9,10, stepUs = 200_000)
        val changes = timeline(r).baseline(r)
        assertEquals(3, changes.map { it.id }.distinct().size)
        assertEquals(listOf(1_200_000L,2_400_000L,3_600_000L), changes.map { it.firstChangedTick })
        assertTrue(windows(r, 6_000_000).isEmpty())
    }

    @Test fun gapsJumpsAndReversals() {
        val r = rows(12,null,13,16,0)
        val changes = timeline(r).baseline(r)
        assertEquals(listOf("gap_review","multi_kill_review","counter_reversal"), changes.map { it.status })
        assertTrue(changes.all { it.reviewRequired })
        assertEquals(listOf("hud_disappearance","hud_reappearance","multi_kill_transition","counter_reversal"),
            windows(r, ticks(2_000_000)).single().reasons)
        assertEquals("observation_gap", windows(rows(1,1, stepUs = 750_001), 9_000_000).single().reasons.single())
    }

    @Test fun denseCoverageSupportAndNoDuplicates() {
        val d = rows(5,5,5,6,6,6,7,7,7,8,8, stepUs = 16_667).map { it.copy(window = 1) }
        val t = timeline(d)
        val w = listOf(ReviewWindow(0, 6_000_000, emptyList()))
        val (events, issues) = t.recover(emptyList(), w, d)
        assertTrue(issues.isEmpty())
        assertEquals(listOf(6,7), events.map { it.after })
        assertTrue(events.all { it.reviewRequired && it.status == "adaptive_recovery_review" })
        assertEquals(events, t.recover(events, w, d).first)
        assertEquals(d[5].tick, events.first().lastSupportTick)
        assertEquals(d[6].tick + 6, events.first().protectEndExclusiveTick)
        assertThrows(IllegalStateException::class.java) { t.recover(emptyList(), w, d.drop(1)) }
        assertThrows(IllegalStateException::class.java) { t.recover(emptyList(), w, d.dropLast(1)) }
        val jump = rows(7,7,7,9,9,9, stepUs = 99_999).map { it.copy(window = 1) }
        assertEquals("unexpected_transition", timeline(jump).recover(emptyList(), w, jump).second.single().status)
    }

    @Test fun verifiedDenseSequenceRecoversTwoRapidIncrementsWithoutInventingTimestamps() {
        val dense = rows(10,10,10,11,11,11,12,12,12, stepUs = 20_000).map { it.copy(window = 1) }
        val t = timeline(dense)
        val window = listOf(ReviewWindow(0, dense.last().tick, emptyList()))
        val coarse = t.baseline(listOf(dense.first(), dense.last()))
        val (supported, conflicts) = t.recover(coarse, window, dense, qualifyTransitions = true)
        assertTrue(conflicts.isEmpty())
        assertEquals(listOf(11,12), supported.map { it.after })
        assertEquals(listOf(dense[3].tick, dense[6].tick), supported.map { it.firstChangedTick })
        assertTrue(supported.none { it.reviewRequired })
    }

    @Test fun nativeRiseWithoutCoarseCorroborationRemainsReviewEvidence() {
        val dense = rows(13,13,13,14,14,14, stepUs = 20_000).map { it.copy(window = 1) }
        val (events, _) = timeline(dense).recover(emptyList(),
            listOf(ReviewWindow(0, dense.last().tick, emptyList())), dense, qualifyTransitions = true)
        val event = events.single()
        assertTrue(event.reviewRequired)
        assertEquals("adaptive_recovery_review", event.status)
        assertEquals(dense[3].tick, event.firstChangedTick)
    }

    @Test fun stableDigitJumpAndMissingBracketsDoNotBecomeHighlights() {
        val dense = rows(11,11,11,19,19,19,13,13,13, stepUs = 20_000).map { it.copy(window = 1) }
        val t = timeline(dense)
        val coarse = t.baseline(listOf(dense.first(), dense.last()))
        val (events, conflicts) = t.recover(coarse,
            listOf(ReviewWindow(0, dense.last().tick, emptyList())), dense, qualifyTransitions = true)
        assertEquals("unverified_transition", events.single().status)
        assertTrue(events.single().reviewRequired)
        assertEquals(listOf(11 to 19, 19 to 13), conflicts.map { it.before to it.after })
    }

    @Test fun denseSupportCannotCrossPlayerOwnershipBoundary() {
        val dense = rows(4,4,4,5,5,5, stepUs = 20_000).map { it.copy(window = 1) }
        val owned = listOf(com.vyomyn.ai.ghost.api.PovRange(0, dense[3].tick),
            com.vyomyn.ai.ghost.api.PovRange(dense[4].tick, dense.last().tick + 6))
        val t = CounterTimeline("player", dense.map { it.ptsUs }.toLongArray(), 140_000L, owned)
        val coarse = t.baseline(listOf(dense.first(), dense.last()))
        val (events, _) = t.recover(coarse,
            listOf(ReviewWindow(0, dense.last().tick, emptyList())), dense, qualifyTransitions = true)
        assertTrue(events.none { !it.reviewRequired })
    }

    @Test fun vfrAndInvalidPresentationTimes() {
        val sampler = BaselineSampler()
        val times = longArrayOf(0,8_331,499_999,500_002,999_997,1_831_007,1_922_001,2_000_884)
        assertEquals(listOf(0L,500_002L,1_831_007L,2_000_884L), times.filter { sampler.due(ticks(it)) })
        assertTrue(sampler.fresh(byteArrayOf(1)))
        assertTrue(sampler.fresh(byteArrayOf(2)))
        assertFalse(sampler.fresh(byteArrayOf(1)))
        assertEquals(1, sampler.duplicates)
        for (bad in listOf(longArrayOf(0,0), longArrayOf(1,2), longArrayOf(0,2,1), longArrayOf(0,3))) {
            assertThrows(IllegalArgumentException::class.java) { CounterTimeline("source", bad, 3) }
        }
    }

    @Test fun normalizationFloorAndUnsignedChannels() {
        val bytes = ByteArray(RGB_SIZE)
        bytes[0] = 1
        bytes[1] = 255.toByte()
        val output = ByteBuffer.allocate(4 * RGB_SIZE)
        CounterPixels().normalize(bytes, output)
        assertEquals((1f - 1f/4300) / 255 / .03f, output.float, .000001f)
        assertTrue(output.float > 7f)
        assertEquals(0f, output.float, 0f)
    }

    @Test fun glyphOnlyCalibrationUsesTheWholeTrainingField() {
        val selected = com.vyomyn.ai.ghost.api.HudRegion(2335.0/2400, 991.0/1080, 2358.0/2400, 1022.0/1080)
        val field = selected.counterField()
        assertEquals(com.vyomyn.ai.ghost.api.PixelRegion(2270, 985, 2370, 1028), field.pixels(2400,1080))
        assertEquals(com.vyomyn.ai.ghost.api.PixelRegion(1135, 492, 1185, 514), field.pixels(1200,540))
    }

    @Test fun rotationAndPaddedInterleavedChroma() {
        val corners = mapOf(0 to (2270 to 985), 90 to (985 to 129), 180 to (129 to 94), 270 to (94 to 2270))
        for ((angle, xy) in corners) {
            val width = if (angle % 180 == 0) 2400 else 1080
            val height = if (width == 2400) 1080 else 2400
            val stride = width + 32
            val y = ByteBuffer.allocate(stride * height)
            val uv = ByteBuffer.allocate(stride * height / 2)
            val (x, row) = xy
            y.put(row * stride + x, 81)
            val i = (row/2) * stride + (x/2) * 2
            uv.put(i, 90).put(i+1, 240.toByte())
            val rgb = ReplayCrop(width, height, angle).extract(Plane(y,stride,1),
                Plane(uv,stride,2), Plane(uv.duplicate().apply { position(1) },stride,2), 0, 0)
            assertArrayEquals(byteArrayOf(253.toByte(),0,0), rgb.copyOf(3))
        }
        assertThrows(IllegalArgumentException::class.java) { ReplayCrop(1920,1080,0) }
        assertThrows(IllegalArgumentException::class.java) { ReplayCrop(2400,1080,90) }
    }
}
