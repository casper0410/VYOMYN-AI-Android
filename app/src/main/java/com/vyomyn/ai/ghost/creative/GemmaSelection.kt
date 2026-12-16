package com.vyomyn.ai.ghost.creative

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A revision-bound subset of native, already guarded effect proposals.
 * No model-controlled timestamps, clips, speed, paths or arbitrary effects. */
@Serializable
data class GemmaAccentKey(val us: Long, val kind: String)

@Serializable
data class GemmaSelection(
    val revision: Long,
    val evidenceSha256: String,
    val modelSha256: String,
    val joins: List<Long>,
    val accents: List<GemmaAccentKey>,
    val version: Int = 1
)

internal object GemmaContract {
    private val json = Json { ignoreUnknownKeys = false }
    private val fence = Regex("\\A```(?:json)?[ \\t]*\\r?\\n(.*?)\\r?\\n```\\z", RegexOption.DOT_MATCHES_ALL)
    data class Decision(val ids: List<Int>? = null, val rejection: String? = null)

    fun parse(raw: String, count: Int): List<Int>? = inspect(raw, count).ids

    fun inspect(raw: String, count: Int): Decision {
        if (raw.length > 4096) return Decision(rejection = "oversize-response")
        if (count !in 1..64) return Decision(rejection = "candidate-count")
        val text = raw.trim()
        val body = fence.matchEntire(text)?.groupValues?.get(1) ?: text
        val obj = try { json.parseToJsonElement(body) as? JsonObject }
            catch (_: IllegalArgumentException) { null } ?: return Decision(rejection = "invalid-json-object")
        if (obj.keys != setOf("ids")) return Decision(rejection = "unexpected-keys")
        val array = obj["ids"] as? JsonArray ?: return Decision(rejection = "ids-not-array")
        val ids = array.map { value ->
            val p = value as? JsonPrimitive ?: return Decision(rejection = "non-integer-id")
            if (p.isString) return Decision(rejection = "non-integer-id")
            p.intOrNull ?: return Decision(rejection = "non-integer-id")
        }
        if (ids.any { it !in 0 until count }) return Decision(rejection = "id-out-of-range")
        if (ids.distinct().size != ids.size) return Decision(rejection = "duplicate-id")
        return Decision(ids.sorted())
    }
}
