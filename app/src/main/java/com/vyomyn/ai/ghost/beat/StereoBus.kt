package com.vyomyn.ai.ghost.beat

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Two pages prevent a sliding window straddling a page boundary from thrashing. */
internal class StereoBus(file: File, val frames: Int) : AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    private val pages = Array(2) { ByteBuffer.allocate(8192*8).order(ByteOrder.LITTLE_ENDIAN) }
    private val ids = intArrayOf(-1,-1)
    fun at(i: Int, channel: Int): Double {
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

    fun write(input: StereoBus, out: File, frames: Int, warp: BeatSync.Warp?, check: () -> Unit) {
        val buf = ByteBuffer.allocate(h*8).order(ByteOrder.LITTLE_ENDIAN)
        val ramp = DoubleArray(h) { .5-.5*cos(PI*it/h) }
        var prev = -1
        val overlap = min(12000,input.frames/4)
        out.outputStream().buffered().use { stream ->
            for (start in 0 until frames step h) {
                check()
                buf.clear()
                val want = warp?.sourceFrame(start) ?: start
                val j = if (warp != null && prev >= 0) match(input,prev,want) else want
                for (i in 0 until min(h,frames-start)) for (ch in 0..1) {
                    val x = if (warp != null) {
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
                prev = j
            }
        }
    }
}
