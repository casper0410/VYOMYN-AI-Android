package com.vyomyn.ai

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.ghost.api.CreativeSample
import com.vyomyn.ai.ghost.creative.GemmaContract
import com.vyomyn.ai.ghost.creative.GemmaEvaluation
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.ReplayCreative
import com.vyomyn.ai.ghost.edit.ReplayCreativeSampler
import com.vyomyn.ai.ghost.sniper.SniperMotion
import com.vyomyn.ai.media.effects.VyomynColorMatrixEffect
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class GhostCreativeRecoveryTest {
    @Test fun actionBoundariesReactToBuildupAndSceneChangesWhileKeepingTheCounter() {
        val shot = 24_000_000L
        val event = EditNet.Event("hit", shot + 840_000, shot + 1_200_000, null,
            false, shot + 830_000, shot + 1_560_000)
        fun samples(movement: Float, cut: Long? = null) = (12..45).map {
            val tick = it * 750_000L
            CreativeSample(tick, if (tick in 14_250_000..19_500_000) movement else 0f,
                .1f, .4f, .8f, .26f, tick == cut)
        }
        val quiet = ReplayCreative.context(event, shot, samples(0f), AutoMontageMode.SNIPER)
        val active = ReplayCreative.context(event, shot, samples(.14f), AutoMontageMode.SNIPER)
        val cut = ReplayCreative.context(event, shot, samples(.14f, 17_250_000L), AutoMontageMode.SNIPER)
        assertTrue(active.start < cut.start && cut.start < quiet.start)
        assertTrue(quiet.start < shot && quiet.end >= event.protectEnd)
        assertTrue(active.start >= shot - 15_750_000)
    }

    @Test fun darkWarmAndBrightCoolClipsReceiveDifferentBoundedRenderedGrades() {
        fun sample(levels: IntArray, cast: Int): List<CreativeSample> {
            val sampler = ReplayCreativeSampler()
            val rgb = ByteArray(300)
            repeat(100) { i ->
                val level = levels[i % levels.size]
                rgb[3 * i] = (level + cast).coerceIn(0, 255).toByte()
                rgb[3 * i + 1] = level.toByte()
                rgb[3 * i + 2] = (level - cast).coerceIn(0, 255).toByte()
            }
            return (0..4).map { sampler.sample(it * 750_000L, rgb) }
        }
        val warm = sample(intArrayOf(30, 63, 88, 143), 17)
        val cool = sample(intArrayOf(110, 160, 210, 248), -15)
        val mode = AutoMontageMode.SNIPER
        val reference = ReplayCreative.grade(warm + cool, mode)
        val darkGrade = ReplayCreative.grade(warm, mode, reference)
        val lightGrade = ReplayCreative.grade(cool, mode, reference)
        assertTrue(darkGrade.exposure > lightGrade.exposure)
        assertTrue(darkGrade.temperature < 0 && lightGrade.temperature > 0)
        assertTrue(darkGrade.shadows > 0 && lightGrade.highlights < 0)
        assertFalse(darkGrade.isNeutral)
        assertFalse(lightGrade.isNeutral)
        val a = VyomynColorMatrixEffect.buildColorMatrix4x4(darkGrade)
        val b = VyomynColorMatrixEffect.buildColorMatrix4x4(lightGrade)
        assertFalse(a.contentEquals(b))
        assertTrue(a.all { it.isFinite() && abs(it) <= 1.2f })
        assertTrue("positive contrast keeps a nonnegative black intercept", a[12] >= -1e-6f)
    }

    @Test fun smoothRampPreservesShotClockAndReturnsToUnitSpeed() {
        val ramp = SniperMotion.Ramp(0L, 650_000L, fine = true)
        val points = (0..24).map { ramp.rateAt(ramp.startOffsetUs + it * 24_000L) }
        assertTrue(points.min() < .80f)
        assertTrue(points.max() > 1.25f)
        assertTrue(points.zipWithNext().all { (a, b) -> abs(a - b) < .12f })
        assertTrue(ramp.neutralDuration())
        val after = ramp.outputStartUs + ramp.durationUs + 72_000.0
        assertEquals(after, ramp.sourceTime(after), 0.0)
        assertEquals(1f, points.last(), 0f)
    }

    @Test fun isolatedGemmaCasesSeparateTrueAbstentionFromValidationFailures() {
        val cases = GemmaEvaluation.isolated
        assertEquals(3, cases.size)
        assertTrue(cases.all { it.evaluation != null && it.prompt(it.safe).contains("verified", ignoreCase = true) })
        assertEquals(emptyList<Int>(), GemmaContract.inspect("""{"ids":[]}""", 1).ids)
        assertEquals("id-out-of-range", GemmaContract.inspect("""{"ids":[2]}""", 1).rejection)
        assertEquals("duplicate-id", GemmaContract.inspect("""{"ids":[0,0]}""", 1).rejection)
    }
}
