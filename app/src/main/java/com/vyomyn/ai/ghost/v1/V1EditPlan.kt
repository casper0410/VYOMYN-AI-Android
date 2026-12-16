package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.edit.MontageSpan
import com.vyomyn.ai.ghost.v1.V1OutputClock.FRAME_TICKS
import com.vyomyn.ai.ghost.v1.V1OutputClock.TICKS_PER_SECOND
import kotlin.math.round

internal enum class V1MatchMode(val preTicks: Long, val postTicks: Long) {
    SND(18_000_000L, 7_200_000L),
    HP(11_400_000L, 4_500_000L),
    CONTROL(11_400_000L, 4_500_000L)
}

internal data class V1KillAnchor(
    val id: String,
    val tick: Long,
    val protectStart: Long = tick,
    val protectEndExclusive: Long = tick + 1
) {
    init { require(id.isNotBlank() && tick >= 0 && protectStart in 0..tick && protectEndExclusive > tick) }
}

internal data class V1Group(
    val id: Int,
    val span: MontageSpan,
    val outputStartTick: Long,
    val outputEndTick: Long,
    val startFrame: Long,
    val endFrame: Long,
    val killFrames: List<Long>
)

internal data class V1EditPlan(val mode: V1MatchMode, val groups: List<V1Group>) {
    val spans get() = groups.map(V1Group::span)
    val frames get() = groups.last().endFrame
    val audioFrames get() = Math.multiplyExact(frames, 800L)
    val durationTicks get() = groups.last().outputEndTick
}

/** Reference pacing with separately enforced native-frame and ownership boundaries. */
internal object V1EditPlanner {
    private data class Window(val start: Long, val end: Long, val kills: List<V1KillAnchor>)

    fun reference(anchors: List<V1KillAnchor>, durationTicks: Long, mode: V1MatchMode): V1EditPlan =
        build(anchors, durationTicks, mode) { _, from, to -> from to to }

    fun native(
        anchors: List<V1KillAnchor>,
        framePtsUs: LongArray,
        durationUs: Long,
        mode: V1MatchMode,
        owned: List<PovRange>,
        checkpoint: () -> Unit = {}
    ): V1EditPlan {
        val end = V1OutputClock.usToTicks(durationUs)
        val pts = LongArray(framePtsUs.size + 1) { index ->
            if (index % 4096 == 0) checkpoint()
            if (index == framePtsUs.size) end else V1OutputClock.usToTicks(framePtsUs[index])
        }
        for (index in 1 until pts.size) {
            if (index % 4096 == 0) checkpoint()
            require(pts[index] > pts[index - 1]) { "Source frame index is not strictly ordered" }
        }
        require(framePtsUs.isNotEmpty() && owned.isNotEmpty()) { "Verified selected-player coverage is required" }
        var previousEnd = 0L
        for (range in owned) {
            require(range.start >= previousEnd && range.endExclusive > range.start)
            require(pts.binarySearch(range.start) >= 0 && pts.binarySearch(range.endExclusive) >= 0) {
                "Ownership must be bound to source presentation boundaries"
            }
            previousEnd = range.endExclusive
        }
        return build(anchors, end, mode) { kill, requestedStart, requestedEnd ->
            checkpoint()
            require(pts.binarySearch(kill.tick) in framePtsUs.indices) { "Kill anchor is absent from source frame index" }
            val ownedIndex = owned.binarySearchBy(kill.protectStart) { it.start }.let { if (it < 0) -it - 2 else it }
            val owner = owned.getOrNull(ownedIndex)
            require(owner != null && kill.protectStart >= owner.start && kill.protectEndExclusive <= owner.endExclusive) {
                "Protected event ${kill.id} is outside verified selected-player coverage"
            }
            fun floorNative(tick: Long): Long {
                val at = pts.binarySearch(tick)
                return pts[if (at < 0) -at - 2 else at]
            }
            fun ceilNative(tick: Long): Long {
                val at = pts.binarySearch(tick)
                return pts[if (at < 0) -at - 1 else at]
            }
            floorNative(requestedStart.coerceAtLeast(owner.start)) to
                ceilNative(requestedEnd.coerceAtMost(owner.endExclusive))
        }
    }

    private fun build(
        anchors: List<V1KillAnchor>, end: Long, mode: V1MatchMode,
        bounds: (V1KillAnchor, Long, Long) -> Pair<Long, Long>
    ): V1EditPlan {
        require(anchors.isNotEmpty() && end in 1..(Long.MAX_VALUE - 10*TICKS_PER_SECOND))
        val ordered = anchors.sortedBy(V1KillAnchor::tick)
        require(ordered.distinctBy(V1KillAnchor::tick).size == ordered.size && ordered.distinctBy(V1KillAnchor::id).size == ordered.size)
        val requested = ordered.map { kill ->
            require(kill.protectEndExclusive <= end)
            val (start, stop) = bounds(
                kill, minOf((kill.tick - mode.preTicks).coerceAtLeast(0), kill.protectStart),
                maxOf((kill.tick + mode.postTicks).coerceAtMost(end), kill.protectEndExclusive)
            )
            require(start in 0..kill.protectStart && stop in kill.protectEndExclusive..end)
            Window(start, stop, listOf(kill))
        }.sortedBy(Window::start)
        val windows = mutableListOf<Window>()
        for (next in requested) {
            val last = windows.lastOrNull()
            if (last != null && last.end >= next.start) {
                windows[windows.lastIndex] = Window(last.start, maxOf(last.end, next.end), last.kills + next.kills)
            } else windows += next
        }
        var cursor = 0L
        val groups = windows.mapIndexed { index, window ->
            val tail = cursor + window.end - window.start
            val first = frameBoundary(cursor)
            val last = frameBoundary(tail)
            require(last > first) { "A retained group has no presentable 60 Hz frame" }
            val kills = window.kills.sortedBy(V1KillAnchor::tick)
            val mapped = kills.map {
                round((cursor + it.tick - window.start).toDouble() / FRAME_TICKS).toLong().coerceIn(first, last - 1)
            }
            V1Group(index + 1, MontageSpan(window.start, window.end, kills.map(V1KillAnchor::id)),
                cursor, tail, first, last, mapped).also { cursor = tail }
        }
        require(groups.flatMap { it.span.eventIds } == ordered.map(V1KillAnchor::id))
        return V1EditPlan(mode, groups)
    }

    private fun frameBoundary(ticks: Long): Long = if (ticks == 0L) 0L else V1OutputClock.frameCount(ticks)
}
