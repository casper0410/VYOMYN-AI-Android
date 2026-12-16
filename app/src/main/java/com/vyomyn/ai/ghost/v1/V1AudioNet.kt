package com.vyomyn.ai.ghost.v1

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

internal data class V1BeatBand(val interval: Double, val chroma: DoubleArray, val mfcc: DoubleArray, val rms: Double) {
    init {
        require(interval > 0 && interval.isFinite() && rms >= 0 && rms.isFinite())
        require(chroma.size == 12 && mfcc.size == 12 && chroma.all(Double::isFinite) && mfcc.all(Double::isFinite))
    }
}

/** One row per beat interval with the means defined by the reference backend. */
internal data class V1MusicFeatures(val beatSamples: LongArray, val bands: List<V1BeatBand>) {
    init {
        require(beatSamples.size == bands.size + 1 && beatSamples.isNotEmpty() && beatSamples.first() >= 0)
        require((1 until beatSamples.size).all { beatSamples[it] > beatSamples[it - 1] })
    }
}

internal data class V1Phrase(val start: Long, val end: Long, val compatibility: Double) {
    val length get() = end - start
}
internal data class V1MusicExtension(val insertion: Long, val phrases: List<V1Phrase>, val overlap: Long, val score: Double)
internal enum class V1MusicStatus { GAMEPLAY_ONLY, ORIGINAL_TRIMMED, NATURAL_END_FALLBACK, COMPATIBLE_EXTENSION }

internal object V1PhrasePlanner {
    fun choose(features: V1MusicFeatures, original: Long, target: Long, checkpoint: () -> Unit = {}): V1MusicExtension? {
        if (target <= original) return null
        val extra = target - original
        val beats = features.beatSamples
        require(beats.last() <= original)
        var best: V1MusicExtension? = null
        for (b in 6 until beats.size - 3) {
            checkpoint()
            val end = beats[b]
            if (end < original * .45 || end > original * .85) continue
            val options = listOf(4, 8, 16, 32, 64).mapNotNull { span ->
                val a = b - span
                if (a < 2 || beats[a] < original * .10 || end - beats[a] < 96_000) return@mapNotNull null
                val score = (-2..1).sumOf { similarity(features.bands[a + it], features.bands[b + it]) } / 4
                if (score >= .72) V1Phrase(beats[a], end, score) else null
            }
            for (p in options) for (q in options) for (n in 0..12) for (m in 0..12 - n) {
                val count = n + m
                if (count == 0) continue
                val inserted = n * p.length + m * q.length
                val overlap = (inserted - extra).toDouble() / count
                if (overlap !in 480.0..5760.0) continue
                val score = (n * p.compatibility + m * q.compatibility) / count - .012 * count - .03 * overlap / 5760
                if (best == null || score > best.score) {
                    best = V1MusicExtension(end, List(n) { p } + List(m) { q }, inserted - extra, score)
                }
            }
        }
        return best
    }

    private fun similarity(a: V1BeatBand, b: V1BeatBand): Double {
        val dot = a.chroma.indices.sumOf { a.chroma[it] * b.chroma[it] }
        val norm = sqrt(a.chroma.sumOf { it * it }) * sqrt(b.chroma.sumOf { it * it })
        val harmony = maxOf(0.0, dot / maxOf(norm, 1e-9))
        val timbre = exp(-a.mfcc.indices.sumOf { abs(a.mfcc[it] - b.mfcc[it]) } / a.mfcc.size)
        val energy = exp(-abs(ln((a.rms + 1e-6) / (b.rms + 1e-6))))
        val rhythm = minOf(a.interval, b.interval) / maxOf(a.interval, b.interval, 1e-6)
        return .35 * harmony + .25 * timbre + .20 * energy + .20 * rhythm
    }
}

/** Fixed stereo little-endian float audio. Callers own files and copy on the job's private volume. */
internal class V1FloatPcm(file: File, write: Boolean = false) : AutoCloseable {
    private val handle = RandomAccessFile(file, if (write) "rw" else "r")
    private val buffer = ByteBuffer.allocate(8192 * 8).order(ByteOrder.LITTLE_ENDIAN)
    val frames get() = handle.length() / 8

    init {
        if (write) handle.setLength(0)
        else if (handle.length() % 8 != 0L) {
            handle.close()
            error("Invalid stereo float PCM")
        }
    }

    fun read(start: Long, count: Int, target: FloatArray) {
        require(start >= 0 && count in 0..8192 && target.size >= 2 * count)
        val available = minOf(count.toLong(), (frames - start).coerceAtLeast(0)).toInt()
        handle.seek(start * 8)
        handle.readFully(buffer.array(), 0, available * 8)
        buffer.clear()
        for (i in 0 until available * 2) target[i] = buffer.float.also { require(it.isFinite()) }
        target.fill(0f, available * 2, count * 2)
    }

    fun write(start: Long, count: Int, samples: FloatArray) {
        require(start in 0..frames && count in 0..8192 && samples.size >= count * 2)
        buffer.clear()
        for (i in 0 until count * 2) buffer.putFloat(samples[i].also { require(it.isFinite()) })
        handle.seek(start * 8)
        handle.write(buffer.array(), 0, count * 8)
    }

