package com.vyomyn.ai.ghost.beat

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Two pages prevent a sliding window straddling a page boundary from thrashing. */
internal class StereoBus(file: File, val frames: Int,
                         private val sourceFrame: ((Int) -> Double)? = null) : AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    private val pages = Array(2) { ByteBuffer.allocate(8192*8).order(ByteOrder.LITTLE_ENDIAN) }
    private val ids = intArrayOf(-1,-1)
    fun at(i: Int, channel: Int): Double {
        if (i !in 0 until frames) return 0.0
        val source = sourceFrame?.invoke(i) ?: return sample(i, channel)
        val lo = source.toInt()
        val fraction = source - lo
        val left = sample(lo, channel)
        return if (fraction == 0.0) left else left + (sample(lo + 1, channel) - left) * fraction
    }

    private fun sample(i: Int, channel: Int): Double {
        if (i !in 0 until frames) return 0.0
        val page = i ushr 13
        val k = page and 1
        val buf = pages[k]
        if (ids[k] != page) {
            input.seek(page*65536L)
            input.readFully(buf.array(),0,min(8192,frames-page*8192)*8)
            ids[k] = page
        }
        return buf.getFloat((i and 8191)*8+channel*4).toDouble()
    }
    fun mono(i: Int) = .5*(at(i,0)+at(i,1))
    override fun close() = input.close()
}

/** Common stereo lag, 40 ms half-cosine overlap, +/-10 ms search.
 * Writes one hop at a time, retaining only the preceding overlap. */
internal class Wsola {
    private val h = 1920
    private val r = 480
    private val a = DoubleArray(4096)
    private val b = DoubleArray(4096)
    private val c = DoubleArray(4096)
    private val d = DoubleArray(4096)
    private val power = DoubleArray(h+2*r+1)

    private fun match(input: StereoBus, prior: Int, desired: Int): Int {
        val lo = max(0,desired-r)
        val hi = min(input.frames-2*h,desired+r)
        require(lo <= hi)
        a.fill(0.0); b.fill(0.0); c.fill(0.0); d.fill(0.0)
        var ref = 0.0
        for (i in 0 until h) {
            val x = input.mono(prior+h+i)
            a[h-i-1] = x
            ref += x*x
        }
        for (i in 0 until hi-lo+h) {
            val x = input.mono(lo+i)
            c[i] = x
            power[i+1] = power[i]+x*x
        }
        BeatSync.fft(a,b)
        BeatSync.fft(c,d)
        for (i in a.indices) {
            val tmp = a[i]*c[i]-b[i]*d[i]
            b[i] = a[i]*d[i]+b[i]*c[i]
            a[i] = tmp
        }
        BeatSync.fft(a,b,true)
        return (lo..hi).maxBy {
            val i = it-lo
            a[i+h-1]/sqrt(1e-12+max(0.0,power[i+h]-power[i])*ref)-.12*((it-desired).toDouble()/r).pow(2)
        }
    }

    private val ramp = DoubleArray(h) { .5-.5*cos(PI*it/h) }

    /** One source frame per hop. Render and timing verification share these offsets. */
    fun offsets(input: StereoBus, frames: Int, warp: BeatSync.Warp?, check: () -> Unit): IntArray? {
        if (warp == null) return null
        var previous = -1
        return IntArray((frames + h - 1) / h) { i ->
            check()
            val want = warp.sourceFrame(i * h)
            val current = if (previous >= 0) match(input, previous, want) else want
            previous = current
            current
        }
    }

