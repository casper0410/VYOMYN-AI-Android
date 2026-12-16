package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.PovRange
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V1HandoverTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun suppliedDenseCandidatesMatchEveryPinnedSnDTransition() {
        val coarse = reads("coarse_observations.csv")
        val dense = reads("dense_observations.csv")
        val expected = rows("verified_kills.csv")
        val actual = V1CounterEvidence.reconcile(dense, coarse)
        val windows = V1CounterEvidence.windows(coarse, 335_000_000L)
        assertEquals(670, coarse.size)
        assertEquals(2027, dense.size)
        assertEquals(15, actual.size)
        assertEquals(expected.size, actual.size)
        val benchmark = rows("timestamp_regression.csv")
        assertEquals(actual.map { it.after.ptsUs }, benchmark.map { micros(it[0]) })
        for ((i, row) in expected.withIndex()) {
            val (time, before, after, placement, switched) = row
            val transition = actual[i]
            assertEquals(micros(time), transition.after.ptsUs)
            assertEquals(before.toInt(), transition.before.value)
            assertEquals(after.toInt(), transition.after.value)
            assertEquals(V1HudPlacement.valueOf(placement), transition.after.placement)
            assertEquals(switched.equals("true", ignoreCase = true), transition.switched)
            assertTrue(windows.any { transition.after.ptsUs in it })
        }
    }

    @Test fun nativeScanRulesRefuseToTurnDiscontinuitiesIntoKills() {
        fun read(index: Int, value: Int) = V1CounterRead(index * 20_000L, V1ReadStatus.ACCEPTED, V1HudPlacement.P1, value, 2.1)
        val baseline = (0..2).map { read(it, 11) }
        val spike = (4..6).map { read(it, 19) }
        val real = (4..6).map { read(it, 12) }
        val veto = V1CounterRead(60_000L, V1ReadStatus.POV_REJECTED)
        assertTrue(V1CounterEvidence.reconcile(baseline + spike).isEmpty())
        assertTrue(V1CounterEvidence.reconcile(baseline + real.take(2)).isEmpty())
        assertTrue(V1CounterEvidence.reconcile(baseline + real, listOf(veto)).isEmpty())
        assertEquals(80_000L, V1CounterEvidence.reconcile(baseline + real).single().after.ptsUs)
    }

    @Test fun suppliedTimelinesMatchSourceTicksFramesAndSampleCounts() {
        val expected = Json.parseToJsonElement(resource("expected_reference_timelines.json")).jsonObject
        val hp = rows("coarse_changes.csv")
        assertEquals(2, hp.count { it[7] == "GAP_REVIEW" })
        val anchors = mapOf(
            V1MatchMode.SND to rows("verified_kills.csv").map { it[0] },
            V1MatchMode.HP to hp.filter { it[7] == "INCREMENT" && it[6] == "1" }.map { it[3] }
        )
        for ((mode, timestamps) in anchors) {
            val plan = V1EditPlanner.reference(timestamps.mapIndexed { i, time ->
                V1KillAnchor(mode.name + (i + 1), micros(time) * 6)
            }, 6_000_000L * 1000, mode)
            val golden = expected.getValue(mode.name).jsonObject
            assertEquals(golden.getValue("planned_kills").jsonPrimitive.long, timestamps.size.toLong())
            assertEquals(golden.getValue("logical_duration_ticks").jsonPrimitive.long, plan.durationTicks)
            assertEquals(golden.getValue("total_frames").jsonPrimitive.long, plan.frames)
            assertEquals(golden.getValue("total_audio_samples").jsonPrimitive.long, plan.audioFrames)
            val groups = golden.getValue("groups").jsonArray
            assertEquals(groups.size, plan.groups.size)
            for ((i, group) in plan.groups.withIndex()) {
                val row = groups[i].jsonObject
                fun value(key: String) = row.getValue(key).jsonPrimitive.long
                assertEquals(value("source_start_tick"), group.span.start)
                assertEquals(value("source_end_tick"), group.span.endExclusive)
                assertEquals(value("output_start_tick"), group.outputStartTick)
                assertEquals(value("output_end_tick"), group.outputEndTick)
                assertEquals(value("start_frame"), group.startFrame)
                assertEquals(value("end_frame"), group.endFrame)
                assertEquals(row.getValue("kill_frames").jsonArray.map { it.jsonPrimitive.long }, group.killFrames)
            }
        }
    }

    @Test fun irregularNativeFramesPreserveBracketWithoutLeakingUnownedFrames() {
        val pts = longArrayOf(0, 10_000, 42_000, 57_000, 74_000, 98_000, 110_000)
        val owns = listOf(PovRange(10_000 * 6L, 98_000 * 6L))
        val kill = V1KillAnchor("original", 42_000 * 6L, 39_000 * 6L, 65_000 * 6L)
        val plan = V1EditPlanner.native(listOf(kill), pts, 120_000, V1MatchMode.SND, owns)
        val frames = V1FrameSchedule(pts, plan.spans, 120_000).frames().toList()
        assertEquals(listOf("original"), plan.spans.single().eventIds)
        assertEquals(10_000 * 6L, plan.spans.single().start)
        assertEquals(98_000 * 6L, plan.spans.single().endExclusive)
        assertEquals(listOf(10_000L, 10_000L, 42_000L, 57_000L, 74_000L, 74_000L), frames.map { it.sourcePtsUs })
        assertEquals(frames.size * 800L, plan.audioFrames)
        assertThrows(IllegalArgumentException::class.java) {
            V1EditPlanner.native(listOf(kill.copy(protectStart = 0)), pts, 120_000, V1MatchMode.SND, owns)
        }
    }

    @Test fun downsamplingPinsProtectedPresentationAndRejectsIncompatiblePins() {
        val pts = longArrayOf(0, 8_333, 16_667, 25_000, 33_333, 41_667, 50_000)
        val span = com.vyomyn.ai.ghost.edit.MontageSpan(0, 58_333 * 6L, listOf("event"))
        val spans = listOf(span)
        val pin = V1FramePin(2, 25_000, 0)
        val frames = V1FrameSchedule(pts, spans, 58_333, pins = listOf(pin)).frames().toList()
        assertEquals(25_000L, frames[2].sourcePtsUs)
        assertTrue(frames.zipWithNext().all { (a, b) -> a.sourcePtsUs <= b.sourcePtsUs })
        assertThrows(IllegalArgumentException::class.java) {
            V1FrameSchedule(pts, spans, 58_333, pins = listOf(pin, pin.copy(sourcePtsUs = 33_333)))
        }
    }

    @Test fun shortMusicPreservesIntroFadesItsOwnEndingAndPadsToExactLength() {
        val input = File(folder.root, "music.f32")
        val fitted = File(folder.root, "fitted.f32")
        writePcm(input, 72_000)
        assertEquals(V1MusicStatus.NATURAL_END_FALLBACK, V1AudioNet.fit(input, 80_000, fitted, null))
        V1FloatPcm(fitted).use { reader ->
            assertEquals(80_000L, reader.frames)
            val stereo = FloatArray(2)
            reader.read(0, 1, stereo)
            assertArrayEquals(floatArrayOf(.25f, -.125f), stereo, 0f)
            reader.read(60_000, 1, stereo)
            assertTrue(stereo[0] in .04f.. .06f)
            reader.read(71_999, 1, stereo)
            assertEquals(0f, stereo[0], 0f)
            reader.read(79_999, 1, stereo)
            assertEquals(0f, stereo[1], 0f)
        }
        val output = File(folder.root, "mix.f32")
        val gameplay = File(folder.root, "game.f32")
        writePcm(gameplay, 80_000)
        val mix = V1AudioNet.mix(gameplay, fitted, 80_000, output)
        assertTrue(mix.duckingDb in 0.0..3.0)
        V1FloatPcm(output).use { assertEquals(80_000L, it.frames) }
    }

    @Test fun cancellationDeletesPartialAudioAndPreservesSource() {
        val input = File(folder.root, "input.f32")
        val dst = File(folder.root, "partial.f32")
        writePcm(input, 20_000)
        var checkpoints = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            V1AudioNet.fit(input, 25_000, dst, null) {
                if (++checkpoints == 2) throw java.util.concurrent.CancellationException()
            }
        }
        assertFalse(dst.exists())
        assertEquals(160_000L, input.length())
    }

    @Test fun truePeakDetectsSignalOverLimitBetweenSamples() {
        val meter = V1TruePeak()
        val plateau = doubleArrayOf(.8, .8, -.8, -.8)
        repeat(64) { meter.accept(plateau[it % 4], plateau[it % 4]) }
        assertTrue(meter.finish() > V1TruePeak.LIMIT)
    }

    @Test fun creativeSchedulingDoesNotClaimUnavailableVariation() {
        var varied = 0
        repeat(100) { if (V1Creative.requested(it, varied) == CreativeLane.VARIATION) varied++ }
        assertEquals(30, varied)
        val plan = V1EditPlanner.reference(listOf(V1KillAnchor("owned", 18_000_000)), 30_000_000, V1MatchMode.HP)
        val fallback = V1Creative.choose(plan, emptyList(), emptyList(), blurQualified = false, fadeQualified = false)
        assertEquals(V1Ending.CLEAN_CUT, fallback.ending)
        assertEquals(CreativeLane.ESTABLISHED, fallback.actual)
        assertTrue(fallback.blur.isEmpty())
    }

    @Test fun eligibleCreativeDecisionsMeetSeventyThirtyAndUnavailableVariationIsNotCounted() {
        val plan = V1EditPlanner.reference(listOf(
            V1KillAnchor("a", 18_000_000), V1KillAnchor("b", 24_000_000),
            V1KillAnchor("c", 72_000_000), V1KillAnchor("d", 120_000_000)
        ), 150_000_000, V1MatchMode.SND)
        assertEquals(3, plan.groups.size)
        val rows = plan.groups.flatMap { group ->
            (group.startFrame + 30 until group.startFrame + 42).map {
                V1MotionEvidence(it, group.id, 5.0, 0.0, .7)
            }
        }
        val history = mutableListOf<CreativeHistoryEntry>()
        fun record(decision: V1CreativeDecision) {
            val n = history.size + 1
            history += CreativeHistoryEntry(
                operationId = "operation-$n", projectId = "project", committedRevision = n.toLong(),
                policyVersion = "elt/1", recipeId = "recipe-$n", lane = decision.actual, committedAtMs = n.toLong()
            )
        }
        repeat(100) {
            val decision = V1Creative.choose(plan, rows, history, blurQualified = true, fadeQualified = true)
            assertEquals(decision.requested, decision.actual)
            if (decision.actual == CreativeLane.VARIATION) {
                assertTrue(decision.differentFrames >= 18)
                assertTrue(decision.blur.map { it.group }.distinct().size >= 2)
            } else {
                assertEquals(listOf(plan.groups.first().id), decision.blur.map { it.group }.distinct())
            }
            record(decision)
        }
        assertEquals(30, history.count { it.lane == CreativeLane.VARIATION })
        assertEquals(70, history.count { it.lane == CreativeLane.ESTABLISHED })
        // A render lacking qualified effects must never earn variation credit.
        history.clear()
        repeat(4) { record(V1Creative.choose(plan, emptyList(), history, false, false)) }
        assertEquals(0, history.count { it.lane == CreativeLane.VARIATION })
        val catchUp = V1Creative.choose(plan, rows, history, true, true)
        assertEquals(CreativeLane.VARIATION, catchUp.requested)
        assertEquals(CreativeLane.VARIATION, catchUp.actual)
    }

    @Test fun creativeSelectionProtectsExactKillAndCutMarginsAndSafeEnding() {
        val plan = V1EditPlanner.reference(listOf(
            V1KillAnchor("a", 18_000_000), V1KillAnchor("b", 24_000_000),
            V1KillAnchor("c", 72_000_000)
        ), 90_000_000, V1MatchMode.SND)
        val first = plan.groups.first()
        val kill = first.killFrames.first()
        val cut = first.endFrame
        val allowed = listOf(10L, 11L, 12L, 13L, kill-28, cut-25)
        val blocked = listOf(kill-27, kill, kill+27, cut-24, cut-1)
        val rows = (allowed+blocked).distinct().sorted().map {
            V1MotionEvidence(it, first.id, 5.0, 0.0, .7)
        }
        val chosen = V1Creative.choose(plan, rows, emptyList(), blurQualified = true, fadeQualified = true)
        assertEquals(allowed.sorted(), chosen.blur.map { it.frame })
        assertEquals(V1Ending.FINAL_FADE, chosen.ending)
        val last = V1EditPlanner.reference(listOf(V1KillAnchor("tail", 29_000_000)), 30_000_000, V1MatchMode.SND)
        assertEquals(V1Ending.CLEAN_CUT, V1Creative.choose(last, emptyList(), emptyList(), true, true).ending)
        assertEquals(V1Ending.CLEAN_CUT, V1Creative.choose(plan, rows, emptyList(), true, false).ending)
        assertTrue(V1Creative.choose(plan, rows, emptyList(), false, true).blur.isEmpty())
    }

    @Test fun directionalMotionRequiresCoherentTracksAndConservesKernelWeight() {
        assertNull(V1Motion.evidence(30, 1, DoubleArray(14) { 4.0 }, DoubleArray(14)))
        assertNull(V1Motion.evidence(30, 1, DoubleArray(16) { if (it < 8) 4.0 else -4.0 }, DoubleArray(16)))
        val motion = V1Motion.evidence(30, 1, DoubleArray(16) { 4.0 }, DoubleArray(16))!!
        val kernel = V1Motion.kernel(motion.dx, motion.dy, 1080)
        assertTrue(kernel.size > 1 && kernel.all { it.y == 0 && it.weight > 0 })
        assertTrue(abs(kernel.sumOf { it.weight.toDouble() } - 1) < .00001)
    }

    @Test fun richColorsMatchesRecoveredPythonOnSyntheticRgb() {
        val source = ByteArray(24 * 18 * 3) { ((it * 71 + it / 3 * 37) % 256).toByte() }
        val expected = checkNotNull(javaClass.getResourceAsStream("/ghost-v1/rich_colors_rgb24x18.bin")).use { it.readBytes() }
        val actual = V1RichColors.grade(source, 24, 18)
        assertEquals(expected.size, actual.size)
        assertTrue(source.indices.all { abs((expected[it].toInt() and 255) - (actual[it].toInt() and 255)) <= 1 })
    }

    private fun rows(name: String) = resource(name).lineSequence().drop(1).filter { it.isNotBlank() }
        .map { it.split(',') }.toList()
    private fun resource(name: String) = checkNotNull(javaClass.getResource("/ghost-v1/$name")).readText()
    private fun micros(seconds: String) = (seconds.toDouble() * 1_000_000).roundToLong()

    private fun reads(name: String) = rows(name).map { (time, layout, value, margin, status) ->
        V1CounterRead(micros(time), V1ReadStatus.valueOf(status),
            layout.takeIf(String::isNotEmpty)?.let(V1HudPlacement::valueOf), value.toDoubleOrNull()?.toInt(), margin.toDoubleOrNull())
    }

    private fun writePcm(path: File, frames: Int) {
        val block = FloatArray(8192 * 2) { if (it % 2 == 0) .25f else -.125f }
        V1FloatPcm(path, true).use { out ->
            for (start in 0 until frames step 8192) out.write(start.toLong(), minOf(8192, frames - start), block)
        }
    }
}