    override fun close() = handle.close()
}

internal object V1AudioNet {
    private const val VOLUME_BLOCK = 4800
    private const val DUCK_BLOCK = 960
    private const val FADE_FRAMES = 60_000
    const val MAX_PCM_PEAK = .85f

    /** Exact source intro/ending policy, independent of unknown feature backends. */
    fun fit(source: File, target: Long, destination: File, features: V1MusicFeatures?, checkpoint: () -> Unit = {}): V1MusicStatus {
        require(target > 0 && !destination.exists())
        var complete = false
        try {
            V1FloatPcm(source).use { input ->
                require(input.frames > 0)
                val extension = features?.let { V1PhrasePlanner.choose(it, input.frames, target, checkpoint) }
                val ending = if (extension != null) target else minOf(input.frames, target)
                V1FloatPcm(destination, true).use { output ->
                    val block = FloatArray(8192 * 2)
                    fun copy(from: Long, count: Long) {
                        var offset = 0L
                        while (offset < count) {
                            checkpoint()
                            val n = minOf(count - offset, 8192).toInt()
                            input.read(from + offset, n, block)
                            output.write(output.frames, n, block)
                            offset += n
                        }
                    }
                    when {
                        extension == null -> copy(0, target) // V1FloatPcm pads beyond the genuine ending with zeros.
                        else -> {
                            copy(0, extension.insertion)
                            val base = extension.overlap / extension.phrases.size
                            val remainder = extension.overlap % extension.phrases.size
                            val head = FloatArray(5760 * 2)
                            for ((index, phrase) in extension.phrases.withIndex()) {
                                checkpoint()
                                val overlap = (base + if (index < remainder) 1 else 0).toInt()
                                val join = output.frames - overlap
                                require(overlap in 480..5760 && join >= 0 && overlap < phrase.length)
                                output.read(join, overlap, block)
                                input.read(phrase.start, overlap, head)
                                for (i in 0 until overlap) for (ch in 0..1) {
                                    val alpha = i.toFloat() / (overlap - 1)
                                    val at = i * 2 + ch
                                    block[at] = block[at] * (1f - alpha) + head[at] * alpha
                                }
                                output.write(join, overlap, block)
                                copy(phrase.start + overlap, phrase.length - overlap)
                            }
                            copy(extension.insertion, input.frames - extension.insertion)
                        }
                    }
                    require(output.frames == target) { "Fitted audio differs from output sample clock" }
                    val fade = minOf(ending, FADE_FRAMES.toLong())
                    var offset = 0L
                    while (offset < fade) {
                        checkpoint()
                        val n = minOf(fade - offset, 8192).toInt()
                        val start = ending - fade + offset
                        output.read(start, n, block)
                        for (i in 0 until n) {
                            val gain = if (fade == 1L) 1f else (1.0 - (offset + i).toDouble() / (fade - 1)).toFloat()
                            block[2*i] *= gain
                            block[2*i+1] *= gain
                        }
                        output.write(start, n, block)
                        offset += n
                    }
                }
                complete = true
                return when {
                    extension != null -> V1MusicStatus.COMPATIBLE_EXTENSION
                    input.frames >= target -> V1MusicStatus.ORIGINAL_TRIMMED
                    else -> V1MusicStatus.NATURAL_END_FALLBACK
                }
            }
        } finally { if (!complete) destination.delete() }
    }

    data class MixResult(val duckingDb: Double, val inputPeak: Float)

    fun mix(gameplay: File, music: File?, target: Long, destination: File, checkpoint: () -> Unit = {}): MixResult {
        require(target > 0 && !destination.exists())
        var complete = false
        try {
            V1FloatPcm(gameplay).use { game ->
                val song = music?.let { V1FloatPcm(it) }
                try {
                    require(song == null || song.frames == target)
                    val gameGain = if (song == null) 1f else .40f * normalize(game, target, checkpoint)
                    val musicGain = if (song == null) 0f else .60f * normalize(song, target, checkpoint)
                    val gameBlock = FloatArray(VOLUME_BLOCK * 2)
                    val songBlock = FloatArray(DUCK_BLOCK * 2)
                    val envelope = if (song == null) DoubleArray(0) else energy(game, target, gameGain, gameBlock, checkpoint)
                    V1FloatPcm(destination, true).use { result ->
                        var peak = 0f
                        var at = 0L
                        while (at < target) {
                            checkpoint()
                            val n = minOf(DUCK_BLOCK.toLong(), target - at).toInt()
                            game.read(at, n, gameBlock)
                            song?.read(at, n, songBlock)
                            val index = (at / DUCK_BLOCK).toInt()
                            val current = envelope.getOrElse(index) { 0.0 }
                            val next = envelope.getOrElse(index + 1) { current }
                            for (i in 0 until n) {
                                val duck = 10.0.pow(-(current + (next - current) * i / DUCK_BLOCK) / 20).toFloat()
                                for (ch in 0..1) {
                                    val j = 2 * i + ch
                                    val mixed = gameBlock[j] * gameGain + songBlock[j] * musicGain * duck
                                    gameBlock[j] = mixed
                                    peak = maxOf(peak, abs(mixed))
                                }
                            }
                            result.write(at, n, gameBlock)
                            at += n
                        }
                        if (peak > MAX_PCM_PEAK) {
                            val scale = MAX_PCM_PEAK / peak
                            at = 0L
                            while (at < target) {
                                checkpoint()
                                val n = minOf(VOLUME_BLOCK.toLong(), target - at).toInt()
                                result.read(at, n, gameBlock)
                                for (j in 0 until 2 * n) gameBlock[j] *= scale
                                result.write(at, n, gameBlock)
                                at += n
                            }
                        }
                        complete = true
                        return MixResult(envelope.maxOrNull() ?: 0.0, peak)
                    }
                } finally { song?.close() }
            }
        } finally { if (!complete) destination.delete() }
    }