    /** Map source cues through the same sample placement as the PCM writer. Withhold
     * cues whose source samples are skipped, faint, or audibly repeated by an overlap. */
    fun mapCues(input: StereoBus, frames: Int, offsets: IntArray?, cues: List<BeatSync.Cue>,
                check: () -> Unit): List<BeatSync.Cue> {
        val ordered = cues.sortedBy { it.sec }
        if (ordered.isEmpty()) return emptyList()
        val positions = IntArray(ordered.size) { (ordered[it].sec * 48000).roundToInt() }
        if (offsets == null) {
            val overlap = min(12000, input.frames / 4)
            val stride = input.frames - overlap
            if (stride <= 0) return emptyList()
            return buildList {
                for (base in 0 until frames step stride) {
                    check()
                    for ((i, cue) in ordered.withIndex()) {
                        val source = positions[i]
                        if (base + source >= frames || source !in 0 until input.frames) continue
                        if (frames > input.frames &&
                            ((base > 0 && source < overlap) || (source >= stride && base + stride < frames))) continue
                        add(cue.copy(sec = (base + source) / 48000.0))
                    }
                    if (frames <= input.frames) break
                }
            }
        }
        val strongest = DoubleArray(ordered.size)
        val first = IntArray(ordered.size) { Int.MAX_VALUE }
        val last = IntArray(ordered.size) { -1 }
        val output = IntArray(ordered.size)
        for ((hop, current) in offsets.withIndex()) {
            check()
            val start = hop * h
            val size = min(h, frames - start)
            val previous = offsets.getOrElse(hop - 1) { -1 }
            fun trace(source: Int, gain: (Int) -> Double) {
                var i = positions.binarySearch(source).let { if (it < 0) -it - 1 else it }
                while (i > 0 && positions[i - 1] >= source) i--
                while (i < positions.size && positions[i] < source + size) {
                    val offset = positions[i] - source
                    if (offset >= 0) {
                        val weight = gain(offset)
                        val at = start + offset
                        if (weight >= .25) {
                            first[i] = min(first[i], at)
                            last[i] = max(last[i], at)
                        }
                        if (weight > strongest[i]) {
                            strongest[i] = weight
                            output[i] = at
                        }
                    }
                    i++
                }
            }
            trace(current) { if (previous < 0) 1.0 else ramp[it] }
            if (previous >= 0) trace(previous + h) { 1 - ramp[it] }
        }
        return ordered.mapIndexedNotNull { i, cue ->
            if (strongest[i] < .5 || last[i] - first[i] > 240) null
            else cue.copy(sec = output[i] / 48000.0)
        }.sortedBy { it.sec }
    }

    fun write(input: StereoBus, out: File, frames: Int, warp: BeatSync.Warp?, check: () -> Unit) =
        writeScheduled(input, out, frames, offsets(input, frames, warp, check), check)

    fun writeScheduled(input: StereoBus, out: File, frames: Int, offsets: IntArray?, check: () -> Unit) {
        val buf = ByteBuffer.allocate(h*8).order(ByteOrder.LITTLE_ENDIAN)
        val overlap = min(12000,input.frames/4)
        out.outputStream().buffered().use { stream ->
            for (start in 0 until frames step h) {
                check()
                val hop = start / h
                val j = offsets?.get(hop) ?: start
                val prev = offsets?.getOrElse(hop - 1) { -1 } ?: -1
                buf.clear()
                for (i in 0 until min(h, frames - start)) for (ch in 0..1) {
                    val x = if (offsets != null) {
                        if (prev < 0) input.at(j+i,ch)
                        else input.at(j+i,ch)*ramp[i] + input.at(prev+h+i,ch)*(1-ramp[i])
                    } else {
                        // No time warping without a reliable grid. Join short tracks
                        // with a raised cosine, leaving a single long track untouched.
                        val pos = j+i
                        val stride = input.frames-overlap
                        val k = if (pos < input.frames) pos else overlap+(pos-input.frames)%stride
                        if (frames > input.frames && k >= stride) {
                            val t = .5-.5*cos(PI*(k-stride)/overlap)
                            input.at(k,ch)*(1-t)+input.at(k-stride,ch)*t
                        } else input.at(k,ch)
                    }
                    buf.putFloat(x.toFloat())
                }
                stream.write(buf.array(),0,buf.position())
            }
        }
    }
}
