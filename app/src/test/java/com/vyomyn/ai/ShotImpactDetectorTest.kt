package com.vyomyn.ai

import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.edit.MontageSpan
import com.vyomyn.ai.ghost.sniper.*
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class ShotImpactDetectorTest {
    private val hash = "a".repeat(64)
    private fun ms(value: Int) = value * TICKS_PER_MS

    private fun event(id: String, change: Int, before: Int = 0, review: Boolean = false) =
        CounterChange(id, before, before + 1, ms(change - 70), ms(change), null, 2,
            if (review) "gap_review" else "kill_candidate", review, ms(change - 71), ms(change + 60))

    private fun plan(vararg events: CounterChange) = MontagePlan(
        "video", hash, hash, EditNet.MODEL, ms(2500), 2, events.toList(),
        listOf(MontageSpan(0L, ms(2200), events.map { it.id })))

    private fun frames(markers: Set<Int>, fires: Set<Int>, cuts: Set<Int> = emptySet()) =
        (600..1600 step 10).map { time ->
            ShotVisualFrame(ms(time), if (time in markers) 40.0 else 0.0,
                time in fires, time in fires, time in cuts, if (time in markers) 4 else 0)
        }

    private fun detect(plan: MontagePlan, audioMs: List<Int>, images: List<ShotVisualFrame>) =
        ShotImpactDetector.analyze(ShotImpactDetector.windows(plan).single(),
            audioMs.map { ShotTransient(ms(it), 12.0) }, images, plan)

    @Test fun corroboratedHitProvidesAClockIndependentOfTheCounterAndReachesS1() {
        val p = plan(event("kill", 1230))
        val result = detect(p, listOf(995), frames(setOf(1020), setOf(990)))
        val impact = result.impacts.single()
        assertEquals(ms(1020), impact.sourceTick)
        assertEquals(ms(10), impact.uncertaintyTicks)
        assertTrue(impact.evidenceId.startsWith("ghost-av-impact/1:100:"))
        val pts = (0..2500 step 10).map(::ms).toLongArray()
        val request = SniperRequest(hash, hash, result.impacts)
        val synced = SniperSync.compile(p, pts, request, "music", hash,
            listOf(BeatSync.Cue(.995, "strong", 1.0, 1)))
        val target = synced.alignments.single()
        assertEquals(SniperAnchor.SHOT_IMPACT, target.anchor)
        assertEquals(ms(995), target.outputTick)
        assertEquals(target.outputTick, target.cueTick)
    }

    @Test fun missedShotsAndMissingModalitiesNeverBecomeImpactAnchors() {
        val p = plan(event("kill", 1230))
        val visual = frames(setOf(1020), setOf(990))
        assertTrue(detect(p, listOf(995), frames(emptySet(), setOf(990))).impacts.isEmpty())
        assertTrue(detect(p, emptyList(), visual).impacts.isEmpty())
        assertTrue(detect(p, listOf(995), emptyList()).impacts.isEmpty())
        assertTrue(detect(p, listOf(995), frames(setOf(1020), emptySet())).impacts.isEmpty())
        assertTrue(detect(p, listOf(995), frames(setOf(1020), setOf(990), setOf(1000))).impacts.isEmpty())
        val p1 = detect(p, listOf(865, 995), frames(setOf(1020), setOf(860, 990)))
        assertEquals(ms(1020), p1.impacts.single().sourceTick)
    }

    @Test fun rapidKillsUseDistinctOrderedShotsEvenWithOverlappingCounterWindows() {
        val p = plan(event("first", 1230), event("second", 1300, 1))
        val result = detect(p, listOf(995, 1105), frames(setOf(1020, 1130), setOf(990, 1100)))
        assertEquals(listOf("first", "second"), result.impacts.map { it.eventId })
        assertEquals(listOf(ms(1020), ms(1130)), result.impacts.map { it.sourceTick })
        assertTrue(detect(p, listOf(995), frames(setOf(1020), setOf(990))).impacts.isEmpty())
    }

    @Test fun competingHitsAndUnresolvedCountersAbstain() {
        val audio = listOf(995, 1105)
        val vision = frames(setOf(1020, 1130), setOf(990, 1100))
        val ambiguous = detect(plan(event("kill", 1230)), audio, vision)
        assertEquals("ambiguous-hits", ambiguous.reason)
        assertTrue(ambiguous.impacts.isEmpty())
        val flagged = detect(plan(event("kill", 1230), event("flag", 1300, 1, true)), audio, vision)
        assertEquals("nearby-unresolved-counter", flagged.reason)
        assertTrue(flagged.impacts.isEmpty())
        val retained = plan(event("kill", 1230))
        val excluded = ShotImpactDetector.analyze(ShotImpactDetector.windows(retained).single(),
            listOf(ShotTransient(ms(995), 12.0)), vision, retained, listOf(event("excluded", 1300, 1)))
        assertEquals("nearby-unresolved-counter", excluded.reason)
    }

    @Test fun anAmbiguousLaterMarkerCannotBeDiscardedToMakeAnEarlierHitFit() {
        val p = plan(event("kill", 1230))
        val result = detect(p, listOf(995, 1045), frames(setOf(1020, 1070), setOf(990, 1040)))
        assertEquals("ambiguous-acoustic-impulses", result.reason)
        assertTrue(result.impacts.isEmpty())
    }

    @Test fun redOnsetStillRequiresAudioAndWeaponMotion() {
        val p = plan(event("kill", 1230))
        val f = frames(emptySet(), setOf(990)).map {
            if (it.tick == ms(1020)) it.copy(redMarker = 18.0) else it
        }
        assertEquals(ms(1020), detect(p, listOf(995), f).impacts.single().sourceTick)
        assertTrue(detect(p, emptyList(), f).impacts.isEmpty())
        assertTrue(detect(p, listOf(995), f.map { it.copy(flash = false, localMotion = false) }).impacts.isEmpty())
    }

    @Test fun weakAudioRequiresTightlySpacedStrongVisualCorroboration() {
        val p = plan(event("kill", 1230))
        val w = ShotImpactDetector.windows(p).single()
        val sound = listOf(ShotTransient(ms(995), 4.0, soft = true))
        val vision = frames(emptySet(), setOf(990)).map {
            if (it.tick == ms(1020)) it.copy(redMarker = 18.0) else it
        }
        assertEquals(ms(1020), ShotImpactDetector.analyze(w, sound, vision, p).impacts.single().sourceTick)
        val weak = vision.map { if (it.redMarker > 0) it.copy(redMarker = 11.0) else it }
        assertTrue(ShotImpactDetector.analyze(w, sound, weak, p).impacts.isEmpty())
        val displaced = sound.map { it.copy(tick = ms(957)) }
        assertTrue(ShotImpactDetector.analyze(w, displaced, vision, p).impacts.isEmpty())
    }

    @Test fun strongScopedRedMarkerAllowsDelayedLocalRecoilWithoutBridgingCuts() {
        val p = plan(event("kill", 1230))
        val v = frames(emptySet(), setOf(1010)).map {
            if (it.tick == ms(1030)) it.copy(redMarker = 25.0) else it
        }
        assertEquals(ms(1030), detect(p, listOf(950), v).impacts.single().sourceTick)
        assertTrue(detect(p, listOf(950), v.map {
            if (it.tick == ms(1000)) it.copy(cut = true) else it
        }).impacts.isEmpty())
        assertTrue(detect(p, listOf(950), v.map {
            if (it.redMarker > 0) it.copy(redMarker = 16.0) else it
        }).impacts.isEmpty())
    }

    @Test fun fourRedRidgesRequireChromaContrastAndRejectUniformRed() {
        val vision = ShotVision()
        val w = 960
        val h = 432
        val hit = vision.observe(ms(1000), w, h, redChroma = { x, y ->
            val dx = kotlin.math.abs(x - 479)
            val dy = kotlin.math.abs(y - 215)
            if (dx in 9..18 && dy in 9..18 && kotlin.math.abs(dx-dy) <= 1) 220 else 128
        }) { _, _ -> 80 }
        assertTrue(hit.redMarker >= 10)
        val blank = vision.observe(ms(1010), w, h, redChroma = { _, _ -> 220 }) { _, _ -> 80 }
        assertEquals(0.0, blank.redMarker, 0.001)
        val centered = vision.observe(ms(1020), 961, 433, redChroma = { x, y ->
            val dx = kotlin.math.abs(x - 480)
            val dy = kotlin.math.abs(y - 216)
            if (dx == dy && dx in 7..18) 220 else 128
        }) { _, _ -> 80 }
        assertTrue(centered.redMarker >= 10)
    }

    @Test fun pcmTransientUsesPresentationTimeAndSuppressesGapArtifacts() {
        val audio = ShotAudio()
        fun chunk(startUs: Long, impulseAt: Int?): ByteBuffer {
            val pcm = ByteBuffer.allocate(480 * 2)
            repeat(480) { frame ->
                val x = if (impulseAt != null && frame >= impulseAt) {
                    if (frame % 2 == 0) 11000 else -11000
                } else 1
                pcm.putShort(x.toShort())
            }
            pcm.flip()
            audio.accept(pcm, startUs, 48000, 1, false)
            return pcm
        }
        repeat(9) { chunk(900_000L + it * 10_000, null) }
        chunk(990_000, 240)
        repeat(6) { chunk(1_000_000L + it * 10_000, null) }
        chunk(2_000_000, 0)
        assertEquals(ms(995) + 125L, audio.transients().single().tick)
    }

    @Test fun displayRelativeLumaDetectsAMarkerAndLocalFlashWithoutUsingCounterPixels() {
        val vision = ShotVision()
        val w = 1000
        val h = 500
        val step = h * .025 / 13
        val marker = buildSet {
            for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) for (r in 5..8) {
                add(((.5 + x * r * step / w) * (w - 1)).roundToInt() to
                    ((.5 + y * r * step / h) * (h - 1)).roundToInt())
            }
        }
        vision.observe(ms(970), w, h) { _, _ -> 50 }
        val flash = vision.observe(ms(990), w, h) { x, y ->
            if (x in 370..680 && y > 275) 200 else 50
        }
        val hit = vision.observe(ms(1020), w, h) { x, y ->
            if ((x to y) in marker) 235 else 50
        }
        assertTrue(flash.flash)
        assertTrue(flash.localMotion)
        assertFalse(hit.cut)
        assertEquals(4, hit.armCount)
        assertTrue(hit.marker > 28)
        val blank = vision.observe(ms(1040), w, h) { _, _ -> 240 }
        assertTrue(blank.cut)
        assertFalse(blank.flash)
    }
}
