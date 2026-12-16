package com.vyomyn.ai.ghost.creative

import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.api.ownedAt
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.beat.BeatSync
import kotlin.math.*

/** 52.5.1 pan, the unmodified horizontal profile. Source-specific join
 * numbers and overrides cannot be transferred to a different EDL. */
internal object Direction {
    const val HALF = 36000L
    val mix = floatArrayOf(.20f,.045f,0f)
    fun width(j: Int) = round(27*cos(j*PI/6).pow(2)).toInt() or 1
    data class Join(val us: Long, val before: Long, val after: Long, val percent: Int = 100) {
        override fun toString() = "Join(us=$us, before=$before, after=$after" +
            (if (percent == 100) ")" else ", percent=$percent)")
    }
    data class Accent(val us: Long,val start: Long,val end: Long,val kind: String,val strength: Float)
    data class Pulse(val impactUs: Long, val endUs: Long, val zoomStartUs: Long, val strength: Float)
    data class Plan(val joins: List<Join>,val accents: List<Accent>, val pulses: List<Pulse> = emptyList(),
                    val scopeJoins: Set<Long> = emptySet(), val beats: List<BeatSync.Cue> = emptyList()) {
        fun bakesVisuals() = joins.isNotEmpty() || accents.isNotEmpty() || pulses.isNotEmpty()
    }

