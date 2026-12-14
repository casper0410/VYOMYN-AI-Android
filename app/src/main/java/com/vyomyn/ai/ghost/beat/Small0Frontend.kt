package com.vyomyn.ai.ghost.beat

import kotlin.math.*
import kotlinx.serialization.Serializable

/** Small0's 50 Hz network clock. Values are sigmoid scores, not calibrated probabilities. */
@Serializable
data class Small0Peak(val frame: Int, val beat: Float, val downbeat: Float)

internal object Small0Output {
    const val FRAMES = 768
    const val BINS = 128
    const val BORDER = 64
    const val CORE = FRAMES - 2 * BORDER

    fun peaks(logits: FloatArray): List<Small0Peak> {
        require(logits.size % 2 == 0 && logits.all { it.isFinite() })
        val count = logits.size / 2
        fun maxima(channel: Int): List<Int> = (0 until count).filter { i ->
            val x = logits[2 * i + channel]
            x > 0 && (maxOf(0, i - 3)..minOf(count - 1, i + 3)).none { j ->
                val y = logits[2 * j + channel]
                y > x || (y == x && j < i)
            }
        }
        fun sigmoid(x: Float): Float = (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
        val beats = maxima(0)
        val down = mutableMapOf<Int, Float>()
        for (peak in maxima(1)) {
            val nearest = beats.minByOrNull { abs(it - peak) } ?: break
            if (abs(nearest - peak) <= 4) {
                val confidence = sigmoid(logits[2 * peak + 1])
                down[nearest] = maxOf(down[nearest] ?: 0f, confidence)
            }
        }
        return beats.map { Small0Peak(it, sigmoid(logits[2 * it]), down[it] ?: 0f) }
    }
}

/** Centered 22.05 kHz magnitude STFT with Slaney-spaced mel bands.
 * Source PCM is the same 48 kHz media clock used by WSOLA. Each hop is exactly 960
 * source samples. The centered polyphase FIR has zero group-delay offset. */
internal class Small0Frontend(private val sourceFrames: Int, private val source: (Int) -> Double) {
    private val samples = ((sourceFrames.toLong() * 147 + 160) / 320).toInt()
    val frameCount = samples / 441 + 1

    private val size = 1024
    private val taps = 96
    private val kernel = Array(147) { phase ->
        val coefficients = DoubleArray(taps) { tap ->
            val x = tap - taps / 2 + 1 - phase / 147.0
            val angle = .45 * PI * x
            val sinc = if (abs(angle) < 1e-12) .45 else .45 * sin(angle) / angle
            sinc * (.42 + .5 * cos(2 * PI * x / taps) + .08 * cos(4 * PI * x / taps))
        }
        val normalizer = coefficients.sum()
        DoubleArray(taps) { coefficients[it] / normalizer }
    }
    private val window = DoubleArray(size) { (.5 - .5 * cos(2 * PI * it / size)) / sqrt(size.toDouble()) }
    private val real = DoubleArray(size)
    private val imaginary = DoubleArray(size)
    private val ring = DoubleArray(size)
    private val magnitude = DoubleArray(size / 2 + 1)
    private var last = -2

    private data class Band(val first: Int, val weights: DoubleArray)
    private val bands: Array<Band> = run {
        val logStep = ln(6.4) / 27
        fun mel(hz: Double) = if (hz < 1000) hz / (200.0 / 3) else 15 + ln(hz / 1000) / logStep
        fun hz(mel: Double) = if (mel < 15) mel * (200.0 / 3) else 1000 * exp(logStep * (mel - 15))
        val firstMel = mel(30.0)
        val step = (mel(11000.0) - firstMel) / (Small0Output.BINS + 1)
        val edges = DoubleArray(Small0Output.BINS + 2) { hz(firstMel + it * step) }
        Array(Small0Output.BINS) { i ->
            val l = edges[i]
            val c = edges[i + 1]
            val r = edges[i + 2]
            val first = ceil(l * size / 22050).toInt()
            val end = minOf(size / 2, floor(r * size / 22050).toInt())
            Band(first, DoubleArray(maxOf(0, end - first + 1)) { j ->
                val f = (first + j) * 22050.0 / size
                maxOf(0.0, minOf((f - l) / (c - l), (r - f) / (r - c)))
            })
        }
    }

    init { require(sourceFrames >= 48000) }

    private fun sample(index: Int): Double {
        val reflected = when {
            index < 0 -> -index
            index >= samples -> 2 * samples - 2 - index
            else -> index
        }
        val numerator = reflected.toLong() * 320
        val position = (numerator / 147).toInt()
        val coefficients = kernel[(numerator % 147).toInt()]
        var value = 0.0
        for (tap in coefficients.indices) {
            val at = position + tap - taps / 2 + 1
            if (at in 0 until sourceFrames) value += coefficients[tap] * source(at)
        }
        return value
    }

    fun frame(frame: Int, output: FloatArray, offset: Int) {
        if (frame !in 0 until frameCount) {
            output.fill(0f, offset, offset + Small0Output.BINS)
            return
        }
        val start = frame * 441 - size / 2
        val begin = if (frame == last + 1) size - 441 else 0
        for (i in begin until size) ring[(start + i) and (size - 1)] = sample(start + i)
        for (i in real.indices) real[i] = ring[(start + i) and (size - 1)] * window[i]
        imaginary.fill(0.0)
        BeatSync.fft(real, imaginary)
        for (bin in magnitude.indices) magnitude[bin] = hypot(real[bin], imaginary[bin])
        for ((i, band) in bands.withIndex()) {
            var energy = 0.0
            for (j in band.weights.indices) energy += band.weights[j] * magnitude[band.first + j]
            output[offset + i] = ln1p(1000 * energy).toFloat()
        }
        last = frame
    }
}
