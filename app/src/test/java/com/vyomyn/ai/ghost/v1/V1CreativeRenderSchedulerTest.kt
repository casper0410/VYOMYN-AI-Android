package com.vyomyn.ai.ghost.v1

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Host-only orchestration tests with controlled RGB samples, not codec evidence. */
class V1CreativeRenderSchedulerTest {
    @Test fun insufficientCandidateFallsBackAndFailedCommitDoesNotCount() = runBlocking {
        val dir=Files.createTempDirectory("creative-scheduler").toFile()
        try {
            val store=CreativeHistoryStore({ dir })
            val scheduler=V1CreativeRenderScheduler(store)
            val plan=V1EditPlanner.reference(listOf(V1KillAnchor("a",18_000_000),
                V1KillAnchor("b",72_000_000)),96_000_000,V1MatchMode.SND)
            val schedule=V1FrameSchedule(LongArray(1600){ it*10_000L },plan.spans,16_000_000)
            val protection=plan.groups.flatMap { g -> g.killFrames.map { it-10..it+10 } }
            val motion=plan.groups.flatMap { g -> (g.startFrame+30..g.startFrame+41).map {
                V1MotionEvidence(it,g.id,5.0,0.0,.7)
            }}
            val hash="b".repeat(64)
            repeat(3) { i -> store.append(CreativeHistoryEntry("old-$i","p",i+1L,"elt/1","base",CreativeLane.ESTABLISHED,i.toLong())) }
            val op=V1CreativeRenderScheduler.Operation("new","p",4,"elt/1",4)
            var renders=0
            val render: suspend (V1CreativeDecision,V1CreativeDecision)->V1CreativeRenderScheduler.Rendered={ base,selected ->
                renders++
                val a=base.blur.associateBy { it.frame }; val b=selected.blur.associateBy { it.frame }
                val diff=(a.keys+b.keys).filter { a[it]!=b[it] }.toSet()
                val proof=V1RenderedVariationVerifier(op.operationId,hash,plan,schedule,protection,diff,false)
                proof.validateBlurPair(base.blur,selected.blur)
                schedule.frames().forEach { frame ->
                    proof.observe(frame,frame,byteArrayOf(100,100,100),byteArrayOf(100,100,100))
                }
                V1CreativeRenderScheduler.Rendered(File(dir,"stage-$renders").apply { writeText("controlled host fixture") },proof.finish())
            }
            var commits=0
            val result=scheduler.execute(op,hash,plan,motion,true,render) { file,entry ->
                commits++
                assertEquals(CreativeLane.ESTABLISHED,entry.lane)
                assertTrue(file.exists())
                assertNull(store.findOperation(op.operationId))
            }
            assertEquals(2,renders)
            assertEquals(1,commits)
            assertFalse(File(dir,"stage-1").exists())
            assertEquals(CreativeLane.VARIATION,result.requested)
            assertEquals(CreativeLane.ESTABLISHED,result.entry.lane)
            assertEquals(0,store.recent("elt/1",100).count { it.lane==CreativeLane.VARIATION })
            val retry=scheduler.execute(op,hash,plan,motion,true,{ _,_ -> error("retry rendered") }) { _,_ -> error("retry committed") }
            assertTrue(retry.replayed)
            val failedOp=op.copy(operationId="failed",revision=5)
            var publishCalled=false
            val failed=runCatching {
                scheduler.execute(failedOp,hash,plan,motion,true,{ base,selected ->
                    val a=base.blur.associateBy { it.frame }; val b=selected.blur.associateBy { it.frame }
                    val diff=(a.keys+b.keys).filter { a[it]!=b[it] }.toSet()
                    val proof=V1RenderedVariationVerifier(failedOp.operationId,hash,plan,schedule,protection,diff,false)
                    proof.validateBlurPair(base.blur,selected.blur)
                    schedule.frames().forEach { frame ->
                        val pixel=byteArrayOf(100,100,100)
                        proof.observe(frame,frame,pixel,if(frame.index in diff) byteArrayOf(120,100,100) else pixel)
                    }
                    V1CreativeRenderScheduler.Rendered(File(dir,"failed-stage").apply { writeText("fixture") },proof.finish())
                }) { _,_ -> publishCalled=true; error("Publication failed") }
            }
            assertTrue(failed.isFailure)
            assertTrue(publishCalled)
            assertNull(store.findOperation(failedOp.operationId))
            assertEquals(4,store.recent("elt/1",100).size)
        } finally { dir.deleteRecursively() }
    }
}