    fun plan(doc: ProjectDocument, beats: List<BeatSync.Cue> = emptyList(), allSafeJoins: Boolean = false): Plan {
        val edl = requireNotNull(doc.montagePlan)
        EditNet.verifyTimeline(doc,edl)
        val byId = edl.candidates.associateBy { it.id }
        val guards = mutableListOf<LongRange>()
        val actions = mutableListOf<Long>()
        val pulses = mutableListOf<Pulse>()
        val sniper = doc.autoConfig.mode == AutoMontageMode.SNIPER
        val impacts = (doc.sniperSync?.takeIf { it.version == 2 }?.impacts ?: doc.sniperVisualImpacts)
            .associateBy { it.eventId }
        for ((i,span) in edl.spans.withIndex()) {
            val offset = doc.videoClips[i].timelineStartUs*6-span.start
            for (id in span.eventIds) {
                val e = byId.getValue(id)
                guards.add((offset+e.protectStartTick)..(offset+e.protectEndExclusiveTick))
                val impact = impacts[id]
                if (impact != null) guards.add((offset + impact.sourceTick - impact.uncertaintyTicks)..
                    (offset + impact.sourceTick + impact.uncertaintyTicks))
                actions.add(offset + (impact?.sourceTick ?: e.firstChangedTick))
            }
        }
        fun clear(a: Long,b: Long) = guards.none { it.first <= b && it.last >= a }
        if (sniper) {
            val beatAligned = doc.sniperSync?.alignments.orEmpty()
                .filter { it.cueKind in setOf("drop", "strong") }.map { it.eventId }.toSet()
            for ((i, span) in edl.spans.withIndex()) {
                val clip = doc.videoClips[i]
                val offset = clip.timelineStartUs * 6 - span.start
                for (id in span.eventIds) {
                    val impact = impacts[id] ?: continue
                    val event = byId.getValue(id)
                    if (event.reviewRequired) continue
                    val t = (offset + impact.sourceTick) / 6
                    // Leave room between accents and before the next clip. Keep the
                    // protected action legible with a peripheral cue and no zoom.
                    if (t - (pulses.lastOrNull()?.impactUs ?: -2_000_000) < 1_400_000 ||
                        clip.timelineEndUs - t < 220_000) continue
                    val zoomStart = maxOf(t + 90_000, (offset + event.protectEndExclusiveTick + 5) / 6)
                    val zoomEnd = zoomStart + 170_000
                    val useZoom = zoomStart - t <= 420_000 && zoomEnd < clip.timelineEndUs &&
                        clear(zoomStart * 6, zoomEnd * 6)
                    pulses += Pulse(t, if (useZoom) zoomEnd else t + 125_000,
                        if (useZoom) zoomStart else Long.MAX_VALUE, if (id in beatAligned) 1f else .72f)
                }
            }
        }

        val joins = doc.videoClips.zipWithNext().mapNotNull { (a,b) ->
            val t = b.timelineStartUs*6
            val owned = edl.ownedPovRanges
            val safeWings = owned == null ||
                (owned.ownedAt(a.sourceEndUs * 6 - 1)?.let { (a.sourceEndUs + HALF) * 6 <= it.endExclusive } == true &&
                    owned.ownedAt((b.sourceStartUs - HALF) * 6)?.let { b.sourceStartUs * 6 < it.endExclusive } == true)
            if (safeWings && b.sourceStartUs-a.sourceEndUs > 2*HALF && clear(t-3400000,t+3400000))
                Join(t/6,a.sourceEndUs,b.sourceStartUs) else null
        }
        val effects = mutableListOf<Accent>()
        val n = (doc.totalDurationUs*6+50000)/100000
        fun add(kind: String,f: Long,l: Long,r: Long,s: Double) {
            val a = max(0L,f-l)*100000
            val b = min(n,f+r+1)*100000
            if (l < 0 || r < 0 || b-a < 900000 || actions.any { abs(it-f*100000)<3600000 } ||
                !clear(a,b) || effects.any { it.start*6 < b && it.end*6 > a }) return
            effects += Accent(f*100000/6,a/6,b/6,kind,s.toFloat())
        }
        if (beats.isNotEmpty()) {
            val f = round(beats.first().sec*60).toLong()
            add("open",f,24,min(48L,actions.min()/100000-f-20),1.0)
            add("close",n-43,min(26L,n-43-actions.max()/100000-30),42,1.0)
            for (beat in beats) {
                if (beat.kind != "drop") continue
                val p = beat.sec*60
                if (joins.any { abs(it.us*.00006-p)<6 })
                    add("shutter",round(p).toLong(),13,23,min(1.0,.35*beat.weight+.36))
            }
        }
        val selection = doc.gemmaSelection?.takeIf { doc.sniperSync?.version != 1 &&
            it.revision == edl.revision && it.evidenceSha256 == edl.evidenceSha256 &&
            (it.version == 1 || it.joins.isNotEmpty() || it.accents.isNotEmpty()) }
        val contextualSniper = sniper && edl.grades.isNotEmpty()
        val nativeJoins = when {
            selection != null -> joins.filter { it.us in selection.joins }
            !contextualSniper || allSafeJoins -> joins
            else -> joins.fold(mutableListOf<Join>()) { kept, join ->
                val establishedAction = pulses.any { abs(it.impactUs - join.us) in 650_000..1_850_000 }
                if (establishedAction && join.after - join.before >= 160_000 &&
                    kept.lastOrNull()?.let { join.us - it.us >= 1_500_000 } != false) kept.add(join)
                kept
            }
        }
        val edits = GemmaCreativeContract.edits(edl, doc.gemmaCreativePlan)
        val entering = doc.videoClips.withIndex().associate { it.value.timelineStartUs to it.index }
        fun scopeSupported(join: Join) = sniper && pulses.any { abs(join.us - it.impactUs) in 650_000..1_800_000 }
        val selectedJoins = if (edits.isEmpty()) nativeJoins else joins.mapNotNull { join ->
            val e = entering[join.us]?.let { edits[it] }
            when (e?.transition) {
                "hard" -> null
                "pan" -> join.copy(percent = e.transitionPercent ?: 100)
                "scope" -> if (scopeSupported(join)) join.copy(percent = e.transitionPercent ?: 100)
                    else join.takeIf { it in nativeJoins }
                else -> join.takeIf { it in nativeJoins }
            }
        }
        val scopeJoins = if (!sniper) emptySet() else selectedJoins.take(64).filter { join ->
            scopeSupported(join) && entering[join.us]?.let { edits[it]?.transition } != "pan"
        }.fold(mutableSetOf<Long>()) { result, join ->
            if (result.lastOrNull()?.let { join.us - it >= 3_000_000 } != false) result.add(join.us)
            result
        }
        return Plan(selectedJoins,
            effects.sortedBy { it.us }.filter { selection == null || (sniper && selection.version == 2) ||
                GemmaAccentKey(it.us, it.kind) in selection.accents },
            pulses, scopeJoins, beats)

    }
}
