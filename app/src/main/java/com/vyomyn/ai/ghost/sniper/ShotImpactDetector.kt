package com.vyomyn.ai.ghost.sniper

import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.ownedAt
import com.vyomyn.ai.ghost.edit.MontagePlan
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val TICKS_PER_MS = 6_000L

internal data class ShotTransient(val tick: Long, val strength: Double, val soft: Boolean = false)

/** Streaming five-millisecond energy and high-frequency rise, with a rolling background.
 * Detects acoustic impulses. Weapon identity and ownership require separate evidence. */
internal class ShotAudio(private val trace: ((String, String) -> Unit)? = null) {
    private val energyHistory = DoubleArray(30)
    private val edgeHistory = DoubleArray(30)
    private val previous = DoubleArray(2)
    private val medianScratch = DoubleArray(30)
    private var historyCount = 0
    private var position = 0
    private var samples = 0
    private var energy = 0.0
    private var edges = 0.0
    private var blockTick = 0L
    private var peakTick = 0L
    private var peakEdge = 0.0
    private var nextTick = 0.0
    private var previousEdge = 0.0
    private var lastPeak = Long.MIN_VALUE / 2
    private var burstEdge = 0.0
    private var rearmed = false
    private var shortEdge = 0.0
    private var shortSamples = 0
    private var minimumSinceBurst = Double.POSITIVE_INFINITY
    private val peaks = mutableListOf<ShotTransient>()

    fun transients(): List<ShotTransient> = peaks.toList()

    fun accept(pcm: ByteBuffer, ptsUs: Long, rate: Int, channels: Int, floating: Boolean) {
        require(rate in 8_000..192_000 && channels in 1..2)
        val bytes = if (floating) 4 else 2
        require(pcm.remaining() % (bytes * channels) == 0)
        val step = 6_000_000.0 / rate
        val first = ptsUs * 6L
        val discontinuity = abs(first - nextTick) > 2 * step
        val anchor = if (discontinuity) first.toDouble() else nextTick
        if (discontinuity) {
            trace?.invoke("pcmClock", "ptsUs=$ptsUs deltaTicks=${first - nextTick} rate=$rate channels=$channels float=$floating")
            // Re-prime after a gap. The discontinuity itself is not a gunshot.
            samples = 0
            energy = 0.0
            edges = 0.0
            historyCount = 0
            position = 0
            previousEdge = 0.0
            burstEdge = 0.0
            rearmed = false
            shortEdge = 0.0
            shortSamples = 0
            minimumSinceBurst = Double.POSITIVE_INFINITY
            previous.fill(0.0)
        }
        var frame = 0L
        val blockSize = rate / 200
        while (pcm.hasRemaining()) {
            val sampleTick = (anchor + frame * step).toLong()
            if (samples == 0) {
                blockTick = sampleTick
                peakTick = sampleTick
                peakEdge = 0.0
            }
            var sampleEdge = 0.0
            for (channel in 0 until channels) {
                val x = if (floating) pcm.getFloat().toDouble() else pcm.getShort() / 32768.0
                require(x.isFinite())
                val difference = x - previous[channel]
                previous[channel] = x
                energy += x * x
                sampleEdge += difference * difference
            }
            edges += sampleEdge
            shortEdge += sampleEdge
            shortSamples++
            if (shortSamples == rate / 1000) {
                if (burstEdge > 0 && sampleTick - lastPeak >= 12 * TICKS_PER_MS)
                    minimumSinceBurst = minOf(minimumSinceBurst, shortEdge / (shortSamples * channels))
                shortEdge = 0.0
                shortSamples = 0
            }
            if (sampleEdge > peakEdge) {
                peakEdge = sampleEdge
                peakTick = sampleTick
            }
            samples++
            frame++
            if (samples == blockSize) finishBlock(channels)
        }
        nextTick = anchor + frame * step
    }

    private fun median(history: DoubleArray): Double {
        history.copyInto(medianScratch, endIndex = historyCount)
        medianScratch.sort(0, historyCount)
        return medianScratch[historyCount / 2]
    }

