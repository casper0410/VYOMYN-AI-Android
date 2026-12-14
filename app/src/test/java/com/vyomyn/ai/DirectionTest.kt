package com.vyomyn.ai

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.edit.*
import com.vyomyn.ai.ghost.creative.Direction
import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.api.CounterChange
import org.junit.Assert.*
import org.junit.Test

class DirectionTest {
    @Test fun guardedPanAndMusic() {
        val h = EditNet.H
        val asset = MediaAssetRef(uriString="content://clip",displayName="test",kind=MediaAssetKind.VIDEO)
        val draft = ProjectDocument(name="test",assets=listOf(asset))
        fun build(last: Long,gap: Long): ProjectDocument {
            val events = listOf(4*h,10*h+gap).mapIndexed { i,t ->
                val end = if(i==0) last else t+6
                CounterChange("e$i",i,i+1,t-h/4,t,end,2,if(i==1)"gap_review" else "kill_candidate",i==1,t-h/4-6,end+6)
            }
            val spans = listOf(MontageSpan(0,6*h,listOf("e0")),MontageSpan(6*h+gap,12*h+gap,listOf("e1")))
            return EditNet.assemble(draft,MontagePlan(asset.id,"a".repeat(64),"b".repeat(64),EditNet.MODEL,
                12*h+gap,2,events,spans))
        }
        val doc = build(4*h+6,h)
        val cues = listOf(BeatSync.Cue(.25,"beat",1.0,1),BeatSync.Cue(6.0,"drop",1.0,1))
        val plan = Direction.plan(doc,cues)
        assertEquals(6000000L,plan.joins.single().us)
        assertEquals(listOf("open","shutter","close"),plan.accents.map { it.kind })
        assertTrue(Direction.plan(build(6*h-12,h),cues).joins.isEmpty())
        assertTrue(Direction.plan(build(4*h+6,6000),cues).joins.isEmpty())
        assertEquals(listOf(27,21,7),(0..2).map { Direction.width(it) })
        assertTrue(doc.montagePlan!!.candidates.last().reviewRequired)
        assertThrows(IllegalArgumentException::class.java) { Direction.plan(doc.copy(revision=3)) }
    }
}
