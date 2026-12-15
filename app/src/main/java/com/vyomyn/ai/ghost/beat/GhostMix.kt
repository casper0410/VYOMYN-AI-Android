package com.vyomyn.ai.ghost.beat

import kotlin.math.*

/** Step 56 mix(). No sample arrays sized by media duration. */
internal object GhostMix {
    private const val RATE = 48000
    private const val HOP = 2400
    private class HighPass {
        private val k = tan(PI*85/RATE)
        private val norm = 1/(1+sqrt(2.0)*k+k*k)
        private val a1 = 2*(k*k-1)*norm
        private val a2 = (1-sqrt(2.0)*k+k*k)*norm
        private val z1 = DoubleArray(2)
        private val z2 = DoubleArray(2)
        fun filter(x: Double, ch: Int): Double {
            val y = norm*x+z1[ch]
            z1[ch] = -2*norm*x-a1*y+z2[ch]
            z2[ch] = norm*x-a2*y
            return y
        }
    }

    private fun power(bus: StereoBus, hop: Int, high: Boolean, check: () -> Unit): DoubleArray {
        val filter = HighPass()
        return DoubleArray((bus.frames+hop-1)/hop) { k ->
            check()
            val n = min(hop,bus.frames-k*hop)
            var sum = 0.0
            for (i in 0 until n) for (c in 0..1) {
                val v = bus.at(k*hop+i,c)
                val x = if (high) filter.filter(v,c) else v
                sum += x*x
            }
            sum/(2*n)
        }
    }

    fun arrange(song: StereoBus, frames: Int, targets: List<BeatSync.Target>, check: () -> Unit,
                peaks: List<Small0Peak>? = null, sourceRhythm: (List<BeatSync.Cue>) -> Unit = {},
                preciseOnsets: Boolean = false,
                rhythm: (List<BeatSync.Cue>) -> Unit = {}): BeatSync.Warp? {
        com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("BeatSync.arrange.started", if (peaks == null) "DSP" else "Small0 plus DSP")
        if (song.frames > BeatSync.MAX_SECONDS*RATE || frames > BeatSync.MAX_SECONDS*RATE) return null
        val p = power(song,RATE/4,false,check)
        val threshold = BeatSync.percentile(p,.70)*10.0.pow(-1.6)
        val end = p.indexOfLast { it > threshold }
        if (end < 0) return null
        val length = min(song.frames.toDouble()/RATE,(end+2)*.25)
        // Linear-phase FIR for the 48 -> 16 kHz analysis branch only.
        val fir = DoubleArray(49) {
            val t = it-24
            (if (t == 0) .31 else sin(.31*PI*t)/(PI*t))*(.5+.5*cos(PI*t/24))
        }
        val activePeaks = peaks?.filter { it.frame / 50.0 < length }
        val pulse = BeatSync.cuePulse(song.frames/3,check,activePeaks) { i ->
            var sum = 0.0
            for (j in fir.indices) sum += fir[j]*song.mono(i*3+j-24)
            sum
        } ?: return null
        com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("BeatSync.cues.generated", "cues=" + pulse.cues.size)
        val sourceCues = if (preciseOnsets) pulse.cues.map { cue ->
            check()
            if (cue.kind == "strong" || cue.kind == "drop") refineAttack(song, cue) else cue
        }.sortedBy { it.sec } else pulse.cues
        sourceRhythm(sourceCues)
        val warp = BeatSync.plan(sourceCues,targets,frames.toDouble()/RATE,length,check)
        com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit(if (warp != null) "BeatSync.warp" else "BeatSync.nativeTempo")
        if (warp != null) rhythm(warp.mapped) else {
            val stride = (song.frames-min(12000,song.frames/4)).toDouble()/RATE
            val cues = mutableListOf<BeatSync.Cue>()
            var base = 0.0
            while (base < frames.toDouble()/RATE) {
                for (cue in sourceCues) {
                    val t = cue.sec+base
                    if (t*RATE < frames && (base == 0.0 || cue.sec >= .25) &&
                        (t*RATE >= frames-12000 || cue.sec < stride)) cues += cue.copy(sec=t)
                }
                base += stride
            }
            rhythm(cues)
        }
        return warp
    }

    /** The centred novelty window can place a cue ahead of an audible attack.
     * Only move a strong cue when the local decoded waveform supports a fresh onset. */
    private fun refineAttack(song: StereoBus, cue: BeatSync.Cue): BeatSync.Cue {
        val center = (cue.sec * RATE).roundToInt()
        val bins = DoubleArray(54)
        val start = center - 1_296
        var lastL = song.at(start - 1, 0)
        var lastR = song.at(start - 1, 1)
        for (bin in bins.indices) {
            var sum = 0.0
            for (sample in 0 until 48) {
                val p = start + bin * 48 + sample
                val l = song.at(p, 0)
                val r = song.at(p, 1)
                sum += abs(l - lastL) + abs(r - lastR)
                lastL = l
                lastR = r
            }
            bins[bin] = sum / 96
        }
        val candidates = 6..bins.lastIndex - 3
        fun bed(i: Int) = (i - 6 until i).sumOf { bins[it] } / 6
        fun edge(i: Int) = (bins[i] + bins[i + 1] + bins[i + 2]) / 3
        val best = candidates.maxBy { edge(it) - bed(it) }
        val floor = bed(best)
        val high = edge(best)
        if (high < .0008 || high < floor * 3) return cue
        val onset = (maxOf(6, best - 4)..minOf(best + 2, bins.lastIndex)).firstOrNull {
            bins[it] >= floor + (high - floor) * .27
        } ?: return cue
        return cue.copy(sec = ((start + onset * 48).toDouble() / RATE).coerceAtLeast(0.0))
    }