    private fun finishBlock(channels: Int) {
        val total = energy / (samples * channels)
        val high = edges / (samples * channels)
        if (historyCount >= 12) {
            val baseline = median(energyHistory)
            val noise = median(edgeHistory)
            val rise = total / maxOf(baseline, .00004)
            val attack = high / maxOf(noise, .00003)
            val legacy = total >= .0006 && high >= total * .09 && rise >= 5 && attack >= 5
            // A short attack can be masked by a loud bed or rounded by capture compression.
            // Require a new edge burst as well as the median-relative energy rise.
            val soft = total >= .00024 && high >= total * .025 && rise >= 3.5 && attack >= 3 &&
                high >= maxOf(previousEdge * 2.5, .00008)
            // A fresh rise after the signal returned towards the bed is a separate
            // candidate, even inside the ringing interval. Visual attribution still
            // has to disambiguate every compatible attack.
            if (!legacy && !soft && burstEdge > 0 && high <= burstEdge / 4 && total <= maxOf(baseline, .0006)) {
                rearmed = true
            }
            val previousPeak = peaks.lastOrNull()
            // A fixed 5 ms grid can split the valley across two blocks. Require a
            // substantially stronger new attack and a dip relative to the prior burst.
            val renewedAttack = legacy && peakTick - lastPeak >= 15 * TICKS_PER_MS &&
                minimumSinceBurst <= burstEdge / 4 && high >= burstEdge * 3
            val separated = rearmed || renewedAttack || peakTick - lastPeak >= 45 * TICKS_PER_MS
            if ((legacy || soft) && (separated || (legacy && previousPeak?.soft == true))) {
                val strength = minOf(rise, attack, 20.0)
                val onset = if (!separated && peakTick - lastPeak <= 10 * TICKS_PER_MS) lastPeak else peakTick
                if (!separated) peaks.removeAt(peaks.lastIndex)
                peaks += ShotTransient(onset, strength, soft = !legacy)
                lastPeak = onset
                burstEdge = high
                rearmed = false
                minimumSinceBurst = Double.POSITIVE_INFINITY
                trace?.invoke("attack", "tick=$onset block=$blockTick energy=$total edge=$high rise=$rise attack=$attack strength=$strength soft=${!legacy}")
            } else if (legacy || soft) {
                trace?.invoke("ringing", "tick=$peakTick rise=$rise attack=$attack prior=$lastPeak")
            }
        }
        previousEdge = high
        energyHistory[position] = total
        edgeHistory[position] = high
        position = (position + 1) % energyHistory.size
        historyCount = minOf(historyCount + 1, energyHistory.size)
        samples = 0
        energy = 0.0
        edges = 0.0
    }
}

internal data class ShotVisualFrame(
    val tick: Long,
    val marker: Double,
    val flash: Boolean,
    val localMotion: Boolean,
    val cut: Boolean,
    val armCount: Int = 0,
    val redMarker: Double = 0.0
)

/** Raw display-relative luma features. Marker geometry is independent of the counter HUD. */
internal class ShotVision(private val layout: Layout = Layout()) {
    internal data class Layout(val reticleX: Double = .5, val reticleY: Double = .5,
                               val patchRadius: Double = .025, val weaponTop: Double = .55) {
        init {
            require(reticleX in .2..0.8 && reticleY in .2..0.8 &&
                patchRadius in .012..0.045 && weaponTop in .50..0.68)
        }
    }

    private val width = 32
    private val height = 24
    private var previous = IntArray(width * height)
    private var current = IntArray(width * height)
    private var priorTick: Long? = null

