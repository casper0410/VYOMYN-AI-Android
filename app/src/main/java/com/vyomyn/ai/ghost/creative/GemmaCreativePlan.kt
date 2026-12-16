package com.vyomyn.ai.ghost.creative

import com.vyomyn.ai.ghost.api.CreativeSample
import com.vyomyn.ai.ghost.api.ownedAt
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.edit.ReplayCreative
import com.vyomyn.ai.ghost.sniper.SniperImpact
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class GemmaRamp(val offsetMs: Int, val durationMs: Int, val ratePercent: Int)

@Serializable
data class GemmaClipEdit(
    val clip: Int,
    val headMs: Int? = null,
    val tailMs: Int? = null,
    val beatMs: Int? = null,
    val ramp: GemmaRamp? = null,
    val transition: String? = null,
    val transitionPercent: Int? = null,
    val gradePercent: Int? = null
)

@Serializable
data class GemmaCreativePlan(
    val revision: Long,
    val sourceSha256: String,
    val evidenceSha256: String,
    val modelSha256: String,
    val edits: List<GemmaClipEdit>,
    val version: Int = 1
)

internal object GemmaCreativeContract {
    const val MAX_CLIPS = 3
    private const val MAX_TEXT = 4096
    private val json = Json { ignoreUnknownKeys = false }
    private val fence = Regex("\\A```(?:json)?[ \\t]*\\r?\\n(.*?)\\r?\\n```\\z", RegexOption.DOT_MATCHES_ALL)

    /** Inspect keys and primitive types before decoding. JSON null and numeric strings are invalid. */
    fun parse(raw: String, offered: Set<Int>): List<GemmaClipEdit>? {
        if (raw.length > MAX_TEXT) return null
        return runCatching {
            val text = raw.trim()
            val root = json.parseToJsonElement(fence.matchEntire(text)?.groupValues?.get(1) ?: text).jsonObject
            require(root.keys == setOf("edits"))
            val edits = root.getValue("edits").jsonArray.map {
                val obj = it.jsonObject
                require("clip" in obj && obj.size > 1)
                for ((key, value) in obj) when (key) {
                    "ramp" -> {
                        val ramp = value.jsonObject
                        require(ramp.keys == setOf("offsetMs", "durationMs", "ratePercent"))
                        require(ramp.values.all { v -> !v.jsonPrimitive.isString && v.jsonPrimitive.intOrNull != null })
                    }
                    "transition" -> require(value.jsonPrimitive.isString)
                    else -> require(!value.jsonPrimitive.isString && value.jsonPrimitive.intOrNull != null)
                }
                json.decodeFromJsonElement<GemmaClipEdit>(it)
            }
            require(edits.all { it.clip in offered })
            validate(edits)
            edits.sortedBy { it.clip }
        }.getOrNull()
    }

    private fun validate(edits: List<GemmaClipEdit>) {
        require(edits.size <= MAX_CLIPS && edits.map { it.clip }.distinct().size == edits.size)
        for (e in edits) {
            require(e.clip >= 0)
            require(e.headMs == null || e.headMs in -180..180)
            require(e.tailMs == null || e.tailMs in -180..180)
            require(e.beatMs == null || e.beatMs in 0..720_000)
            require(e.transition == null || e.transition in setOf("hard", "pan", "scope"))
            require(e.transitionPercent == null || (e.transition in setOf("pan", "scope") && e.transitionPercent in 35..100))
            require(e.gradePercent == null || e.gradePercent in 0..100)
            e.ramp?.let { r ->
                require(r.offsetMs in -1600..1100 && r.durationMs in 384..720 && r.ratePercent in 77..94)
            }
        }
    }

    fun bound(plan: MontagePlan, proposals: List<GemmaClipEdit>) =
        GemmaCreativePlan(plan.revision, plan.sourceSha256, plan.evidenceSha256, GemmaDirector.MODEL_SHA, proposals)

    fun edits(plan: MontagePlan, creative: GemmaCreativePlan?): Map<Int, GemmaClipEdit> {
        if (creative == null) return emptyMap()
        require(creative.version == 1 && creative.revision == plan.revision &&
            creative.sourceSha256 == plan.sourceSha256 && creative.evidenceSha256 == plan.evidenceSha256 &&
            creative.modelSha256 == GemmaDirector.MODEL_SHA) { "Gemma plan belongs to a different source or revision." }
        validate(creative.edits)
        require(creative.edits.all { it.clip in plan.spans.indices })
        return creative.edits.associateBy { it.clip }
    }

    /** Align only to real source frames and preserve the complete verified hull. Fixed span
     * membership keeps continuous multikills together. A rejected edge retains the native clip. */
    fun apply(plan: MontagePlan, creative: GemmaCreativePlan?, pts: LongArray,
              impacts: List<SniperImpact>, observations: List<CreativeSample>): MontagePlan {
        val edits = edits(plan, creative)
        if (edits.isEmpty()) return plan
        val events = plan.candidates.associateBy { it.id }
        val shots = impacts.associateBy { it.eventId }
        val spans = plan.spans.toMutableList()
        fun nearestTick(target: Long): Long {
            val i = pts.binarySearch(target)
            if (i >= 0) return pts[i]
            val right = (-i - 1).coerceAtMost(pts.lastIndex)
            val left = (right - 1).coerceAtLeast(0)
            return if (target - pts[left] <= pts[right] - target) pts[left] else pts[right]
        }
        for ((i, e) in edits.toSortedMap()) {
            val s = plan.spans[i]
            if (e.headMs == null && e.tailMs == null) continue
            val start = nearestTick(s.start + (e.headMs ?: 0) * 6_000L)
            val end = nearestTick(s.endExclusive + (e.tailMs ?: 0) * 6_000L)
            if (kotlin.math.abs(start - s.start) > 1_080_000L || kotlin.math.abs(end - s.endExclusive) > 1_080_000L ||
                start < (spans.getOrNull(i - 1)?.endExclusive ?: 0L) ||
                end > (plan.spans.getOrNull(i + 1)?.start ?: plan.sourceEnd) ||
                end - start < 600_000L) continue
            if (plan.ownedPovRanges != null && plan.ownedPovRanges.ownedAt(start)?.let { end <= it.endExclusive } != true)
                continue
            if (listOf(s.start to start, s.endExclusive to end).any { (a, b) ->
                    a != b && ReplayCreative.inRange(observations, minOf(a, b), maxOf(a, b) + 1).any { it.sceneChange }
                }) continue
            if (s.eventIds.any { id ->
                    val event = events.getValue(id)
                    val shot = shots[id]
                    start > event.protectStartTick || end < minOf(plan.sourceEnd, event.protectEndExclusiveTick) ||
                        (shot != null && (start > minOf(shot.sourceTick - shot.uncertaintyTicks, shot.beatTick) ||
                            end <= maxOf(shot.sourceTick + shot.uncertaintyTicks, shot.beatTick)))
                }) continue
            spans[i] = s.copy(start = start, endExclusive = end)
        }
        val grades = plan.grades.mapIndexed { i, g ->
            val amount = edits[i]?.gradePercent?.div(100f) ?: return@mapIndexed g
            // Adjust only the measured native correction. Scaling all channels together
            // retains its shadow intercept compensation and highlight protection.
            g.copy(brightness = g.brightness * amount, exposure = g.exposure * amount,
                contrast = g.contrast * amount, saturation = g.saturation * amount,
                temperature = g.temperature * amount, tint = g.tint * amount,
                highlights = g.highlights * amount, shadows = g.shadows * amount)
        }
        return plan.copy(spans = spans, grades = grades)
    }
}
