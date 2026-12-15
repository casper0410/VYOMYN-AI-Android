package com.vyomyn.ai.ghost.beat

import kotlin.math.*

/** Step 56 beatsync v1. Source bindings are replaced by EditNet ticks.
 * Input callback supplies mono 16 kHz samples with zero padding outside the file.
 * No method here can change a video clip or an event. */
internal object BeatSync {
    const val CLOCK = 6_000_000L
    const val MAX_SECONDS = 720
    data class Cue(val sec: Double, val kind: String, val weight: Double, val bar: Int,
                   val beatConfidence: Float? = null, val downbeatConfidence: Float? = null)
    data class Pulse(val bpm: Double, val score: Double, val cues: List<Cue>)
    data class Target(val tick: Long, val candidate: Boolean)
    data class Warp(val ticks: LongArray, val mapped: List<Cue> = emptyList()) {
        fun sourceFrame(frame: Int): Int {
            val k = frame / 24000
            val delta = ticks[k + 1] - ticks[k]
            return ((ticks[k] + delta * (frame % 24000) / 24000.0) / 125).roundToInt()
        }
    }

    // In-place radix two. No per-hop allocations.
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val a = re[i]; re[i] = re[j]; re[j] = a
                val b = im[i]; im[i] = im[j]; im[j] = b
            }
        }
        var size = 2
        while (size <= n) {
            val angle = (if (inverse) 2 else -2) * PI / size
            val c = cos(angle)
            val s = sin(angle)
            var start = 0
            while (start < n) {
                var x = 1.0
                var y = 0.0
                for (i in start until start + size / 2) {
                    val k = i + size / 2
                    val a = re[k] * x - im[k] * y
                    val b = re[k] * y + im[k] * x
                    re[k] = re[i] - a; im[k] = im[i] - b
                    re[i] += a; im[i] += b
                    val tmp = x * c - y * s
                    y = x * s + y * c; x = tmp
                }
                start += size
            }
            size *= 2
        }
        if (inverse) for (i in re.indices) { re[i] /= n.toDouble(); im[i] /= n.toDouble() }
    }

    private fun DoubleArray.at(x: Double): Double {
        val i = x.toInt().coerceIn(indices)
        return this[i] + (this[min(i + 1, lastIndex)] - this[i]) * (x - i).coerceIn(0.0, 1.0)
    }
    fun percentile(a: DoubleArray, q: Double) = a.sortedArray().at(a.lastIndex * q)
    fun smooth(a: DoubleArray, sigma: Double, nearest: Boolean = false): DoubleArray {
        val r = (4 * sigma).roundToInt()
        val w = DoubleArray(2*r+1) { exp(-.5 * ((it-r)/sigma).pow(2)) }
        val sum = w.sum()
        return DoubleArray(a.size) { i ->
            var v = 0.0
            for (j in w.indices) {
                var p = i + j - r
                if (!nearest) {
                    p = Math.floorMod(p, 2*a.size)
                    if (p >= a.size) p = 2*a.size - p - 1
                }
                v += a[p.coerceIn(a.indices)] * w[j]
            }
            v / sum
        }
    }

    private data class Novelty(val on: DoubleArray, val bass: DoubleArray)

    private fun novelty(count: Int, checkpoint: () -> Unit, sample: (Int) -> Double): Novelty {
        val n = count / 80 + 1
        val bands = Array(3) { DoubleArray(n) }
        val bass = DoubleArray(n)
        val window = DoubleArray(1024) { .5 - .5*cos(2*PI*it/1023) }
        val re = DoubleArray(1024)
        val im = DoubleArray(1024)
        val prev = DoubleArray(513)
        val ring = DoubleArray(1024)
        for (i in 0 until n) {
            if (i % 64 == 0) checkpoint()
            for (j in (if (i == 0) 0 else 944)..1023) {
                val t = i*80 + j - 512
                ring[t and 1023] = if (t in 0 until count) sample(t) else 0.0
            }
            for (j in re.indices) re[j] = ring[(i*80+j-512) and 1023] * window[j]
            im.fill(0.0)
            fft(re, im)
            for (j in 1..512) {
                val power = re[j]*re[j] + im[j]*im[j]
                if (j in 2..9) bass[i] += power
                val log = ln1p(3*sqrt(power))
                bands[if (j < 11) 0 else if (j < 150) 1 else 2][i] += max(0.0, log-prev[j])
                prev[j] = log
            }
            bass[i] = sqrt(bass[i])
        }
        val scale = doubleArrayOf(1.0, .85, .8)
        for (i in bands.indices) scale[i] /= max(1e-6, percentile(bands[i], .95))
        val on = DoubleArray(n) { bands[0][it]*scale[0]+bands[1][it]*scale[1]+bands[2][it]*scale[2] }
        return Novelty(on, bass)
    }

    fun pulse(count: Int, checkpoint: () -> Unit, sample: (Int) -> Double): Pulse? =
        cuePulse(count, checkpoint, null, sample)

    /** Prefer a credible model grid. Reuse the existing onset and bass analysis to refine
     * exact cue timing. An empty, invalid or unsupported grid uses the original DSP path. */
    fun cuePulse(count: Int, checkpoint: () -> Unit, peaks: List<Small0Peak>?,
                 sample: (Int) -> Double): Pulse? {
        if (count < 4 * 16000) return null
        require(count <= MAX_SECONDS * 16000)
        val envelope = novelty(count, checkpoint, sample)
        return peaks?.let { refineSmall0(it, envelope.on, envelope.bass) } ?: dsp(envelope, checkpoint)
    }

    internal fun refineSmall0(peaks: List<Small0Peak>, on: DoubleArray, bass: DoubleArray): Pulse? {
        if (peaks.size < 4 || peaks.size > on.size / 10 || bass.size != on.size ||
            peaks.any { it.frame !in 0..on.lastIndex / 4 || it.beat !in .5f..1f || it.downbeat !in 0f..1f }) return null
        val intervals = peaks.zipWithNext { a, b -> (b.frame - a.frame) / 50.0 }.toDoubleArray()
        if (intervals.any { it !in .12..2.0 }) return null
        val period = percentile(intervals, .5)
        val hitFloor = percentile(on, .75)
        val ref = maxOf(percentile(on, .95), (on.maxOrNull() ?: 0.0) * .05)
        if (ref <= 1e-9) return null
        val bassRef = maxOf(1e-9, percentile(bass, .85))
        fun snap(center: Int): Int {
            val k = center.coerceIn(on.indices)
            val range = maxOf(0, k-6)..minOf(on.lastIndex, k+6)
            val peak = range.maxBy { on[it] }
            // With no clear local evidence keep the model position.
            return if (on[peak] >= maxOf(1e-9, hitFloor) && on[peak] > on[k]*1.08) peak else k
        }
        fun low(a: Double, b: Double): Double {
            val start = (a * 200).roundToInt().coerceIn(0, bass.size)
            val end = (b * 200).roundToInt().coerceIn(start, bass.size)
            var sum = 0.0
            for (i in start until end) sum += bass[i]
            return sum / maxOf(1, end-start) / bassRef
        }
        val cues = mutableListOf<Cue>()
        for ((index, peak) in peaks.withIndex()) {
            val k = snap(peak.frame * 4)
            val sec = k / 200.0
            val downbeat = peak.downbeat > .5f
            val pre = if (downbeat) low(sec-4*period, sec) else 0.0
            val post = if (downbeat) low(sec, sec+3*period) else 0.0
            val kind = when {
                downbeat && sec >= 2 * period && post > .68 && pre < .55 && post-pre > .4 -> "drop"
                downbeat || on[k] >= ref -> "strong"
                else -> "beat"
            }
            val weight = (.6 * peak.beat + .4 * on[k] / ref).coerceIn(.2, 1.6)
            cues += Cue(sec, kind, weight, if (downbeat) 1 else 0, peak.beat, peak.downbeat)
            val next = peaks.getOrNull(index+1) ?: continue
            val half = snap((peak.frame + next.frame) * 2)
            if (abs(half-k) >= 12 && abs(half-next.frame*4) >= 12 && on[half] >= maxOf(1e-9, ref*.5)) {
                cues += Cue(half / 200.0, "accent", (on[half] / ref).coerceAtMost(1.6), 0)
            }
        }
        return Pulse(60 / period, peaks.map { it.beat }.average(), cues.sortedBy { it.sec })
    }

    private fun dsp(envelope: Novelty, checkpoint: () -> Unit): Pulse? {
        val (on, bass) = envelope
        val n = on.size
        val mean = on.average()
        val z = DoubleArray(n) { on[it]-mean }
        val ac = DoubleArray(2262) { lag ->
            if (lag % 32 == 0) checkpoint()
            var v = 0.0
            for (i in lag until n) v += z[i]*z[i-lag]
            v
        }
        if (ac[0] <= 1e-12) return null
        val strength = DoubleArray(18200) { i ->
            val p = 12000 / (85 + i*.005)
            (ac.at(p)+ac.at(2*p)+ac.at(4*p)+ac.at(8*p)+ac.at(16*p))/(5*ac[0])
        }
        val base = strength.indices.maxBy { strength[it] }
        // Evaluate only the needed bins of the 2^20 spectrum by Goertzel recurrence.
        val cache = mutableMapOf<Int, Double>()
        fun bin(k: Int) = cache.getOrPut(k) {
            checkpoint()
            val c = 2*cos(2*PI*k/1048576)
            var a = 0.0; var b = 0.0
            for (v in z) { val next = v + c*a - b; b = a; a = next }
            sqrt(max(0.0, a*a+b*b-c*a*b))
        }
        fun mag(x: Double): Double {
            val i = x.toInt()
            return bin(i)+(bin(i+1)-bin(i))*(x-i)
        }
        val best = (max(0,base-259)..min(base+259,strength.lastIndex)).maxBy {
            val x = (85+it*.005)*1048576/12000
            mag(x)+mag(2*x)/sqrt(2.0)+mag(4*x)/2
        }
        if (strength[best] <= .10) return null
        val bpm = 85+best*.005
        val p = 60/bpm
        val end = (n-1)/200.0
        val env = smooth(on,2.5)
        val phase = (0 until ceil(p*1000).toInt()).maxBy {
            var t = it*.001; var total = 0.0; var num = 0
            while (t < end) { total += env.at(t*200); num++; t += p }
            total/num
        }*.001
        val grid = DoubleArray(ceil((end-.05-phase)/p).toInt()) { phase+it*p }
        fun snap(t: Double): Int {
            val k = (t*200).roundToInt()
            return (max(0,k-6)..min(n-1,k+6)).maxBy { on[it] }
        }
        fun low(l: Double, r: Double): Double {
            val a = (l*200).roundToInt().coerceIn(0,n)
            val b = (r*200).roundToInt().coerceIn(0,n)
            var v = 0.0
            for (i in a until b) v += bass[i]
            return v/max(1,b-a)
        }
        val kick = DoubleArray(grid.size) { val t = grid[it]; max(0.0,low(t,t+.12)-low(t-.12,t)) }
        val down = (0..3).maxBy { d -> (d until grid.size step 4).map { kick[it] }.average() }
        val hits = DoubleArray(grid.size) { on[snap(grid[it])] }
        val q25 = percentile(hits,.25)
        val q85 = percentile(hits,.85)
        if (q85 <= 1e-9) return null
        val k95 = max(1.0,percentile(kick,.95))
        val ref = max(1e-9,percentile(bass,.85))
        val cues = mutableListOf<Cue>()
        for ((i,t) in grid.withIndex()) {
            val bar = Math.floorMod(i-down,4)
            val post = low(t,t+3*p)/ref
            val pre = low(t-4*p,t)/ref
            val w = .7*hits[i]/q85 + .3*kick[i]/k95
            val kind = when {
                bar == 0 && post > .68 && pre < .55 && post-pre > .4 -> "drop"
                w >= .91 || (bar == 0 && w > .53) -> "strong"
                else -> "beat"
            }
            cues += Cue(snap(t)/200.0,kind,w,bar+1)
            if (t+p/2 < end-.05) {
                val j = snap(t+p/2)
                if (on[j] >= q25) cues += Cue(j/200.0,"accent",on[j]/q85,0)
            }
        }
        return Pulse(bpm,strength[best],cues)
    }

    /** 2 ms offset lattice, 500 ms knots. Cap backpointers and work on mobile.
     * An unsupported window keeps native song timing and never shortens gameplay. */
    fun plan(cues: List<Cue>, targets: List<Target>, duration: Double, usable: Double,
             checkpoint: () -> Unit): Warp? {
        if (duration > MAX_SECONDS || cues.isEmpty()) return null
        val rows = ceil(duration*2).toInt()+1
        val cols = min(4_000_000/rows, ceil((usable-duration-.09)*500).toInt())
        if (cols <= 20) return null
        val rewards = Array(2) { event ->
            val r = DoubleArray(ceil(duration*500).toInt()+cols+200)
            for (cue in cues) {
                val v = when (cue.kind) {
                    "drop" -> if (event == 1) 4.0 else 2.8
                    "strong" -> 1.32
                    "accent" -> .80
                    else -> 1.0
                } * (.8+.23*cue.weight).coerceIn(.76,1.18)
                for (i in max(0,((cue.sec-.35)*500).toInt()) until min(r.size,((cue.sec+.35)*500).toInt())) {
                    val dx = i*.002-cue.sec
                    r[i] = max(r[i],v*(.74*exp(-.5*(dx/.044).pow(2))+.26*exp(-.5*(dx/.092).pow(2))))
                }
            }
            r
        }
        val trace = Array(rows) { ByteArray(cols) }
        var prev = DoubleArray(cols)
        var next = DoubleArray(cols)
        for (row in 0 until rows) {
            checkpoint()
            next.fill(0.0)
            fun add(t: Double, weight: Double, event: Boolean = false) {
                val r = rewards[if (event) 1 else 0]
                for (i in next.indices) next[i] += weight*r.at(i+t*500)
            }
            if (row == 0) add(.22,.4)
            if (row == rows-1) add(duration-1.85,.45)
            for (target in targets) {
                val t = target.tick.toDouble()/CLOCK
                val fraction = 1-abs(t*2-row)
                if (fraction > 0) add(t,fraction*(if (target.candidate) 1.28 else 1.0),target.candidate)
            }
            if (row > 0) for (i in next.indices) {
                var best = Double.NEGATIVE_INFINITY
                for (d in max(-7,-i)..min(7,cols-1-i)) {
                    val v = prev[i+d]-.013*d*d/49
                    if (v > best) { best = v; trace[row][i] = d.toByte() }
                }
                next[i] += best
            }
            val swap = prev; prev = next; next = swap
        }
        var index = prev.indices.maxBy { prev[it] }
        val path = DoubleArray(rows)
        for (row in rows-1 downTo 0) {
            path[row] = index*.002
            index += trace[row][index].toInt()
        }
        val offsets = smooth(path,1.05,true)
        val ticks = LongArray(rows) { ((it*.5+offsets[it])*CLOCK).roundToLong() }
        for (i in 1 until rows) require(abs(ticks[i]-ticks[i-1]-CLOCK/2) <= 84001)
        val mapped = cues.mapNotNull { cue ->
            val t = (cue.sec*CLOCK).roundToLong()
            if (t < ticks.first() || t >= ticks.last()) return@mapNotNull null
            val i = ticks.binarySearch(t).let { if (it < 0) -it-2 else it }
            val output = .5*(i+(t-ticks[i]).toDouble()/(ticks[i+1]-ticks[i]))
            if (output >= duration) null else cue.copy(sec = output)
        }
        return Warp(ticks,mapped)
    }
}
