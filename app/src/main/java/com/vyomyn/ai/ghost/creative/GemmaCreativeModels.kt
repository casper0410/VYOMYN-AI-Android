package com.vyomyn.ai.ghost.creative

import kotlinx.serialization.Serializable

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