    /** Luma callback borrows a decoder frame. The caller supplies upright display dimensions. */
    fun observe(tick: Long, displayWidth: Int, displayHeight: Int, redChroma: ((Int, Int) -> Int)? = null,
                luma: (Int, Int) -> Int): ShotVisualFrame {
        fun sample(x: Double, y: Double) = luma(
            (x * (displayWidth - 1)).roundToInt().coerceIn(0, displayWidth - 1),
            (y * (displayHeight - 1)).roundToInt().coerceIn(0, displayHeight - 1))
        val step = minOf(displayWidth, displayHeight) * layout.patchRadius / 13.0
        fun markerSample(x: Int, y: Int) = sample(
            layout.reticleX + x * step / displayWidth, layout.reticleY + y * step / displayHeight)
        // A central diagonal hitmarker consists of symmetric bright ridges separated from
        // their adjacent pixels. Check several marker sizes and reject one-sided edges.
        var arms = 0
        var marker = 0.0
        for (start in intArrayOf(3, 5, 7, 9)) {
            val contrasts = DoubleArray(4) { arm ->
                val sx = if (arm and 1 == 0) -1 else 1
                val sy = if (arm and 2 == 0) -1 else 1
                (start until start + 4).sumOf { radius ->
                    val x = sx * radius
                    val y = sy * radius
                    val sideA = markerSample(x + 2, y - sx * sy * 2)
                    val sideB = markerSample(x - 2, y + sx * sy * 2)
                    markerSample(x, y) - maxOf(sideA, sideB)
                } / 4.0
            }.sortedArray()
            val count = contrasts.count { it >= 24 }
            if (count >= 3 && contrasts[1] > marker) {
                marker = contrasts[1]
                arms = count
            }
        }
        var localDelta = 0
        var localCount = 0
        var brightLocal = 0
        var sceneDelta = 0
        var sceneCount = 0
        var brightScene = 0
        for (row in 0 until height) for (col in 0 until width) {
            val x = .10 + .80 * (col + .5) / width
            val y = .15 + .73 * (row + .5) / height
            val i = row * width + col
            val value = sample(x, y)
            current[i] = value
            val delta = value - previous[i]
            if (x in .37..0.68 && y >= layout.weaponTop) {
                localDelta += abs(delta)
                if (delta >= 50) brightLocal++
                localCount++
            } else {
                sceneDelta += abs(delta)
                if (delta >= 50) brightScene++
                sceneCount++
            }
        }
        val local = localDelta.toDouble() / localCount
        val scene = sceneDelta.toDouble() / sceneCount
        val contiguous = priorTick?.let { tick - it in 1..(50 * TICKS_PER_MS) } ?: false
        val cut = !contiguous || scene >= 42 || brightScene > sceneCount / 4
        val flash = !cut && brightLocal * 10 >= localCount && brightScene * 20 < sceneCount
        val movement = !cut && local >= 14 && local >= scene * 1.7 + 5
        priorTick = tick
        val scratch = previous
        previous = current
        current = scratch
        val red = redChroma?.let { redHitMarker(displayWidth, displayHeight, it) } ?: 0.0
        return ShotVisualFrame(tick, marker, flash, movement, cut, arms, red)
    }
    /** Four symmetric chroma ridges. Wider than the legacy white hitmarker.
     * The 432-high coordinate system matches the review images, not a new HUD profile.
     * Absolute Cr and adjacent-side contrast both must support each of four arms. */
    private fun redHitMarker(w: Int, h: Int, cr: (Int, Int) -> Int): Double {
        val scale = minOf(w, h) / 432.0
        val centerX = (w - 1) * layout.reticleX
        val centerY = (h - 1) * layout.reticleY
        val radius = 27 // Covers center offset (3), outer ridge (20), and side sample (3).
        val size = 2 * radius + 1
        // Read a single bounded chroma patch, not the whole video frame.
        val patch = IntArray(size * size) { i ->
            val x = (centerX + (i % size - radius) * scale).roundToInt().coerceIn(0, w - 1)
            val y = (centerY + (i / size - radius) * scale).roundToInt().coerceIn(0, h - 1)
            cr(x, y)
        }
        fun sample(x: Int, y: Int) = patch[(y + radius) * size + x + radius]
        var best = 0.0
        for (cy in -3..3) for (cx in -3..3) {
            for (start in intArrayOf(4, 7, 10, 13, 16)) {
                var weakest = Double.POSITIVE_INFINITY
                for (sy in intArrayOf(-1, 1)) for (sx in intArrayOf(-1, 1)) {
                    var score = 0.0
                    for (r in start until start + 5) {
                        val x = cx + sx*r
                        val y = cy + sy*r
                        val v = sample(x, y)
                        val side = maxOf(sample(x + sx*3, y - sy*3), sample(x - sx*3, y + sy*3))
                        score += minOf(v - 145, v - side)
                    }
                    weakest = minOf(weakest, score / 5)
                }
                best = maxOf(best, weakest)
            }
        }
        return best
    }
}