    private fun normalize(input: V1FloatPcm, frames: Long, checkpoint: () -> Unit): Float {
        val count = Math.toIntExact(frames / VOLUME_BLOCK)
        if (count == 0) return 1f
        val block = FloatArray(VOLUME_BLOCK * 2)
        val values = DoubleArray(count) { index ->
            checkpoint()
            input.read(index.toLong() * VOLUME_BLOCK, VOLUME_BLOCK, block)
            sqrt(block.sumOf { it.toDouble() * it } / block.size + 1e-12)
        }
        val threshold = maxOf(.001, values.maxOrNull()!! * .05)
        val active = values.filter { it > threshold }.sorted()
        if (active.isEmpty()) return 1f
        val median = (active[(active.size - 1) / 2] + active[active.size / 2]) / 2
        return 10.0.pow((20 * log10(.1 / median)).coerceIn(-12.0, 12.0) / 20).toFloat()
    }

    private fun energy(game: V1FloatPcm, frames: Long, gain: Float, block: FloatArray, check: () -> Unit): DoubleArray {
        val values = DoubleArray(Math.toIntExact((frames - 1) / DUCK_BLOCK + 1)) { index ->
            check()
            val start = index.toLong() * DUCK_BLOCK
            val n = minOf(DUCK_BLOCK.toLong(), frames - start).toInt()
            game.read(start, n, block)
            var sum = 0.0
            for (i in 0 until 2 * n) {
                val value = (block[i] * gain).toDouble()
                sum += value * value
            }
            sqrt(sum / (2 * DUCK_BLOCK) + 1e-12)
        }
        val sorted = values.sortedArray()
        val position = (sorted.size - 1) * .85
        val lo = position.toInt()
        val threshold = maxOf(.012, sorted[lo] + (sorted[minOf(lo + 1, sorted.lastIndex)] - sorted[lo]) * (position - lo))
        var current = 0.0
        for (i in values.indices) {
            val target = ((values[i] / threshold - 1) / 1.5).coerceIn(0.0, 1.0) * 3
            val tau = if (target > current) .035 else .25
            val coefficient = exp(-.020 / tau)
            current = coefficient * current + (1 - coefficient) * target
            values[i] = current
        }
        return values
    }
}

/** ITU-R BS.1770-5 Annex 2 4x interpolation FIR for decoded 48 kHz float samples. */
internal class V1TruePeak {
    companion object {
        val LIMIT = 10.0.pow(-1.0 / 20)
        private val phase0 = doubleArrayOf(.001708984375,.010986328125,-.0196533203125,.033203125,
            -.0594482421875,.1373291015625,.97216796875,-.102294921875,.047607421875,-.026611328125,.014892578125,-.00830078125)
        private val phase1 = doubleArrayOf(-.0291748046875,.029296875,-.0517578125,.089111328125,
            -.16650390625,.465087890625,.77978515625,-.2003173828125,.1015625,-.0582275390625,.0330810546875,-.0189208984375)
        private val phases = arrayOf(phase0, phase1, phase1.reversedArray(), phase0.reversedArray())
    }

    private val left = DoubleArray(12)
    private val right = DoubleArray(12)
    private var cursor = 0
    private var peak = 0.0
    private var finished = false

    fun accept(l: Double, r: Double) {
        check(!finished)
        require(l.isFinite() && r.isFinite())
        peak = maxOf(peak, abs(l), abs(r))
        left[cursor] = l
        right[cursor] = r
        for (phase in phases) {
            var sumL = 0.0
            var sumR = 0.0
            for (i in phase.indices) {
                val at = (cursor + phase.size - i) % phase.size
                sumL += phase[i] * left[at]
                sumR += phase[i] * right[at]
            }
            peak = maxOf(peak, abs(sumL), abs(sumR))
        }
        cursor = (cursor + 1) % left.size
    }

    fun finish(): Double {
        if (!finished) {
            repeat(left.size - 1) { accept(0.0, 0.0) }
            finished = true
        }
        return peak
    }
}

internal fun v1Pcm16(data: Float, gain: Double): Short =
    round(data * gain * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
