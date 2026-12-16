package com.vyomyn.ai.ghost.edit

import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.VideoClip
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.api.ownedAt

/** Ephemeral source audition only. Never assign this document to a project or export. */
internal object ReviewSegment {
    fun source(doc: ProjectDocument, event: CounterChange): ProjectDocument {
        val plan = requireNotNull(doc.montagePlan)
        EditNet.verifyTimeline(doc,plan)
        require(event.reviewRequired && event in plan.candidates)
        return source(doc, plan.assetId, plan.sourceEnd / 6, event, plan.ownedPovRanges)
    }

    fun source(doc: ProjectDocument, assetId: String, durationUs: Long, event: CounterChange,
               owned: List<PovRange>?): ProjectDocument {
        val range = owned?.ownedAt(event.firstChangedTick)
        require(owned == null || range != null)
        val start = maxOf(range?.start?.div(6) ?: 0L, event.protectStartTick / 6 - 2_000_000L)
        val end = minOf(range?.endExclusive?.div(6) ?: durationUs, (event.protectEndExclusiveTick + 5) / 6 + 2_000_000L)
        val clip = VideoClip(id = "source-review", assetId = assetId, timelineStartUs = 0L,
            sourceStartUs = start, sourceEndUs = end)
        return doc.copy(videoClips = listOf(clip), audioClips = emptyList(), montagePlan = null,
            sniperSync = null, gemmaSelection = null, sniperMusicPeaks = null, sniperVisualImpacts = emptyList())
    }

    fun key(plan: MontagePlan, event: CounterChange): String {
        require(event in plan.candidates && event.reviewRequired)
        return plan.evidenceSha256 + "/" + event.id
    }
}
