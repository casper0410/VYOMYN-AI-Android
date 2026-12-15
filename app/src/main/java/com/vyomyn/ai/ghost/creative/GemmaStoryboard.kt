package com.vyomyn.ai.ghost.creative

import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.edit.ReplayCreative
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class StoryFrame(val clip: Int, val ptsUs: Long, val role: String)
internal data class StoryImage(val frame: StoryFrame, val jpeg: ByteArray)

internal object GemmaStoryboard {
    const val MAX_IMAGES = 9

    fun frames(doc: ProjectDocument, ptsUs: LongArray): List<StoryFrame> {
        val plan = requireNotNull(doc.montagePlan)
        val events = plan.candidates.associateBy { it.id }
        val impacts = doc.sniperVisualImpacts.associateBy { it.eventId }
        val primary = plan.spans.indexOfFirst { s -> s.eventIds.any { it in impacts } }.coerceAtLeast(0)
        val clips = listOf(primary, (primary + 1).takeIf { it < plan.spans.size } ?: primary - 1).distinct()
            .filter { it in plan.spans.indices }.sorted()
        return clips.flatMap { index ->
            val span = plan.spans[index]
            val event = events.getValue(span.eventIds.firstOrNull { it in impacts } ?: span.eventIds.first())
            val impact = impacts[event.id]
            val marker = (impact?.sourceTick ?: event.firstChangedTick) / 6
            val shot = (impact?.beatTick ?: event.firstChangedTick) / 6
            val changed = event.firstChangedTick / 6
            val proposed = if (index == primary) listOf(
                (shot - 1_100_000) to "buildup sample",
                (shot - 260_000) to "pre-shot sample, inspect for scope-in",
                shot to if (impact?.acousticTick != null) "near verified acoustic shot" else "near gameplay anchor",
                marker to if (impact != null) "verified visual impact frame" else "counter-anchor frame",
                changed to "counter confirmation",
                (changed + 220_000) to "aftermath, inspect for scope-out",
                (changed + 720_000) to "subsequent movement sample"
            ) else listOf(
                (span.start / 6 + 80_000) to "adjacent scene entry",
                (span.endExclusive / 6 - 80_000) to "adjacent scene exit"
            )
            proposed.mapNotNull { (wantedUs, role) ->
                if (wantedUs * 6 !in span.start until span.endExclusive) return@mapNotNull null
                val i = ptsUs.binarySearch(wantedUs).let { if (it < 0) -it - 1 else it }
                ptsUs.getOrNull(i)?.takeIf { it * 6 in span.start until span.endExclusive }
                    ?.let { StoryFrame(index, it, role) }
            }.distinctBy { it.ptsUs }.sortedBy { it.ptsUs }
        }
    }

    fun prompt(doc: ProjectDocument, evidence: ReplayEvidence, direction: Direction.Plan,
               images: List<StoryImage>): String {
        val plan = requireNotNull(doc.montagePlan)
        fun percent(f: Float) = (f * 100).roundToInt()
        return buildString {
            appendLine("Edit this game replay as a competitive montage. Use visual observations and the clocks below.")
            appendLine("Shots and counter events are fixed. A frame near a shot may not show the gun firing. Keep passage clean when unsure.")
            appendLine("Return only JSON {\"edits\":[]}. Each edit has integer clip and any of:")
            appendLine("headMs/tailMs signed deltas to source edges (-180..180); beatMs one listed montage beat (only for verified shots);")
            appendLine("ramp {offsetMs,durationMs,ratePercent} relative to the verified shot, offset -1600..1100, duration 384..720, rate 77..94;")
            appendLine("transition hard/pan/scope into that clip, optional transitionPercent 35..100; gradePercent 0..100 of measured scene correction.")
            appendLine("Use only the shown clip indices. Favor clean cuts and keep scope, protected action and HUD legible.")
            val scenes = images.map { it.frame.clip }.distinct()
            for (i in scenes) {
                val span = plan.spans[i]
                val clip = doc.videoClips[i]
                val local = ReplayCreative.inRange(evidence.creativeSamples, span.start, span.endExclusive)
                val shots = doc.sniperVisualImpacts.filter { it.eventId in span.eventIds }
                appendLine("clip $i source ${span.start/6000}..${span.endExclusive/6000} ms; output ${clip.timelineStartUs/1000}..${clip.timelineEndUs/1000} ms; protected count ${span.eventIds.size}.")
                if (local.isNotEmpty()) {
                    appendLine("samples ${local.size}; mean motion ${percent(local.map { it.movement }.average().toFloat())}%; dark/mid/light " +
                        listOf(local.map { it.dark }, local.map { it.mid }, local.map { it.light }).joinToString("/") { percent(it.average().toFloat()).toString() } +
                        "; saturation ${percent(local.map { it.saturation }.average().toFloat())}%; scene changes ${local.count { it.sceneChange }}.")
                }
                for (shot in shots.take(3)) {
                    val us = clip.timelineStartUs + (shot.beatTick - span.start) / 6
                    val nearby = direction.beats.asSequence().filter { abs(it.sec * 1_000_000 - us) <= 250_000 }
                        .take(4).joinToString { "${(it.sec*1000).roundToInt()}ms ${it.kind} strength ${(it.weight * 100).roundToInt()}" }
                    appendLine("Verified shot source ${shot.beatTick/6000} ms, output ${us/1000} ms, uncertainty ${shot.beatUncertainty/6000} ms; nearby beats [$nearby].")
                }
                appendLine("Pan guarded: ${direction.joins.any { it.us == clip.timelineStartUs }}; scope guarded: ${clip.timelineStartUs in direction.scopeJoins}; native scene grade available: ${plan.grades.isNotEmpty()}.")
            }
            appendLine("Images follow with exact source presentation times and sampling descriptions.")
        }
    }
}
