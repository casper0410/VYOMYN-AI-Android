package com.vyomyn.ai.ghost.v1

import kotlin.math.abs
import kotlin.math.hypot

internal data class V1MotionEvidence(val frame: Long, val group: Int, val dx: Double, val dy: Double, val strength: Double)
internal enum class V1Ending { CLEAN_CUT, FINAL_FADE }
internal data class V1CreativeDecision(
    val requested: CreativeLane,
    val actual: CreativeLane,
    val blur: List<V1MotionEvidence>,
    val ending: V1Ending,
    val differentFrames: Int
)

/** Recovered selector. The caller supplies qualified LK track evidence and renderer capabilities. */
internal object V1Creative {
    private data class Group(val id: Int, val hits: Int, val kills: Int, val score: Double)
    private data class Candidate(val groups: Set<Int>, val ending: V1Ending, val score: Double, val changed: Int, val meaningful: Boolean)

    fun requested(completed: Int, variations: Int): CreativeLane {
        require(completed >= 0 && variations in 0..completed)
        return if (variations < (completed.toLong() + 1) * 30 / 100) CreativeLane.VARIATION else CreativeLane.ESTABLISHED
    }

    fun choose(
        timeline: V1EditPlan,
        evidence: List<V1MotionEvidence>,
        history: List<CreativeHistoryEntry>,
        blurQualified: Boolean,
        fadeQualified: Boolean
    ): V1CreativeDecision {
        val groups = timeline.groups.associateBy(V1Group::id)
        val kills = timeline.groups.flatMap(V1Group::killFrames).toLongArray()
        val cuts = timeline.groups.dropLast(1).map(V1Group::endFrame).toLongArray()
        require(evidence.zipWithNext().all { (a, b) -> a.frame < b.frame })
        val safe = evidence.filter { row ->
            val group = groups.getValue(row.group)
            require(row.frame in group.startFrame until group.endFrame && row.dx.isFinite() && row.dy.isFinite())
            require(row.strength in .05..1.0 && hypot(row.dx, row.dy) >= 1.5)
            blurQualified && !near(kills, row.frame, 27) && !near(cuts, row.frame, 24)
        }
        val byGroup = safe.groupBy(V1MotionEvidence::group)
        val eligible = timeline.groups.mapNotNull { group ->
            val rows = byGroup[group.id].orEmpty()
            if (rows.size < 4) null else Group(group.id, rows.size, group.killFrames.size,
                rows.map(V1MotionEvidence::strength).average() * minOf(1.0, rows.size / 12.0))
        }.sortedByDescending(Group::score)
        val signature = eligible.filter { it.kills >= 2 }.map(Group::id).toSet()
        val fade = if (fadeQualified && timeline.frames >= 18 && kills.all { timeline.frames - 18 - it >= 30 })
            V1Ending.FINAL_FADE else V1Ending.CLEAN_CUT
        val plans = listOf(
            signature to fade,
            eligible.take(2).map(Group::id).toSet() to fade,
            eligible.map(Group::id).toSet() to V1Ending.CLEAN_CUT,
            emptySet<Int>() to fade
        ).distinct().map { (selection, ending) ->
            val changedGroups = (signature - selection) + (selection - signature)
            val changed = safe.count { it.group in changedGroups &&
                (ending == fade || it.frame <= timeline.frames - 18) } + if (ending != fade) 17 else 0
            val selected = eligible.filter { it.id in selection }
            val score = 100 + 5 * selected.sumOf(Group::score) -
                100 * maxOf(0.0, selected.sumOf(Group::hits).toDouble() / timeline.frames - .15)
            Candidate(selection, ending, score, changed, changed >= 18 && (changedGroups.size >= 2 || ending != fade))
        }
        val requested = requested(history.size, history.count { it.lane == CreativeLane.VARIATION })
        val selected = if (requested == CreativeLane.VARIATION) plans.filter(Candidate::meaningful).maxByOrNull(Candidate::score)
            else null
        val actual = selected ?: plans.first()
        return V1CreativeDecision(requested, if (selected == null) CreativeLane.ESTABLISHED else CreativeLane.VARIATION,
            safe.filter { it.group in actual.groups }, actual.ending, actual.changed)
    }

    private fun near(sorted: LongArray, frame: Long, distance: Int): Boolean {
        val at = sorted.binarySearch(frame)
        if (at >= 0) return true
        val position = -at - 1
        return (position > 0 && frame - sorted[position - 1] <= distance) ||
            (position < sorted.size && sorted[position] - frame <= distance)
    }
}

internal object V1Motion {
    internal data class Tap(val x: Int, val y: Int, val weight: Float)

    fun evidence(frame: Long, group: Int, dx: DoubleArray, dy: DoubleArray): V1MotionEvidence? {
        require(dx.size == dy.size && dx.all(Double::isFinite) && dy.all(Double::isFinite))
        if (dx.size < 15) return null
        fun median(values: DoubleArray): Double {
            val sorted = values.sortedArray()
            return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) * .5
        }
        val x = median(dx)
        val y = median(dy)
        val magnitude = hypot(x, y)
        if (magnitude < 1.5) return null
        val agreeing = dx.indices.count { (dx[it] * x + dy[it] * y) / maxOf(hypot(dx[it], dy[it]) * magnitude, 1e-6) > .7 }
        val strength = ((magnitude - 1.5) / 5).coerceIn(0.0, 1.0)
        if (agreeing.toDouble() / dx.size < .60 || strength < .05) return null
        return V1MotionEvidence(frame, group, x, y, strength)
    }

    /** Stronger reference kernel. Preserve the two-stage RGB8 rounding in the eventual shader. */
    fun kernel(dx: Double, dy: Double, width: Int): List<Tap> {
        require(dx.isFinite() && dy.isFinite() && width > 0)
        val magnitude = hypot(dx, dy)
        require(magnitude >= 1.5)
        val raw = kotlin.math.round(magnitude * width / 480.0 * 1.3).toInt().coerceIn(3, 35)
        val length = if (raw % 2 == 0) raw + 1 else raw
        val center = (length - 1) / 2
        val samples = length * 8
        val values = FloatArray(length * length)
        for (i in 0 until samples) {
            val d = -center + 2.0 * center * i / (samples - 1)
            val x = center + d * dx / magnitude
            val y = center + d * dy / magnitude
            for (px in kotlin.math.floor(x).toInt()..kotlin.math.floor(x).toInt() + 1) {
                for (py in kotlin.math.floor(y).toInt()..kotlin.math.floor(y).toInt() + 1) {
                    if (px in 0 until length && py in 0 until length) {
                        values[py * length + px] += (maxOf(0.0, 1 - abs(x - px)) * maxOf(0.0, 1 - abs(y - py))).toFloat()
                    }
                }
            }
        }
        val sum = values.sum()
        return values.indices.mapNotNull {
            if (values[it] == 0f) null else Tap(it % length - center, it / length - center, values[it] / sum)
        }
    }
}
