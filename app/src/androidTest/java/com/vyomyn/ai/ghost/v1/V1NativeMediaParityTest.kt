package com.vyomyn.ai.ghost.v1

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.PovRange
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic-only qualification of the actual V1 native media writers, not the scanner or UI. */
@RunWith(AndroidJUnit4::class)
class V1NativeMediaParityTest {
    @Test fun renderVfrFlashAndTone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = File(context.cacheDir, "ghost-parity-native")
        directory.deleteRecursively()
        check(directory.mkdirs())
        val sourceFile = File(directory, "source.mp4")
        instrumentation.context.assets.open("ghost-parity/ghost-v1-120fps-vfr.mp4").use { input ->
            sourceFile.outputStream().use { output -> input.copyTo(output) }
        }
        val spec = instrumentation.context.assets.open("ghost-parity/ghost-v1-qualification.json").bufferedReader().use {
            kotlinx.serialization.json.Json.decodeFromString<V1QualificationInput>(it.readText())
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(spec.sourceSha256, digest)
        val extractor = MediaExtractor()
        val points = mutableListOf<Long>()
        val durationUs: Long
        try {
            extractor.setDataSource(sourceFile.absolutePath)
            val track = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            durationUs = extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
            extractor.selectTrack(track)
            while (extractor.sampleTrackIndex >= 0) {
                points.add(extractor.sampleTime)
                extractor.advance()
            }
        } finally { extractor.release() }
        val pts = points.sorted().toLongArray()
        assertTrue(pts.size > 500)
        assertEquals(0L, pts.first())
        assertTrue((1 until pts.size).map { pts[it] - pts[it-1] }.toSet().size > 1)
        // The synthetic source is wholly owned. Use Android's actual native presentation boundaries;
        // the independent flash/tone timestamp is still verified by the host checker after export.
        val marker = pts.indices.minBy { abs(pts[it] - 2_350_000L) }
        assertTrue(abs(pts[marker] - 2_350_000L) <= 2L)
        val anchor = V1KillAnchor("synthetic-flash-and-tone", pts[marker] * 6L,
            pts[marker-1] * 6L, pts[marker+11] * 6L)
        val plan = V1EditPlanner.native(listOf(anchor), pts, durationUs, V1MatchMode.SND,
            listOf(PovRange(pts.first()*6L, pts.last()*6L)))
        val pin = V1FramePin(plan.groups.single().killFrames.single(), pts[marker], 0)
        val schedule = V1FrameSchedule(pts, plan.spans, durationUs, pins = listOf(pin))
        val asset = MediaAssetRef(uriString = Uri.fromFile(sourceFile).toString(),
            managedCopyPath = sourceFile.absolutePath, displayName = "Synthetic VFR",
            kind = MediaAssetKind.VIDEO, durationUs = durationUs, hasAudio = true)
        val source = V1Source(asset, digest, 320, 180)
        val game = File(directory, "game.f32")
        val mixed = File(directory, "mixed.f32")
        val aac = File(directory, "audio.m4a")
        val video = File(directory, "video.mp4")
        val target = File(directory, "result.mp4")
        val check = {}
        V1AudioWriter.gameplay(context, asset, plan, game, check)
        V1FloatPcm(game).use { assertEquals(plan.audioFrames, it.frames) }
        V1AudioNet.mix(game, null, plan.audioFrames, mixed, check)
        V1AudioWriter.encodeQualified(context, mixed, aac, check)
        val written = V1CfrVideoWriter.write(context, source, schedule, video, "video/avc", 2_000_000, check) { _, _ -> }
        assertEquals(plan.frames, written.frames)
        V1AudioWriter.mux(video, aac, target, plan, check)
        assertTrue(V1AudioWriter.measure(context, target, check) <= V1TruePeak.LIMIT)
        assertTrue(target.length() > 0)
        // An opt-in native GPU probe, separate from the clean synchronization output.
        val graded = File(directory, "graded.mp4")
        val visual = V1CfrVideoWriter.writeVisualProbe(context, source, schedule, graded, "video/avc", 2_000_000, check) { _, _ -> }
        assertEquals(plan.frames, visual.frames)
        assertTrue(graded.length() > 0)
        // T13 is qualified on the same independently known synthetic timeline.
        // This synthetic bracket covers the anchor's source protection with spare margin.
        val killFrame = plan.groups.single().killFrames.single()
        val fade = requireNotNull(V1T13.eligible(plan.frames, listOf(killFrame),
            listOf(maxOf(0L, killFrame - 27)..(killFrame + 27))))
        val comparison = V1RenderedVariationVerifier("synthetic-fade-only", digest, plan, schedule,
            listOf(maxOf(0L, killFrame - 27)..(killFrame + 27)), emptySet(), true)
        val faded = File(directory, "faded.mp4")
        val fadeWrite = V1CfrVideoWriter.writeFadeProbe(context, source, schedule, faded,
            "video/avc", 2_000_000, fade, check, comparison) { _, _ -> }
        assertEquals(plan.frames, fadeWrite.frames)
        assertTrue(faded.length() > 0)
        val measured = comparison.finish()
        assertEquals(plan.frames, measured.comparedFrames)
        assertTrue(measured.changedFrames in 1L..17L)
        assertTrue(measured.actualEndingDifference)
        assertFalse("Fade-only cannot earn variation credit", measured.qualifies)
        Log.i("GhostVariation", "paired=${measured.comparedFrames} changed=${measured.changedFrames} eligible=${measured.qualifies}")
        // Separate two-group synthetic plan; anchors and owned boundaries are source PTS.
        fun nearest(us: Long) = pts.minBy { abs(it-us) }
        val twoAnchors = listOf(V1KillAnchor("pair-a",nearest(1_300_000)*6),
            V1KillAnchor("pair-b",nearest(4_000_000)*6))
        val twoPlan = V1EditPlanner.native(twoAnchors,pts,durationUs,V1MatchMode.HP,
            listOf(PovRange(pts.first()*6,nearest(2_000_000)*6),
                PovRange(nearest(2_600_000)*6,pts.last()*6)))
        assertEquals(2,twoPlan.groups.size)
        val twoPins = twoPlan.groups.mapIndexed { i,g ->
            V1FramePin(g.killFrames.single(),twoAnchors[i].tick/6,i)
        }
        val twoSchedule = V1FrameSchedule(pts,twoPlan.spans,durationUs,pins=twoPins)
        val rows = twoPlan.groups.flatMap { g ->
            (g.startFrame+28..g.startFrame+39).map { V1MotionEvidence(it,g.id,5.0,4.0,.7) }
        }
        val previous = (1L..3L).map {
            CreativeHistoryEntry("old-$it","synthetic",it,"elt/1","old-$it",CreativeLane.ESTABLISHED,it)
        }
        val established = V1Creative.choose(twoPlan,rows,emptyList(),true,false)
        val candidate = V1Creative.choose(twoPlan,rows,previous,true,false)
        assertEquals(CreativeLane.ESTABLISHED,established.actual)
        assertEquals(CreativeLane.VARIATION,candidate.actual)
        assertEquals(24,candidate.blur.size)
        val protection = twoPlan.groups.flatMap { g -> g.killFrames.map { it-27..it+27 } }
        val pairComparison = V1RenderedVariationVerifier("synthetic-pair",digest,twoPlan,twoSchedule,
            protection,candidate.blur.map { it.frame }.toSet(),false)
        val paired = File(directory,"paired-blur.mp4")
        val pairWrite = V1CfrVideoWriter.writeBlurPairProbe(context,source,twoSchedule,paired,"video/avc",
            2_000_000,established.blur,candidate.blur,pairComparison,check) { _,_ -> }
        assertEquals(twoPlan.frames,pairWrite.frames)
        val pairProof = pairComparison.finish()
        assertTrue("Native paired render must actually qualify",pairProof.qualifies)
        assertEquals(24L,pairProof.changedFrames)
        assertEquals(twoPlan.groups.map { it.id }.toSet(),pairProof.changedGroups)
        assertFalse(pairProof.actualEndingDifference)
        // Exercise the actual measured proof with a local synthetic committed-operation record.
        kotlinx.coroutines.runBlocking {
            val entry = CreativeHistoryEntry("synthetic-pair","synthetic",4,"elt/1","paired",
                CreativeLane.VARIATION,4)
            val dir = File(directory,"synthetic-history")
            val store = CreativeHistoryStore({ dir })
            assertTrue(store.appendRenderedVariation(entry,pairProof))
            val reopened = CreativeHistoryStore({ dir })
            assertFalse(reopened.appendRenderedVariation(entry,pairProof))
            assertEquals(listOf(entry),reopened.recent("elt/1",100))
        }
        Log.i("GhostVariation","paired-blur frames=${pairProof.comparedFrames} changed=${pairProof.changedFrames} groups=${pairProof.changedGroups} eligible=${pairProof.qualifies}")
        // Ten separate real codec/GPU executions on the synthetic fixture, not ten
        // copies of a single proof. Reopen persisted history for each operation.
        kotlinx.coroutines.runBlocking {
            val historyDir=File(directory,"ratio-history")
            val report=File(directory,"ratio.csv")
            report.writeText("operation,requested,actual,changed,frames\n")
            for (i in 1..10) {
                val op=V1CreativeRenderScheduler.Operation("ratio-$i","synthetic-ratio",i.toLong(),"elt/1",i.toLong())
                val store=CreativeHistoryStore({ historyDir })
                val scheduler=V1CreativeRenderScheduler(store)
                val committed=File(directory,"ratio-$i.mp4")
                val outcome=scheduler.execute(op,digest,twoPlan,rows,true,
                    render={ base,selected ->
                        val a=base.blur.associateBy { it.frame }
                        val b=selected.blur.associateBy { it.frame }
                        val differences=(a.keys+b.keys).filter { a[it]!=b[it] }.toSet()
                        val verifier=V1RenderedVariationVerifier(op.operationId,digest,twoPlan,twoSchedule,
                            protection,differences,false)
                        val staging=File(directory,"ratio-$i.pending.mp4")
                        val result=V1CfrVideoWriter.writeBlurPairProbe(context,source,twoSchedule,staging,"video/avc",
                            2_000_000,base.blur,selected.blur,verifier,check) { _,_ -> }
                        assertEquals(twoPlan.frames,result.frames)
                        V1CreativeRenderScheduler.Rendered(staging,verifier.finish())
                    },
                    commit={ file,entry ->
                        assertFalse(committed.exists())
                        assertEquals(op.operationId,entry.operationId)
                        java.nio.file.Files.move(file.toPath(),committed.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                        assertTrue(committed.length()>0)
                    })
                val expected=if(i in listOf(4,7,10)) CreativeLane.VARIATION else CreativeLane.ESTABLISHED
                assertEquals(expected,outcome.entry.lane)
                assertEquals(expected,outcome.requested)
                assertEquals(if(expected==CreativeLane.VARIATION) 24L else 0L,outcome.changedFrames!!)
                report.appendText("$i,${outcome.requested},${outcome.entry.lane},${outcome.changedFrames},${twoPlan.frames}\n")
                val retry=V1CreativeRenderScheduler(CreativeHistoryStore({ historyDir })).execute(
                    op,digest,twoPlan,rows,true,render={ _,_ -> error("Retry re-rendered") },
                    commit={ _,_ -> error("Retry republished") })
                assertTrue(retry.replayed)
                assertEquals(outcome.entry,retry.entry)
            }
            val persisted=CreativeHistoryStore({ historyDir }).recent("elt/1",100)
            assertEquals(10,persisted.size)
            assertEquals(7,persisted.count { it.lane==CreativeLane.ESTABLISHED })
            assertEquals(3,persisted.count { it.lane==CreativeLane.VARIATION })
            Log.i("GhostVariation","persisted native synthetic ratio: established=7 variation=3")
        }
        Log.i("GhostParity", "Native media completed: decoder=${written.decoder}, encoder=${written.encoder}, frames=${written.frames}, PCM=${plan.audioFrames}")
    }
}
