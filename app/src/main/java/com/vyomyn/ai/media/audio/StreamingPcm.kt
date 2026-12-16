package com.vyomyn.ai.media.audio

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.tanh

/**
 * One decoder at a time. A single disk-backed float sum preserves track order and
 * headroom until the final limiter. Neither clip duration nor overlap grows the heap.
 */
internal class StreamingPcm private constructor(
    private val file: RandomAccessFile,
    private val frames: Long,
    private val checkpoint: () -> Unit
) {
    companion object {
        const val RATE = 48_000
        const val BLOCK = 8192
        private const val BYTES = 8 // stereo float
        private const val US = 1_000_000L

        // Continuous value and slope at the knee. Auto Studio uses a stereo-linked
        // lookahead stage upstream and normally stays below this guard.
        fun limit(v: Float): Float {
            require(v.isFinite())
            val a = abs(v)
            if (a <= .92f) return v
            val magnitude = .92f + .08f * tanh(((a - .92f) / .08f).toDouble()).toFloat()
            return if (v < 0) -magnitude else magnitude
        }

        fun framesFor(durationUs: Long): Long {
            val count = Math.multiplyExact(durationUs.coerceAtLeast(100_000L), RATE.toLong()) / US
            require(count <= (0xffff_ffffL - 36) / 4) { "Mix exceeds the RIFF/WAV size limit" }
            return count
        }

        fun raw(file: File, durationUs: Long, checkpoint: () -> Unit, decode: (StreamingPcm) -> Unit) =
            rawFrames(file, framesFor(durationUs), checkpoint, decode)

        fun rawFrames(file: File, frames: Long, checkpoint: () -> Unit, decode: (StreamingPcm) -> Unit) {
            require(frames in 1..(0xffff_ffffL - 36) / 4) { "PCM output frame count is out of range" }
            RandomAccessFile(file, "rw").use { sum ->
                sum.setLength(0)
                val mixer = StreamingPcm(sum, frames, checkpoint)
                decode(mixer)
                mixer.flush()
                sum.setLength(frames * BYTES)
            }
        }

        fun render(
            wav: File, durationUs: Long, checkpoint: () -> Unit = {},
            decode: (StreamingPcm) -> Unit
        ) {
            val frames = framesFor(durationUs)
            val dir = requireNotNull(wav.absoluteFile.parentFile)
            dir.mkdirs()
            val scratch = File.createTempFile("mix-", ".f32", dir)
            var complete = false
            try {
                RandomAccessFile(scratch, "rw").use { sum ->
                    val mixer = StreamingPcm(sum, frames, checkpoint)
                    checkpoint()
                    decode(mixer)
                    mixer.flush()
                    wav.outputStream().buffered().use { mixer.writeWav(it) }
                    checkpoint()
                }
                complete = true
            } finally {
                scratch.delete()
                if (!complete) wav.delete()
            }
        }
    }

    private val bytes = ByteBuffer.allocate(BLOCK * BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val samples = bytes.asFloatBuffer()
    private var page = -1L

    private fun flush() {
        if (page < 0) return
        file.seek(page * BLOCK * BYTES)
        file.write(bytes.array())
        page = -1
    }

    private fun load(index: Long) {
        checkpoint()
        val offset = index * BLOCK * BYTES
        if (offset < file.length()) {
            file.seek(offset)
            file.readFully(bytes.array())
        } else {
            bytes.array().fill(0)
        }
    }

    var equalPower = false
    private var cursor = 0L
    fun append(left: Float, right: Float) {
        require(cursor < frames)
        add(cursor++, left, right)
    }

    private fun add(frame: Long, left: Float, right: Float) {
        val index = frame / BLOCK
        if (index != page) {
            flush()
            load(index)
            page = index
        }
        val i = (frame % BLOCK).toInt() * 2
        samples.put(i, samples[i] + left)
        samples.put(i + 1, samples[i + 1] + right)
    }

    internal data class FrameWindow(val start: Long, val length: Long) {
        init { require(start >= 0 && length > 0) }
    }

    /** Absolute source PTS, half-open trims. Retain just one sample across codec buffers. */
    inner class Track(
        private val rate: Int, private val channels: Int, private val sourceStartUs: Long,
        durationUs: Long, timelineStartUs: Long, volume: Float,
        private val fadeInUs: Long = 0, private val fadeOutUs: Long = 0,
        outputWindow: FrameWindow? = null
    ) {
        private val start = outputWindow?.start ?: Math.multiplyExact(timelineStartUs.coerceAtLeast(0), RATE.toLong()) / US
        private val length = outputWindow?.length ?: Math.multiplyExact(durationUs, RATE.toLong()) / US
        private val end = min(length, frames - start)
        private val gain = volume.coerceIn(0f, 2f)
        private var next = 0L
        private var previous = -1L
        private var left = 0f
        private var right = 0f

        init {
            require(rate in 8000..384000 && channels in 1..32 && durationUs > 0 && gain.isFinite())
        }

        fun accept(pcm: ByteBuffer, ptsUs: Long, floatPcm: Boolean) {
            val size = if (floatPcm) 4 else 2
            val stride = size * channels
            require(pcm.remaining() % stride == 0) { "Partial decoder PCM frame" }
            // Round buffer starts to the source sample grid. Do not accumulate buffer rounding.
            var index = Math.floorDiv(Math.multiplyExact(ptsUs - sourceStartUs, rate.toLong()) + US / 2, US)
            while (pcm.hasRemaining() && next < end) {
                val at = pcm.position()
                pcm.position(at + stride)
                if (index >= 0 && index > previous) {
                    val l = if (floatPcm) pcm.getFloat(at) else pcm.getShort(at) / 32768f
                    val r = if (channels == 1) l else if (floatPcm) pcm.getFloat(at + size)
                        else pcm.getShort(at + size) / 32768f
                    if (previous >= 0) {
                        // Never interpolate across a PTS hole. Leave the missing region silent.
                        if (index == previous + 1) emit(l, r) else emit(left, right)
                    }
                    if (index != previous + 1) next = (index * RATE + rate - 1) / rate
                    previous = index
                    left = l
                    right = r
                }
                index++
            }
        }

        fun finish() {
            check(previous >= 0) { "Audio trim returned no decoded samples" }
            emit(left, right)
        }

        private fun emit(l: Float, r: Float) {
            val until = (previous + 1) * RATE
            while (next < end && next * rate < until) {
                val fraction = (next * rate - previous * RATE).toFloat() / RATE
                val us = next * US / RATE
                val remaining = length * US / RATE - us
                val fadeIn = if (us < fadeInUs) us.toFloat() / fadeInUs else 1f
                val fadeOut = if (remaining < fadeOutUs) remaining.toFloat() / fadeOutUs else 1f
                val envelope = min(fadeIn, fadeOut)
                val scale = gain * if (equalPower && envelope < 1f)
                    kotlin.math.sin(envelope * Math.PI / 2).toFloat() else envelope
                add(start + next, (left + (l - left) * fraction) * scale, (right + (r - right) * fraction) * scale)
                next++
            }
        }
    }

    private fun writeWav(out: OutputStream) {
        val data = frames * 4
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + data).toInt())
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(RATE)
            putInt(RATE * 4)
            putShort(4)
            putShort(16)
            put("data".toByteArray())
            putInt(data.toInt())
        }
        out.write(header.array())
        val pcm = ByteBuffer.allocate(BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN)
        var frame = 0L
        while (frame < frames) {
            load(frame / BLOCK)
            val count = min(frames - frame, BLOCK.toLong()).toInt()
            pcm.clear()
            for (i in 0 until count * 2) {
                val v = samples[i]
                val limited = limit(v)
                pcm.putShort((limited * 32767f).toInt().toShort())
            }
            out.write(pcm.array(), 0, pcm.position())
            frame += count
        }
    }
}
