package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.api.ReviewWindow
import com.vyomyn.ai.ghost.api.ownedAt
import java.security.MessageDigest

internal fun ticks(ptsUs: Long): Long {
    require(ptsUs >= 0)
    return Math.multiplyExact(ptsUs, 6L)
}

internal class BaselineSampler {
    private var due = 0L
    private val seen = HashSet<String>()
    private val sha = MessageDigest.getInstance("SHA-256")
    var duplicates = 0
        private set

    fun due(tick: Long): Boolean {
        if (tick < due) return false
        due = (tick / 3_000_000L + 1) * 3_000_000L
        return true
    }

    fun fresh(rgb: ByteArray): Boolean {
        if (seen.add(sha.digest(rgb).hex())) return true
        duplicates++
        return false
    }
}

internal fun correct(rows: List<CounterObservation>, owned: List<PovRange>? = null): List<CounterObservation> =
    rows.mapIndexed { i, row ->
        val p = rows.getOrNull(i - 1)
        val n = rows.getOrNull(i + 1)
        if (p?.raw != null && n != null && p.raw == n.raw && row.raw == p.raw + 1 &&
            row.tick - p.tick in 1..4_500_000L && n.tick - row.tick in 1..4_500_000L &&
            (owned == null || owned.ownedAt(p.tick)?.let { n.tick < it.endExclusive } == true)
        ) row.copy(corrected = p.raw) else row
    }

internal fun windows(rows: List<CounterObservation>, end: Long, qualifyTransitions: Boolean = false): List<ReviewWindow> {
    val result = mutableListOf<ReviewWindow>()
    rows.zipWithNext { p, q ->
        val a = p.corrected
        val b = q.corrected
        val reason = when {
            a == null && b == null -> return@zipWithNext
            a == null -> "hud_reappearance"
            b == null -> "hud_disappearance"
            b - a > 1 -> "multi_kill_transition"
            b < a -> "counter_reversal"
            q.tick - p.tick > 4_500_000 -> "observation_gap"
            qualifyTransitions && b == a + 1 -> "verify_increment"
            else -> return@zipWithNext
        }
        val left = maxOf(0L, p.tick - 1_500_000)
        val right = minOf(end, q.tick + 1_500_000)
        val last = result.lastOrNull()
        if (last != null && left <= last.endInclusive) {
            result[result.lastIndex] = last.copy(
                endInclusive = maxOf(right, last.endInclusive),
                reasons = (last.reasons + reason).distinct()
            )
        } else result.add(ReviewWindow(left, right, listOf(reason)))
    }
    return result
}

