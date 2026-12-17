package com.vyomyn.ai.ghost.edit

import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.PovRange
import kotlinx.serialization.Serializable

@Serializable
data class MontageSpan(val start: Long, val endExclusive: Long, val eventIds: List<String>)

@Serializable
data class MontagePlan(
    val assetId: String, val sourceSha256: String, val evidenceSha256: String,
    val modelSha256: String, val sourceEnd: Long, val revision: Long,
    val candidates: List<CounterChange>, val spans: List<MontageSpan>,
    val policy: String = "editnet/52.4.2", val clockHz: Int = 6_000_000,
    val ownedPovRanges: List<PovRange>? = null,
    val scanReview: ScanReviewDecision? = null,
    val grades: List<ColorGradeSettings> = emptyList()
)

