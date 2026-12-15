package com.vyomyn.ai.ghost.sniper

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ProjectDocument
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.sin

/** One optional, duration-neutral ramp per qualified shot sequence. All changed
 * rates are outside shot uncertainty, counter brackets, and transition wings. */
internal object SniperMotion {
    private val legacy = floatArrayOf(.97f, .92f, .85f, .81f, .85f, .92f, .97f)
    private val smooth = FloatArray(12) { index ->
        val amplitude = sin(PI * (index + 1) / 13)
        1f - .23f * (amplitude * amplitude).toFloat()
    }
    private val legacyRates = compensated(legacy)
    private val smoothRates = compensated(smooth)
    private fun compensated(slow: FloatArray) =
        slow + slow.map { (1.0 / (2.0 - 1.0 / it)).toFloat() }.toFloatArray()

    data class Ramp(val clipStartUs: Long, val startOffsetUs: Long, val fine: Boolean = false) {
        private val stepUs get() = if (fine) 24_000L else 48_000L
        private val rates get() = if (fine) smoothRates else legacyRates
        val durationUs: Long get() = stepUs * rates.size
        val endOffsetUs: Long get() = startOffsetUs + durationUs
        val outputStartUs: Long get() = clipStartUs + startOffsetUs

        fun rateAt(sourceOffsetUs: Long): Float = if (sourceOffsetUs in startOffsetUs until endOffsetUs)
            rates[((sourceOffsetUs - startOffsetUs) / stepUs).toInt()] else 1f

        fun nextChangeAfter(sourceOffsetUs: Long): Long? = when {
            sourceOffsetUs < startOffsetUs -> startOffsetUs
            sourceOffsetUs >= endOffsetUs -> null
            else -> startOffsetUs + ((sourceOffsetUs - startOffsetUs) / stepUs + 1) * stepUs
        }

        fun sourceTime(outputUs: Double): Double {
            if (outputUs < outputStartUs || outputUs >= outputStartUs + durationUs) return outputUs
            var remaining = outputUs - outputStartUs
            for ((i, rate) in rates.withIndex()) {
                val length = stepUs / rate.toDouble()
                if (remaining < length) return outputStartUs + i * stepUs + remaining * rate
                remaining -= length
            }
            return outputStartUs + durationUs.toDouble()
        }

        internal fun neutralDuration() = abs(rates.sumOf { stepUs / it.toDouble() } - durationUs) <= 1.0

        override fun toString(): String = "Ramp(clipStartUs=$clipStartUs, startOffsetUs=$startOffsetUs" +
            (if (fine) ", fine=true)" else ")")
    }

    fun ramps(doc: ProjectDocument): Map<String, Ramp> {
        if (doc.autoConfig.mode != AutoMontageMode.SNIPER || !doc.hasPinnedMontage ||
            doc.sniperVisualImpacts.isEmpty()) return emptyMap()
        val plan = requireNotNull(doc.montagePlan)
        val events = plan.candidates.associateBy { it.id }
        val impacts = doc.sniperVisualImpacts.associateBy { it.eventId }
        var lastRamp = -4_000_000L
        return buildMap {
            for ((index, span) in plan.spans.withIndex()) {
                val clip = doc.videoClips.getOrNull(index) ?: continue
                val protected = span.eventIds.map { events.getValue(it) }
                for (event in protected) {
                    val impact = impacts[event.id] ?: continue
                    if (event.reviewRequired) continue
                    val fine = impact.acousticTick != null
                    val length = Ramp(0, 0, fine).durationUs
                    val margin = if (fine) 64_000L else 100_000L
                    val after = maxOf((event.protectEndExclusiveTick + 5) / 6,
                        (impact.sourceTick + impact.uncertaintyTicks + 5) / 6) + if (fine) 80_000L else 120_000L
                    val starts = if (fine) listOf(impact.beatTick / 6 - margin - 8_000 - length, after) else listOf(after)
                    val start = starts.firstOrNull { a ->
                        val end = a + length
                        val globalStart = clip.timelineStartUs + a - clip.sourceStartUs
                        globalStart - lastRamp >= 2_500_000L && end + 180_000L <= clip.sourceEndUs &&
                            a - clip.sourceStartUs >= (if (fine) 100_000L else 180_000L) &&
                            a - impact.sourceTick / 6 <= 1_000_000L && protected.none {
                                val shot = impacts[it.id]
                                val lower = shot?.let { s ->
                                    minOf(it.protectStartTick, s.sourceTick - s.uncertaintyTicks, s.beatTick)
                                } ?: it.protectStartTick
                                val upper = maxOf(it.protectEndExclusiveTick,
                                    shot?.let { s -> s.sourceTick + s.uncertaintyTicks } ?: it.protectEndExclusiveTick)
                                (a - margin) * 6 < upper && lower < (end + margin) * 6
                            }
                    } ?: continue
                    val ramp = Ramp(clip.timelineStartUs, start - clip.sourceStartUs, fine)
                    if (!ramp.neutralDuration()) continue
                    put(clip.id, ramp)
                    lastRamp = ramp.outputStartUs
                    break
                }
            }
        }
    }
}
