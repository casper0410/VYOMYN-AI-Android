package com.vyomyn.ai.domain.editing

import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.VideoClip
import kotlin.math.abs

/**
 * Canonical piecewise speed-curve time mapping shared by preview, split, keyframe evaluation,
 * timeline rendering, preflight validation, and Media3 export compilation (Audit E02, E09).
 *
 * For a speed curve v(u) defined on normalized source progress u in [0, 1]:
 *   dt = ds / v(s / sourceDurationUs)
 * Equal halves of a 10 s clip at 0.5x and 2.0x integrate to:
 *   5 / 0.5 + 5 / 2.0 = 10.0 + 2.5 = 12.5 s (12_500_000 us) — never the arithmetic average.
 */
object TimelineTimeMap {

    const val MIN_CLIP_DURATION_US = 100_000L
    private const val INTEGRATION_STEPS = 256

    /**
     * Normalizes speed ramp points into a sorted, clamped piecewise curve spanning [0f, 1f].
     * If fewer than 2 points exist, returns an empty list signaling constant speed.
     */
    fun normalizeRamp(points: List<SpeedRampPoint>): List<SpeedRampPoint> {
        if (points.size < 2) return emptyList()
        val sorted = points
            .map {
                SpeedRampPoint(
                    normalizedPosition = it.normalizedPosition.coerceIn(0f, 1f),
                    speed = it.speed.coerceIn(0.25f, 4.0f)
                )
            }
            .sortedBy { it.normalizedPosition }

        val result = mutableListOf<SpeedRampPoint>()
        if (sorted.first().normalizedPosition > 0.0001f) {
            result += SpeedRampPoint(0f, sorted.first().speed)
        }
        sorted.forEach { pt ->
            val sameAsLast = result.isNotEmpty() && abs(result.last().normalizedPosition - pt.normalizedPosition) < 1e-5f
            if (sameAsLast) {
                val alreadyStep = result.size >= 2 &&
                    abs(result[result.lastIndex - 1].normalizedPosition - pt.normalizedPosition) < 1e-5f
                val sameSpeed = abs(result.last().speed - pt.speed) < 1e-4f
                if (alreadyStep || sameSpeed) {
                    result[result.lastIndex] = pt
                } else {
                    // Preserve intentional step boundary (left limit + right limit at same normalized position)
                    result += pt
                }
            } else {
                result += pt
            }
        }
        if (result.last().normalizedPosition < 0.9999f) {
            result += SpeedRampPoint(1f, result.last().speed)
        }
        return result
    }

    /**
     * Evaluates instantaneous playback speed at normalized source position u in [0, 1].
     * Uses piecewise-linear interpolation between adjacent control points, or step segments
     * when two points share a boundary.
     */
    fun speedAtNormalizedSource(
        normalizedSource: Double,
        constantSpeed: Float,
        rampPoints: List<SpeedRampPoint>
    ): Double {
        val u = normalizedSource.coerceIn(0.0, 1.0)
        val norm = normalizeRamp(rampPoints)
        if (norm.size < 2) {
            return constantSpeed.toDouble().coerceIn(0.25, 4.0)
        }
        for (i in 0 until norm.lastIndex) {
            val a = norm[i]
            val b = norm[i + 1]
            val aPos = a.normalizedPosition.toDouble()
            val bPos = b.normalizedPosition.toDouble()
            if (u <= bPos + 1e-9 || i == norm.lastIndex - 1) {
                val span = bPos - aPos
                if (span <= 1e-6) return b.speed.toDouble().coerceIn(0.25, 4.0)
                val t = ((u - aPos) / span).coerceIn(0.0, 1.0)
                return (a.speed.toDouble() + (b.speed.toDouble() - a.speed.toDouble()) * t).coerceIn(0.25, 4.0)
            }
        }
        return norm.last().speed.toDouble().coerceIn(0.25, 4.0)
    }

    /**
     * Computes exact timeline duration in microseconds by integrating dt = ds / v(s)
     * across each piecewise segment (exact closed-form logarithmic integral for linear ramps,
     * falling back cleanly to constant division when v0 == v1).
     */
    fun computeTimelineDurationUs(
        sourceDurationUs: Long,
        constantSpeed: Float,
        rampPoints: List<SpeedRampPoint>,
        isFreezeFrame: Boolean = false
    ): Long {
        val safeSource = sourceDurationUs.coerceAtLeast(MIN_CLIP_DURATION_US)
        if (isFreezeFrame) return safeSource

        val norm = normalizeRamp(rampPoints)
        if (norm.size < 2) {
            val spd = constantSpeed.toDouble().coerceIn(0.25, 4.0)
            return (safeSource / spd).toLong().coerceAtLeast(MIN_CLIP_DURATION_US)
        }

        val totalEditUs = integrateNormalizedInterval(
            sourceDurationUs = safeSource,
            ramp = norm,
            uStart = 0.0,
            uEnd = 1.0
        )
        return totalEditUs.toLong().coerceAtLeast(MIN_CLIP_DURATION_US)
    }

    /**
     * Maps a source timestamp (relative to source asset start, within [clip.sourceStartUs, clip.sourceEndUs])
     * to an edit-timeline offset relative to clip start [0, clip.timelineDurationUs].
     */
    fun sourceOffsetToEditOffsetUs(clip: VideoClip, sourceOffsetUs: Long): Long {
        val srcDur = clip.sourceDurationUs
        val clamped = sourceOffsetUs.coerceIn(0L, srcDur)
        if (clip.isFreezeFrame) return clamped
        val norm = normalizeRamp(clip.speedRampPoints)
        if (norm.size < 2) {
            val spd = clip.speed.toDouble().coerceIn(0.25, 4.0)
            return (clamped / spd).toLong().coerceIn(0L, clip.timelineDurationUs)
        }
        val uEnd = clamped.toDouble() / srcDur.toDouble()
        return integrateNormalizedInterval(srcDur, norm, 0.0, uEnd)
            .toLong()
            .coerceIn(0L, clip.timelineDurationUs)
    }

