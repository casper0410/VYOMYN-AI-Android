package com.vyomyn.ai

import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.beat.Small0Frontend
import com.vyomyn.ai.ghost.beat.Small0Output
import com.vyomyn.ai.ghost.beat.Small0Peak
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class Small0BeatTest {
    @Test fun centeredResamplePlacesImpulseOnTheOriginalClockAtSeveralPositions() {
        val sourceFrames = 48_000 * 3
        val events = listOf(10, 67, 128)
        val analysis = Small0Frontend(sourceFrames) { at -> if (events.any { at == it * 960 }) 1.0 else 0.0 }
        val mel = FloatArray(128)
        val envelope = DoubleArray(analysis.frameCount) { index ->
            analysis.frame(index, mel, 0)
            mel.sum().toDouble()
        }
        assertEquals(151, analysis.frameCount)
        for (pulse in events) {
            assertTrue(envelope[pulse] > 0)
            assertEquals(pulse, (pulse-2..pulse+2).maxBy { envelope[it] })
            assertEquals(pulse * 120_000L, pulse * 960 * (BeatSync.CLOCK / 48_000))
        }
        val check = FloatArray(128)
        analysis.frame(67, check, 0) // seek path and rolling cache agree
        assertEquals(envelope[67], check.sum().toDouble(), 1e-5)
        analysis.frame(-1, check, 0)
        assertTrue(check.all { it == 0f })
    }

    @Test fun melScaleAndNormalizationMatchPinnedTorchaudioToneFixture() {
        val frontend = Small0Frontend(3 * 48000) { index ->
            val t = index / 48000.0
            (.3 * sin(2 * PI * 440 * t) + .2 * sin(2 * PI * 1760 * t)).toFloat().toDouble()
        }
        val mel = FloatArray(128)
        frontend.frame(50, mel, 0)
        // Reference is upstream LogMelSpect on soxr-resampled float32 PCM.
        assertEquals(7.771565, mel[15].toDouble(), .02)
        assertEquals(7.117712, mel[16].toDouble(), .02)
        assertEquals(7.477855, mel[58].toDouble(), .02)
        assertEquals(7.283982, mel[59].toDouble(), .02)
    }

    @Test fun neighboringPeaksDebounceAndDownbeatsAssociateWithin80ms() {
        val logits = FloatArray(230 * 2) { -10f }
        logits[24 * 2] = 2f
        logits[25 * 2] = 3f
        logits[27 * 2 + 1] = 2f
        logits[53 * 2] = 2f
        logits[112 * 2 + 1] = 2f // unpaired downbeat
        val result = Small0Output.peaks(logits)
        assertEquals(listOf(25, 53), result.map { it.frame })
        assertTrue(result[0].beat > .9 && result[0].downbeat > .85)
        assertEquals(0f, result[1].downbeat, 0f)
    }

    @Test fun refinedCueUsesDspClockAndPreservesNetworkConfidence() {
        val peaks = listOf(25, 50, 75, 100, 125).map { Small0Peak(it, .92f, if (it == 50) .89f else 0f) }
        val on = DoubleArray(700) { .1 }
        on[105] = 3.0 // model 500 ms, corroborated spectral peak at 525 ms
        on[150] = 3.0 // halfway accent
        on[221] = 4.0 // outside refinement range for 1000 ms
        val pulse = requireNotNull(BeatSync.refineSmall0(peaks, on, DoubleArray(700) { 1.0 }))
        assertEquals(120.0, pulse.bpm, 1e-8)
        val refined = pulse.cues.first()
        assertEquals(.525, refined.sec, 1e-8)
        assertEquals(.92f, requireNotNull(refined.beatConfidence), 0f)
        assertTrue(pulse.cues.any { it.kind == "accent" && it.sec == .75 })
        val down = pulse.cues.single { it.bar == 1 }
        assertEquals(1.0, down.sec, 1e-8)
        assertEquals(.89f, requireNotNull(down.downbeatConfidence), 0f)
    }

    @Test fun arrangementPreservesConfidenceAndOrderOnTheMappedTimeline() {
        val source = (0..11).map {
            BeatSync.Cue(.2 + .5 * it, "strong", 1.0, 1, .92f, .83f)
        }
        val warp = requireNotNull(BeatSync.plan(source, listOf(BeatSync.Target(6_000_000, true)),
            4.0, 7.0, {}))
        assertTrue(warp.mapped.isNotEmpty())
        assertTrue(warp.mapped.all { it.beatConfidence == .92f && it.downbeatConfidence == .83f })
        assertTrue(warp.mapped.zipWithNext().all { (a, b) -> a.sec < b.sec })
        assertTrue(warp.mapped.all { it.sec in 0.0..<4.0 })
    }

    @Test fun malformedAndMissingModelOutputsFallBackToExactLegacyDsp() {
        fun sample(i: Int): Double {
            val delta = i % 8000
            return if (delta < 1000) sin(2*PI*80*delta/16000) * (1 - delta / 1000.0).pow(3) else 0.0
        }
        val legacy = BeatSync.pulse(16000 * 8, {}, ::sample)
        assertNotNull(legacy)
        assertEquals(legacy, BeatSync.cuePulse(16000*8, {}, null, ::sample))
        assertEquals(legacy, BeatSync.cuePulse(16000*8, {}, emptyList(), ::sample))
        val corrupt = listOf(25, 50, 75, 100).map { Small0Peak(it, Float.NaN, 1f) }
        assertEquals(legacy, BeatSync.cuePulse(16000*8, {}, corrupt, ::sample))
    }
}
