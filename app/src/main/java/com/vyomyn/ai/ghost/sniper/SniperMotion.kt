package com.vyomyn.ai.ghost.sniper

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ProjectDocument
import kotlin.math.abs

/** One optional, duration-neutral ramp per qualified shot sequence. All changed
 * rates are outside shot uncertainty, counter brackets, and transition wings. */
internal object SniperMotion {
    private const val STEP_US = 48_000L
    private val slow = floatArrayOf(.97f, .92f, .85f, .81f, .85f, .92f, .97f)
    private val rates = slow + slow.map { (1.0 / (2.0 - 1.0 / it)).toFloat() }.toFloatArray()
    val durationUs: Long get() = STEP_US * rates.size

    data class Ramp(val clipStartUs: Long, val startOffsetUs: Long) {
        val endOffsetUs: Long get() = startOffsetUs + durationUs
        val outputStartUs: Long get() = clipStartUs + startOffsetUs

        fun rateAt(sourceOffsetUs: Long): Float = if (sourceOffsetUs in startOffsetUs until endOffsetUs)
            rates[((sourceOffsetUs - startOffsetUs) / STEP_US).toInt()] else 1f

        fun nextChangeAfter(sourceOffsetUs: Long): Long? = when {
            sourceOffsetUs < startOffsetUs -> startOffsetUs
            sourceOffsetUs >= endOffsetUs -> null
            else -> startOffsetUs + ((sourceOffsetUs - startOffsetUs) / STEP_US + 1) * STEP_US
        }

        fun sourceTime(outputUs: Double): Double {
            if (outputUs < outputStartUs || outputUs >= outputStartUs + durationUs) return outputUs
            var remaining = outputUs - outputStartUs
            for ((i, rate) in rates.withIndex()) {
                val length = STEP_US / rate.toDouble()
                if (remaining < length) return outputStartUs + i * STEP_US + remaining * rate
                remaining -= length
            }
            return outputStartUs + durationUs.toDouble()
        }
    }

    fun ramps(doc: ProjectDocument): Map<String, Ramp> {
        if (doc.autoConfig.mode != AutoMontageMode.SNIPER || doc.montagePlan?.revision != doc.revision ||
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
                    val start = maxOf((event.protectEndExclusiveTick + 5) / 6,
                        (impact.sourceTick + impact.uncertaintyTicks + 5) / 6) + 120_000L
                    val end = start + durationUs
                    val globalStart = clip.timelineStartUs + start - clip.sourceStartUs
                    if (globalStart - lastRamp < 2_500_000L ||
                        end + 180_000L > clip.sourceEndUs ||
                        start - impact.sourceTick / 6 > 1_000_000L) continue
                    if (protected.any {
                            val shot = impacts[it.id]
                            val lower = minOf(it.protectStartTick, shot?.let { s -> s.sourceTick - s.uncertaintyTicks }
                                ?: it.protectStartTick)
                            val upper = maxOf(it.protectEndExclusiveTick, shot?.let { s -> s.sourceTick + s.uncertaintyTicks }
                                ?: it.protectEndExclusiveTick)
                            (start - 100_000) * 6 < upper && lower < (end + 100_000) * 6
                        }) continue
                    val offset = start - clip.sourceStartUs
                    if (offset < 180_000L) continue
                    // Verify the rate representation stays neutral before allowing it
                    // to share an already bound soundtrack and protected timeline.
                    if (abs(rates.sumOf { STEP_US / it.toDouble() } - durationUs) > 1.0) continue
                    put(clip.id, Ramp(clip.timelineStartUs, offset))
                    lastRamp = globalStart
                    break
                }
            }
        }
    }
}
