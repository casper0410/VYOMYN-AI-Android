package com.vyomyn.ai.ghost.v1

import kotlin.math.abs

/** Measured comparison of the established and candidate renders, not selector estimates.
 * Both samples must come from the same scheduled source presentation and sampling grid.
 * A failed or incomplete comparison cannot earn variation history credit.
 */
internal class V1RenderedVariationVerifier(
    private val operationId: String,
    private val sourceSha256: String,
    private val timeline: V1EditPlan,
    private val schedule: V1FrameSchedule,
    private val protectedFrames: List<LongRange>,
    private val blurDifferenceFrames: Set<Long>,
    private val endingDiffers: Boolean
) {
    internal class Evidence private constructor(
        val operationId: String, val comparedFrames: Long, val changedFrames: Long,
        val changedGroups: Set<Int>, val actualEndingDifference: Boolean,
        val sourceSha256: String,
        private val blurPair: Pair<List<V1MotionEvidence>,List<V1MotionEvidence>>?
    ) {
        fun matchesBlurPair(established: List<V1MotionEvidence>,candidate: List<V1MotionEvidence>): Boolean =
            blurPair == (established to candidate)
        val qualifies: Boolean get() = changedFrames >= 18 &&
            (changedGroups.size >= 2 || actualEndingDifference)

        companion object {
            internal fun completed(verifier: V1RenderedVariationVerifier): Evidence {
                check(verifier.finished && !verifier.failed)
                return Evidence(verifier.operationId, verifier.compared, verifier.changed,
                    verifier.groups.toSet(), verifier.endingChanged, verifier.sourceSha256, verifier.validatedBlurPair)
            }
        }
    }

    private val expected = schedule.frames().iterator()
    private val kills = timeline.groups.flatMap(V1Group::killFrames)
    private val cuts = timeline.groups.dropLast(1).map(V1Group::endFrame)
    private val fade = if (endingDiffers) V1T13.eligible(timeline.frames, kills, protectedFrames) else null
    private var compared = 0L
    private var changed = 0L
    private val groups = mutableSetOf<Int>()
    private var endingChanged = false
    private var finished = false
    private var failed = false
    private var validatedBlurPair: Pair<List<V1MotionEvidence>,List<V1MotionEvidence>>? = null

    init {
        require(operationId.isNotBlank() && sourceSha256.matches(sha256Pattern))
        require(schedule.durationTicks == timeline.durationTicks && kills.isNotEmpty())
        require(protectedFrames.all { !it.isEmpty() && it.first >= 0 && it.last < timeline.frames })
        require(kills.all { k -> protectedFrames.any { k in it } })
        require(!endingDiffers || fade != null)
        require(blurDifferenceFrames.all { it in 0 until timeline.frames && isSafe(it) })
    }

    fun requireBoundTo(source: V1Source, schedule: V1FrameSchedule) {
        require(source.contentSha256 == sourceSha256 && schedule === this.schedule)
    }

    fun validateBlurPair(established: List<V1MotionEvidence>, candidate: List<V1MotionEvidence>) {
        require(!endingDiffers && compared==0L && !failed && !finished && validatedBlurPair==null)
        for (lane in listOf(established,candidate)) {
            require(lane.map { it.frame }.distinct().size == lane.size)
            for (row in lane) {
                require(row.frame in 0 until timeline.frames && isSafe(row.frame))
                val group = timeline.groups.single { it.id == row.group }
                require(row.frame in group.startFrame until group.endFrame)
                require(row.dx.isFinite() && row.dy.isFinite() &&
                    kotlin.math.hypot(row.dx,row.dy) >= 1.5 && row.strength in .05..1.0)
            }
        }
        val a = established.associateBy { it.frame }
        val b = candidate.associateBy { it.frame }
        require((a.keys+b.keys).filter { a[it]!=b[it] }.toSet()==blurDifferenceFrames)
        validatedBlurPair=established.toList() to candidate.toList()
    }

    private fun isSafe(index: Long): Boolean =
        kills.none { abs(it - index) <= 27 } && cuts.none { abs(it - index) <= 24 } &&
            protectedFrames.none { index in it }

    /** RGB8 comparison on a fixed common grid. A >3-level channel delta counts as visible
     * for this diagnostic; any nonzero delta on a protected or undeclared frame fails.
     * Full-resolution and approved reference effect parity remain separate gates.
     */
    fun observe(established: V1ScheduledFrame, candidate: V1ScheduledFrame,
        establishedRgb: ByteArray, candidateRgb: ByteArray) {
        check(!finished && !failed)
        try {
            require(expected.hasNext() && established == expected.next() && candidate == established) {
                "Render presentations differ or are missing"
            }
            require(established.index == compared && establishedRgb.isNotEmpty() &&
                establishedRgb.size % 3 == 0 && establishedRgb.size == candidateRgb.size)
            if (compared == 0L) sampleBytes = establishedRgb.size
            require(sampleBytes == establishedRgb.size) { "Comparison grid changed" }
            val frame = established.index
            val group = timeline.groups.getOrNull(established.clipIndex) ?: error("Unknown group")
            require(frame in group.startFrame until group.endFrame)
            val inEnding = fade != null && frame > fade.startFrame
            val blurDiffers = frame in blurDifferenceFrames
            var delta = 0
            for (i in establishedRgb.indices) {
                delta = maxOf(delta, abs((establishedRgb[i].toInt() and 255) -
                    (candidateRgb[i].toInt() and 255)))
            }
            if (delta != 0) check(isSafe(frame) && (inEnding || blurDiffers)) {
                "Unexpected or unsafe rendered difference on frame $frame"
            }
            if (delta > 3) {
                changed++
                if (blurDiffers && !inEnding) groups += group.id
                if (inEnding && !blurDiffers) endingChanged = true
            }
            compared++
        } catch (failure: Throwable) {
            failed = true
            throw failure
        }
    }

    private var sampleBytes = 0

    fun finish(): Evidence {
        check(!failed && !finished && !expected.hasNext() && compared == timeline.frames) {
            "Incomplete or failed render comparison"
        }
        finished = true
        return Evidence.completed(this)
    }
}