    private fun ride(bus: StereoBus?, game: Boolean, check: () -> Unit): DoubleArray {
        if (bus == null) return doubleArrayOf(0.0)
        val db = BeatSync.smooth(power(bus,HOP,game,check),9.0)
        for (i in db.indices) db[i] = 10*log10(max(1e-10,db[i]))
        val ref = BeatSync.percentile(db,.65)
        val goal = if (game) -23.5 else -15.8
        val cap = if (game) 3.5 else 5.0
        for (i in db.indices) db[i] = min(18.0,goal-ref+((ref-db[i])*.47).coerceIn(-3.0,cap))
        return db
    }

    private fun gain(curve: DoubleArray, i: Int, boost: Double): Double {
        val k = (i.toDouble()/HOP-.5).coerceIn(0.0,curve.lastIndex.toDouble())
        val j = k.toInt()
        val db = curve[j]+(curve[min(j+1,curve.lastIndex)]-curve[j])*(k-j)
        return 10.0.pow((db+boost)/20)
    }
    private fun fade(t: Double): Double = if (t >= 1) 1.0 else .5-.5*cos(PI*t)

    /** Events use a maximum, never a sum. Cuts are prefiltered against protection hulls. */
    fun render(game: StereoBus?, music: StereoBus?, frames: Int, targets: List<BeatSync.Target>,
               check: () -> Unit, emit: (Float,Float) -> Unit) =
        render(game,music,frames,targets,check,emit,emptySet())

    fun render(game: StereoBus?, music: StereoBus?, frames: Int, targets: List<BeatSync.Target>,
               check: () -> Unit, emit: (Float,Float) -> Unit, crossfades: Set<Long>) {
        val gm = ride(game,true,check)
        val mm = ride(music,false,check)
        val events = targets.filter { it.candidate }.map { (it.tick/125).toInt() }.sorted()
        val cuts = targets.filterNot { it.candidate }.map { (it.tick/125).toInt() }.sorted()
        val blended = crossfades.map { (it*6/125).toInt() }.toHashSet()
        val hp = HighPass()
        val limiter = Limiter(emit)
        var e = 0; var c = 0
        for (i in 0 until frames) {
            if (i % 4096 == 0) check()
            while (e < events.size && events[e] < i-24000) e++
            while (c < cuts.size && cuts[c] < i-2399) c++
            var emphasis = 0.0
            var k = e
            while (k < events.size && events[k] <= i+28800) {
                val z = ((i-events[k++])/48000.0+.065)/.17
                emphasis = max(emphasis,exp(-.5*z*z))
            }
            var g = gain(gm,i,2*emphasis)*fade(i/2640.0)*fade((frames-i)/37440.0)
            if (c < cuts.size && cuts[c] <= i+2400) {
                val distance = abs(i-cuts[c]+.5)
                // Reference Hann dip plus a 3 ms zero-crossing ramp at a raw
                // Android join. The input has no pre-rendered seam envelope.
                g *= 1-.34*fade((2400-distance)/2399.5)
                if (cuts[c] !in blended) g *= fade(distance/144)
            }
            val m = gain(mm,i,-1.15*emphasis)*fade(i/24480.0)*fade((frames-i)/88800.0)
            val left = g*hp.filter(game?.at(i,0) ?: 0.0,0)+m*(music?.at(i,0) ?: 0.0)
            val right = g*hp.filter(game?.at(i,1) ?: 0.0,1)+m*(music?.at(i,1) ?: 0.0)
            limiter.push(left,right)
        }
        repeat(1440) { limiter.push(0.0,0.0) }
    }

    /** Centered 1921-frame maximum then 961-frame mean. A single gain for both channels. */
    internal class Limiter(private val emit: (Float,Float) -> Unit) {
        private val l = DoubleArray(2048)
        private val r = DoubleArray(2048)
        private val deque = IntArray(2048)
        private val gains = DoubleArray(961) { 1.0 }
        private var sum = 961.0
        private var head = 0
        private var tail = 0
        private var i = 0
        private fun peak(k: Int) = max(abs(l[k and 2047]),abs(r[k and 2047]))
        fun push(left: Double, right: Double) {
            l[i and 2047] = left; r[i and 2047] = right
            while (tail > head && deque[head and 2047] < i-1920) head++
            while (tail > head && peak(deque[(tail-1) and 2047]) <= peak(i)) tail--
            deque[tail++ and 2047] = i
            val g = min(1.0,.80/max(1e-7,peak(deque[head and 2047])))
            sum += g-gains[i%961]
            gains[i%961] = g
            if (i >= 1440) {
                val j = (i-1440) and 2047
                emit((l[j]*sum/961).toFloat(),(r[j]*sum/961).toFloat())
            }
            i++
        }
    }
}
