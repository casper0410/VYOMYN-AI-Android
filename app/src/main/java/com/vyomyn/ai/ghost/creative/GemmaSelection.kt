package com.vyomyn.ai.ghost.creative

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
    val accents: List<GemmaAccentKey>
)

internal object GemmaContract {
    @Serializable private data class Answer(val ids: List<Int>)
    private val json = Json { ignoreUnknownKeys = false }
    fun parse(raw: String, count: Int): List<Int>? {
        if (raw.length > 4096 || count !in 1..64) return null
        val ids = try { json.decodeFromString<Answer>(raw.trim()).ids }
            catch (_: IllegalArgumentException) { return null }
        if (ids.size > count || ids.distinct().size != ids.size ||
            ids.any { it !in 0 until count }) return null
        return ids.sorted()
    }
}