internal object ShotImpactDetector {
    private val lookback = 820 * TICKS_PER_MS
    private val preroll = 190 * TICKS_PER_MS

    data class Window(val startTick: Long, val endTick: Long, val events: List<CounterChange>)
    data class Result(val impacts: List<SniperImpact>, val reason: String?)

    private fun eligible(event: CounterChange) = !event.reviewRequired && event.after.toLong() - event.before == 1L

    /** Merge overlapping search windows to decode each local section once. Capped by the
     * adapter before decoding to bound work on a mobile device. */
    fun windows(plan: MontagePlan): List<Window> {
        val windows = mutableListOf<Window>()
        for (event in plan.candidates.filter(::eligible).sortedBy { it.firstChangedTick }) {
            val owned = plan.ownedPovRanges?.ownedAt(event.firstChangedTick)
            if (plan.ownedPovRanges != null && owned == null) continue
            val start = maxOf(owned?.start ?: 0, event.firstChangedTick - lookback - preroll)
            val previous = windows.lastOrNull()
            if (previous != null && start <= previous.endTick) {
                windows[windows.lastIndex] = Window(previous.startTick, event.firstChangedTick, previous.events + event)
            } else windows += Window(start, event.firstChangedTick, listOf(event))
        }
        return windows
    }

    private data class Hit(val frame: ShotVisualFrame, val audio: ShotTransient, val fire: ShotVisualFrame,
                           val uncertainty: Long, val confidence: Int)

