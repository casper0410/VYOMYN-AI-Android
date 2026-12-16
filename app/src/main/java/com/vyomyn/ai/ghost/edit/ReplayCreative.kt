package com.vyomyn.ai.ghost.edit

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.ghost.api.CreativeSample
import kotlin.math.abs

internal class ReplayCreativeSampler {
    private var previous = IntArray(0)
    private var previousTick = 0L

    fun sample(tick: Long, rgb: ByteArray): CreativeSample {
        val pixels = IntArray(rgb.size / 3)
        var saturation = 0f
        var redBlue = 0
        var green = 0f
        var balancePixels = 0
        for (i in pixels.indices) {
            val r = rgb[i * 3].toInt() and 255
            val g = rgb[i * 3 + 1].toInt() and 255
            val b = rgb[i * 3 + 2].toInt() and 255
            pixels[i] = (54 * r + 183 * g + 19 * b) shr 8
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            saturation += chroma / 255f
            // Use near-neutral midtones as the illuminant proxy. Saturated art and
            // HUD colours are deliberate and must not drive white balance.
            if (pixels[i] in 45..215 && chroma <= 44) {
                redBlue += r - b
                green += g - (r + b) / 2f
                balancePixels++
            }
        }
        val contiguous = previous.size == pixels.size && tick - previousTick in 1..1_500_000
        val movement = if (contiguous) pixels.indices.sumOf { abs(pixels[it] - previous[it]) } /
            (255f * pixels.size) else 0f
        val changed = contiguous && movement > .21f && pixels.indices.count {
            abs(pixels[it] - previous[it]) >= 45
        } > pixels.size * .48f
        previous = pixels
        previousTick = tick
        val ordered = pixels.sortedArray()
        fun percentile(p: Int) = ordered[ordered.lastIndex * p / 100] / 255f
        val balance = if (balancePixels >= pixels.size / 8) 255f * balancePixels else Float.POSITIVE_INFINITY
        return CreativeSample(tick, movement, percentile(10), percentile(50), percentile(92),
            saturation / pixels.size, changed, redBlue / balance, green / balance)
    }
}

internal object ReplayCreative {
    private const val SECOND = 6_000_000L

    fun inRange(samples: List<CreativeSample>, start: Long, end: Long): List<CreativeSample> {
        fun lowerBound(tick: Long) = samples.binarySearchBy(tick) { it.tick }.let { if (it < 0) -it - 1 else it }
        return samples.subList(lowerBound(start), lowerBound(end))
    }

    fun context(event: EditNet.Event, impact: Long?, samples: List<CreativeSample>,
                mode: AutoMontageMode): EditNet.Window {
        val anchor = impact ?: event.change
        val sniper = mode == AutoMontageMode.SNIPER
        val local = inRange(samples, anchor - 3 * SECOND, event.protectEnd + 2 * SECOND)
        if (local.size < 4) return EditNet.Window(minOf(event.protectStart, anchor - SECOND), event.protectEnd + SECOND)
        val activity = local.map { it.movement }.sorted()
        val floor = (activity[activity.size / 3] * 1.6f).coerceIn(.030f, .105f)
        val lead = if (sniper && impact != null) 780_000L else 570_000L
        val recovery = if (sniper && impact != null) 1_380_000L else 550_000L
        var start = minOf(event.protectStart, anchor - lead * 6)
        var end = maxOf(event.protectEnd, anchor + recovery * 6)
        val beforeAction = minOf(event.protectStart, anchor)
        val sceneStart = local.lastOrNull { it.sceneChange && it.tick <= beforeAction }?.tick ?: Long.MIN_VALUE
        val sceneEnd = local.firstOrNull { it.sceneChange && it.tick >= event.protectEnd }?.tick ?: Long.MAX_VALUE
        start = maxOf(start, sceneStart)
        end = minOf(end, sceneEnd)
        var lastActive = start
        for (s in local.asReversed()) {
            if (s.tick >= start) continue
            if (s.tick <= sceneStart || lastActive - s.tick > 3_000_000 || anchor - s.tick > 15_000_000) break
            if (s.movement >= floor) {
                lastActive = s.tick
                start = maxOf(sceneStart, s.tick - 750_000)
            }
        }
        lastActive = end
        for (s in local) {
            if (s.tick <= end) continue
            if (s.tick >= sceneEnd || s.tick - lastActive > 2_250_000 || s.tick - anchor > 10_500_000) break
            if (s.movement >= floor) {
                lastActive = s.tick
                end = minOf(sceneEnd, s.tick + 750_000)
            }
        }
        return EditNet.Window(start, end)
    }

    fun grade(samples: List<CreativeSample>, mode: AutoMontageMode,
              reference: ColorGradeSettings? = null): ColorGradeSettings {
        if (samples.size < 3) return reference ?: ColorGradeSettings()
        fun median(value: (CreativeSample) -> Float): Float = samples.map(value).sorted()[samples.size / 2]
        val dark = median { it.dark }
        val mid = median { it.mid }
        val light = median { it.light }
        val saturation = median { it.saturation }
        val sniper = mode == AutoMontageMode.SNIPER
        fun shared(local: Float, global: Float?) = if (global == null) local else .78f * local + .22f * global
        val exposure = shared((.46f - mid) * .18f, reference?.exposure)
            .coerceIn(-.05f, if (light >= .88f) .02f else .065f)
        val contrast = shared((.69f - (light - dark)) * .15f, reference?.contrast)
            .coerceIn(-.032f, if (sniper && dark > .09f) .055f else .033f)
        val lift = contrast.coerceAtLeast(0f)
        return ColorGradeSettings(
            exposure = exposure,
            contrast = contrast,
            // Offset the matrix's negative intercept before it can clip dark pixel detail.
            brightness = lift * .85f / .7f,
            saturation = shared((.34f - saturation) * .24f + if (sniper) .018f else 0f, reference?.saturation)
                .coerceIn(-.055f, if (saturation > .5f) 0f else .06f),
            temperature = shared(-median { it.redBlueCast } * .85f, reference?.temperature).coerceIn(-.085f, .085f),
            tint = shared(median { it.greenCast } * 1.15f, reference?.tint).coerceIn(-.065f, .065f),
            highlights = -((light - .82f).coerceAtLeast(0f) * .36f + lift * .52f),
            shadows = ((.13f - dark).coerceAtLeast(0f) * .48f)
        )
    }
}