    /**
     * Inverse maps an edit-timeline offset [0, clip.timelineDurationUs] to a source offset
     * [0, clip.sourceDurationUs] via strictly monotonic binary search over the integral.
     */
    fun editOffsetToSourceOffsetUs(clip: VideoClip, editOffsetUs: Long): Long {
        val editDur = clip.timelineDurationUs
        val srcDur = clip.sourceDurationUs
        val clampedEdit = editOffsetUs.coerceIn(0L, editDur)
        if (clip.isFreezeFrame) return clampedEdit.coerceIn(0L, srcDur)
        val norm = normalizeRamp(clip.speedRampPoints)
        if (norm.size < 2) {
            val spd = clip.speed.toDouble().coerceIn(0.25, 4.0)
            return (clampedEdit * spd).toLong().coerceIn(0L, srcDur)
        }

        var lo = 0.0
        var hi = 1.0
        val target = clampedEdit.toDouble()
        repeat(40) {
            val mid = (lo + hi) * 0.5
            val editAtMid = integrateNormalizedInterval(srcDur, norm, 0.0, mid)
            if (editAtMid < target) {
                lo = mid
            } else {
                hi = mid
            }
        }
        return (((lo + hi) * 0.5) * srcDur).toLong().coerceIn(0L, srcDur)
    }

    /**
     * Evaluates instantaneous speed at a given source timestamp (microseconds from source start)
     * for Media3 SpeedProvider compatibility.
     */
    fun speedAtSourceOffsetUs(clip: VideoClip, sourceOffsetUs: Long): Float {
        if (clip.isFreezeFrame) return 1f
        val u = (sourceOffsetUs.toDouble() / clip.sourceDurationUs.toDouble()).coerceIn(0.0, 1.0)
        return speedAtNormalizedSource(u, clip.speed, clip.speedRampPoints).toFloat()
    }

    /**
     * Splits a clip's speed ramp at normalized source cut position uCut in (0, 1),
     * re-normalizing left into [0, 1] and right into [0, 1].
     */
    fun splitSpeedRamp(
        rampPoints: List<SpeedRampPoint>,
        constantSpeed: Float,
        uCut: Double
    ): Pair<List<SpeedRampPoint>, List<SpeedRampPoint>> {
        val norm = normalizeRamp(rampPoints)
        if (norm.size < 2) return emptyList<SpeedRampPoint>() to emptyList()
        val cut = uCut.coerceIn(0.01, 0.99)
        val cutSpeed = speedAtNormalizedSource(cut, constantSpeed, norm).toFloat()

        val leftRaw = mutableListOf<SpeedRampPoint>()
        norm.filter { it.normalizedPosition < cut - 1e-4 }.forEach { pt ->
            leftRaw += SpeedRampPoint((pt.normalizedPosition / cut).toFloat().coerceIn(0f, 1f), pt.speed)
        }
        leftRaw += SpeedRampPoint(1f, cutSpeed)

        val rightRaw = mutableListOf<SpeedRampPoint>()
        rightRaw += SpeedRampPoint(0f, cutSpeed)
        val rightSpan = 1.0 - cut
        norm.filter { it.normalizedPosition > cut + 1e-4 }.forEach { pt ->
            rightRaw += SpeedRampPoint(((pt.normalizedPosition - cut) / rightSpan).toFloat().coerceIn(0f, 1f), pt.speed)
        }

        return normalizeRamp(leftRaw) to normalizeRamp(rightRaw)
    }

    /**
     * Exact integral of dt = (sourceDurationUs * du) / v(u) over [uStart, uEnd] using
     * piecewise analytical formula for linear speed segments (exact for both constant steps
     * and linear ramps).
     */
    private fun integrateNormalizedInterval(
        sourceDurationUs: Long,
        ramp: List<SpeedRampPoint>,
        uStart: Double,
        uEnd: Double
    ): Double {
        if (uEnd <= uStart) return 0.0
        var acc = 0.0
        for (i in 0 until ramp.lastIndex) {
            val aPos = ramp[i].normalizedPosition.toDouble()
            val bPos = ramp[i + 1].normalizedPosition.toDouble()
            if (bPos <= uStart || aPos >= uEnd) continue
            val segStart = maxOf(aPos, uStart)
            val segEnd = minOf(bPos, uEnd)
            val segDu = segEnd - segStart
            if (segDu <= 1e-9) continue

            val span = bPos - aPos
            val vA = ramp[i].speed.toDouble().coerceIn(0.25, 4.0)
            val vB = ramp[i + 1].speed.toDouble().coerceIn(0.25, 4.0)
            val vStart = if (span <= 1e-9) vA else vA + (vB - vA) * ((segStart - aPos) / span)
            val vEnd = if (span <= 1e-9) vB else vA + (vB - vA) * ((segEnd - aPos) / span)

            val ds = sourceDurationUs.toDouble() * segDu
            val dt = if (abs(vEnd - vStart) < 1e-6) {
                ds / vStart
            } else {
                // Integral of ds / (vStart + (vEnd - vStart) * t) for t in [0, 1] = ds * ln(vEnd / vStart) / (vEnd - vStart)
                ds * kotlin.math.ln(vEnd / vStart) / (vEnd - vStart)
            }
            acc += dt
        }
        return acc
    }
}