    fun analyze(window: Window, audio: List<ShotTransient>, frames: List<ShotVisualFrame>, plan: MontagePlan,
                excludedCounters: List<CounterChange> = emptyList(), trace: ((String, String) -> Unit)? = null): Result {
        if (audio.isEmpty() || frames.size < 2) return Result(emptyList(), "missing-corroboration")
        require(frames.zipWithNext().all { (a, b) -> a.tick < b.tick })
        require(audio.zipWithNext().all { (a, b) -> a.tick < b.tick })
        val hits = mutableListOf<Hit>()
        for (index in 1 until frames.size) {
            val frame = frames[index]
            val prior = frames[index - 1]
            val spacing = frame.tick - prior.tick
            val whiteOnset = frame.armCount >= 3 && frame.marker >= 28 && prior.marker < 22
            val redOnset = frame.redMarker >= 10 && (prior.redMarker < 6 ||
                (prior.redMarker < 10 && frame.redMarker - prior.redMarker >= 10))
            if (whiteOnset || redOnset) trace?.invoke("marker", "tick=${frame.tick} red=${frame.redMarker} priorRed=${prior.redMarker} white=${frame.marker} arms=${frame.armCount} spacing=$spacing cut=${frame.cut || prior.cut}")
            if (frame.cut || prior.cut || spacing > 50 * TICKS_PER_MS || (!whiteOnset && !redOnset)) continue
            val impulses = audio.filter { frame.tick - it.tick in -15 * TICKS_PER_MS..95 * TICKS_PER_MS }
            if (impulses.isEmpty()) continue
            if (impulses.size > 1) return Result(emptyList(), "ambiguous-acoustic-impulses")
            val impulse = impulses.single()
            val from = minOf(impulse.tick, frame.tick) - 43 * TICKS_PER_MS
            val through = maxOf(impulse.tick, frame.tick) + 16 * TICKS_PER_MS
            val neighborhood = frames.filter { it.tick in from..through }
            if (neighborhood.any { it.cut }) continue
            // Scoped shots can show local recoil after the acoustic attack. Only allow
            // the longer lead for a strong impulse and a clearly formed red marker.
            val firingLead = if (!impulse.soft && impulse.strength >= 8 && redOnset &&
                frame.redMarker >= 20) 65 else 43
            val firing = neighborhood.filter {
                (it.flash || it.localMotion) &&
                    it.tick - impulse.tick in -43 * TICKS_PER_MS..firingLead * TICKS_PER_MS
            }.minByOrNull { abs(it.tick - impulse.tick) }
            trace?.invoke("recoil", "marker=${frame.tick} audio=${impulse.tick} leadLimitMs=$firingLead recoil=${firing?.tick} flash=${firing?.flash} motion=${firing?.localMotion}")
            if (firing == null) continue
            if (impulse.soft) {
                // A weaker acoustic cue needs a strong marker and closer firing evidence.
                val strongMarker = (redOnset && frame.redMarker >= 14) || (whiteOnset && frame.armCount == 4)
                if (!strongMarker || abs(firing.tick - impulse.tick) > 26 * TICKS_PER_MS ||
                    frame.tick - impulse.tick > 65 * TICKS_PER_MS) continue
            }
            val confidence = 60 + (if (frame.armCount == 4 || redOnset) 10 else 0) +
                (if (firing.flash) 10 else 0) + (if (firing.localMotion) 10 else 0) +
                (if (impulse.strength >= 8) 10 else 0)
            trace?.invoke("score", "tick=${frame.tick} score=$confidence minimum=80")
            if (confidence >= 80) hits += Hit(frame, impulse, firing, maxOf(10 * TICKS_PER_MS, spacing), confidence)
        }
        if (hits.isEmpty()) return Result(emptyList(), "no-corroborated-hit")
        if (hits.distinctBy { it.audio.tick }.size != hits.size)
            return Result(emptyList(), "multiple-markers-for-one-impulse")

        val events = window.events.filter(::eligible)
        // A flagged increment in the same group may claim the same independent impact.
        fun overlaps(event: CounterChange) = event.firstChangedTick >= window.startTick &&
            event.firstChangedTick - lookback <= window.endTick
        if (plan.candidates.any { !eligible(it) && overlaps(it) } || excludedCounters.any(::overlaps)) {
            return Result(emptyList(), "nearby-unresolved-counter")
        }

        val owners = plan.spans.flatMap { span -> span.eventIds.map { it to span } }.toMap()
        val compatible = events.map { event ->
            val span = owners.getValue(event.id)
            hits.indices.filter { i ->
                val hit = hits[i]
                val tick = hit.frame.tick
                tick in (event.firstChangedTick - lookback)..event.firstChangedTick &&
                    tick - hit.uncertainty >= span.start && tick + hit.uncertainty < span.endExclusive
            }
        }
        // Count ordered one-to-one assignments, capped at two. Extra non-lethal hits
        // are allowed only when their timing cannot explain a counter increment.
        val eventCount = compatible.size
        val hitCount = hits.size
        val ways = Array(eventCount + 1) { IntArray(hitCount + 1) }
        ways[eventCount].fill(1)
        for (e in eventCount - 1 downTo 0) {
            val matches = compatible[e].toHashSet()
            for (h in hitCount - 1 downTo 0) {
                ways[e][h] = minOf(2, ways[e][h + 1] + if (h in matches) ways[e + 1][h + 1] else 0)
            }
        }
        if (ways[0][0] != 1) return Result(emptyList(), if (ways[0][0] == 0) "incomplete-attribution" else "ambiguous-hits")
        var nextHit = 0
        val impacts = events.mapIndexed { e, event ->
            val index = compatible[e].first { it >= nextHit && ways[e + 1][it + 1] == 1 }
            nextHit = index + 1
            val signal = hits[index]
            SniperImpact(event.id, signal.frame.tick, signal.uncertainty,
                "ghost-av-impact/1:${signal.confidence}:${signal.audio.tick}:${signal.fire.tick}", signal.audio.tick)
        }
        return Result(impacts, null)
    }
}