internal class CounterTimeline(
    private val source: String,
    private val ptsUs: LongArray,
    private val durationUs: Long,
    private val owned: List<PovRange>? = null
) {
    init {
        require(ptsUs.isNotEmpty() && ptsUs.first() == 0L && ptsUs.last() < durationUs)
        require((1 until ptsUs.size).all { ptsUs[it] > ptsUs[it - 1] }) { "Non-monotone display PTS" }
    }

    private fun change(
        p: CounterObservation, q: CounterObservation, status: String,
        support: CounterObservation? = null, count: Int = 1
    ): CounterChange {
        val last = support ?: q
        // Protect through the next frame boundary, padded outward by one Android microsecond.
        val end = ptsUs.getOrElse(last.frame + 1) { durationUs }
        return CounterChange(
            "$source:${q.frame}:${q.window ?: 0}", p.corrected!!, q.corrected!!, p.tick, q.tick,
            support?.tick, count, status, status != "kill_candidate",
            maxOf(0L, p.tick - 6), ticks(end) + 6
        )
    }

    fun baseline(rows: List<CounterObservation>): List<CounterChange> {
        val result = mutableListOf<CounterChange>()
        var previous: CounterObservation? = null
        var povGap = false
        for (q in rows) {
            if (q.povOwned == false) { povGap = true; continue }
            val b = q.corrected ?: continue
            val p = previous
            val crossedPov = p != null && owned != null && owned.ownedAt(p.tick)?.let { q.tick < it.endExclusive } != true
            if (q.povOwned == true && (povGap || crossedPov || (p != null && q.tick - p.tick > 4_500_000L))) {
                // Retain the last personal count; never infer a kill across unowned or unknown footage.
                if (p == null || b >= requireNotNull(p.corrected)) { previous = q; povGap = false }
                continue
            }
            previous = q
            if (p == null || p.corrected == b) continue
            val delta = b - p.corrected!!
            val status = when {
                q.tick - p.tick > 4_500_000 -> "gap_review"
                delta == 1 -> "kill_candidate"
                delta > 1 -> "multi_kill_review"
                else -> "counter_reversal"
            }
            result += change(p, q, status)
        }
        return result
    }

    private data class Run(
        val first: CounterObservation, var last: CounterObservation, var count: Int,
        var firstSupport: CounterObservation? = null
    )

    fun recover(
        base: List<CounterChange>, windows: List<ReviewWindow>, dense: List<CounterObservation>,
        qualifyTransitions: Boolean = false
    ): Pair<List<CounterChange>, List<CounterChange>> {
        val candidates = base.toMutableList()
        val issues = mutableListOf<CounterChange>()
        val supported = mutableListOf<CounterChange>()
        val known = base.map { it.before to it.after }.toMutableSet()
        var frame = 0
        var offset = 0
        windows.forEachIndexed { index, window ->
            val runs = mutableListOf<Run>()
            while (frame < ptsUs.size && ticks(ptsUs[frame]) < window.start) frame++
            while (frame < ptsUs.size && ticks(ptsUs[frame]) <= window.endInclusive) {
                val r = dense.getOrNull(offset++) ?: error("Incomplete dense window")
                check(r.window == index + 1 && r.frame == frame && r.tick == ticks(ptsUs[frame])) {
                    "Dense PTS coverage mismatch"
                }
                frame++
                val run = runs.lastOrNull()
                if (run == null || r.raw != run.first.raw || r.tick - run.last.tick > 600_000L) {
                    runs += Run(r, r, 1)
                } else {
                    run.last = r
                    run.count++
                    if (run.count == 3) run.firstSupport = r
                }
            }
            check(runs.isNotEmpty()) { "Empty dense window" }
            runs.zipWithNext { a, b ->
                val from = a.last.raw ?: return@zipWithNext
                val to = b.first.raw ?: return@zipWithNext
                if (minOf(a.count, b.count) < 3 || b.first.tick - a.last.tick !in 1..600_000L) return@zipWithNext
                if (qualifyTransitions && owned != null &&
                    owned.ownedAt(a.last.tick)?.let { b.firstSupport!!.tick < it.endExclusive } != true
                ) return@zipWithNext
                if (to - from != 1) {
                    issues += change(a.last, b.first, "unexpected_transition", b.last, b.count)
                } else if (qualifyTransitions) {
                    supported += change(a.last, b.first, "kill_candidate", checkNotNull(b.firstSupport), 3)
                } else if (known.add(from to to)) {
                    candidates += change(a.last, b.first, "adaptive_recovery_review", b.last, b.count)
                }
            }
        }
        check(offset == dense.size) { "Unexpected dense observations" }
        if (qualifyTransitions) return reconcile(candidates, supported, issues) to issues
        return candidates.sortedBy { it.firstChangedTick } to issues
    }
    /**
     * Dense windows locate the transition. A matching coarse bracket supplies independent
     * context and prevents short, plausible-looking glyph changes from becoming anchors.
     */
    private fun reconcile(
        coarse: List<CounterChange>, dense: List<CounterChange>, conflicts: List<CounterChange>
    ): List<CounterChange> {
        val result = mutableListOf<CounterChange>()
        var verifiedCount = -1
        for (event in coarse.sortedBy { it.firstChangedTick }) {
            if (event.after <= event.before || event.status == "gap_review") {
                result += event
                continue
            }
            val within = dense.filter {
                it.firstChangedTick > event.previousReadTick &&
                    it.firstChangedTick <= event.firstChangedTick &&
                    it.before >= event.before && it.after <= event.after
            }
            var value = event.before
            val monotone = within.isNotEmpty() && within.all { step ->
                (step.before == value).also { value = step.after }
            } && value == event.after
            // A nearby competing run between the same coarse observations leaves this
            // attribution unresolved, even when a monotonic subset could be selected.
            val competing = conflicts.any {
                it.firstChangedTick > event.previousReadTick && it.firstChangedTick <= event.firstChangedTick
            }
            if (monotone && !competing && event.before >= verifiedCount) {
                result += within
                verifiedCount = event.after
            } else result += event.copy(status = "unverified_transition", reviewRequired = true)
        }
        // A dense-only rise remains review evidence when the coarse pass could not see it.
        // Coarse conflicts already represent their bracket, so avoid duplicating that review.
        for (step in dense) {
            if (coarse.none { step.firstChangedTick > it.previousReadTick &&
                    step.firstChangedTick <= it.firstChangedTick } &&
                conflicts.none { it.previousReadTick < requireNotNull(step.lastSupportTick) &&
                    step.previousReadTick < (it.lastSupportTick ?: it.firstChangedTick) }) {
                result += step.copy(status = "adaptive_recovery_review", reviewRequired = true)
            }
        }
        return result.sortedBy { it.firstChangedTick }
    }

}
