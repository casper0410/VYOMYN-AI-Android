package com.vyomyn.ai

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.*
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.EditNet.Context
import com.vyomyn.ai.ghost.edit.EditNet.Event
import com.vyomyn.ai.ghost.edit.EditNet.Window
import com.vyomyn.ai.ghost.edit.MontageSpan
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class EditNetTest {
    private val h = EditNet.H
    private val pts = LongArray(65) { it * h / 2 }
    private val alive = Context(alive = listOf(0L..pts.last()))
    private fun at(s: Long, id: String = "e$s") = Event(id, s*h-h/2, s*h, null, false)

    @Test fun referenceWindowsAndUnknownLife() {
        val event = at(6)
        fun run(ctx: Context, e: Event = event) = EditNet.plan(pts, listOf(e), ctx).single()
        val short = MontageSpan(4*h, 7*h, listOf("e6"))
        val hold = MontageSpan(2*h, 8*h, listOf("e6"))
        assertEquals(short, run(alive))
        assertEquals(hold, run(Context()))
        assertEquals(hold, run(alive, event.copy(review = true)))
        assertEquals(hold, run(alive.copy(dead = setOf("e6"))))
        assertEquals(3*h, run(alive.copy(cues = listOf(3*h))).start)
        assertEquals(short, run(alive.copy(cues = listOf(h))))
        assertEquals(10*h, run(alive, event.copy(last = 10*h-1, protectEnd = 10*h)).endExclusive)
    }

    @Test fun continuityAndPartitions() {
        val pair = listOf(at(6), at(10))
        assertEquals(1, EditNet.plan(pts, pair, alive).size)
        assertEquals(2, EditNet.plan(pts, pair, alive.copy(barriers = setOf(0))).size)
        assertEquals(2, EditNet.plan(pts, pair, Context(alive = listOf(0L..7*h,9*h..12*h))).size)
        assertEquals(2, EditNet.plan(pts, listOf(at(6),at(11)), alive).size)
        assertEquals(1, EditNet.plan(pts, listOf(at(6),at(12))).size)
        assertEquals(2, EditNet.plan(pts, listOf(at(6),at(12)), Context(partitions = setOf(8*h))).size)
        assertThrows(IllegalArgumentException::class.java) {
            EditNet.plan(pts, pair, Context(partitions = setOf(7*h)))
        }
        assertEquals(1, EditNet.plan(pts, emptyList(), Context(locks = listOf(Window(h,3*h)))).size)
    }

    @Test fun lockedRangesTrimBothWingsAndKeepSpectatorGapsOutOfMergedHighlights() {
        val events = listOf(at(6), at(9))
        val ranges = listOf(PovRange(4*h, 7*h), PovRange(8*h, 10*h))
        assertEquals(listOf(MontageSpan(4*h, 7*h, listOf("e6")), MontageSpan(8*h, 10*h, listOf("e9"))),
            EditNet.plan(pts, events, Context(ownedPovRanges = ranges)))
        assertEquals(listOf(MontageSpan(2*h, 11*h, listOf("e6", "e9"))), EditNet.plan(pts, events))
        assertThrows(IllegalArgumentException::class.java) {
            EditNet.plan(pts, events, Context(ownedPovRanges = listOf(PovRange(4*h, 6*h))))
        }
    }

    @Test fun vfrRapidAndSimultaneous() {
        val vfr = longArrayOf(0, 3*h+1, 4*h+3, 6*h, 7*h-5, 7*h+7, 11*h)
        val events = listOf(at(6), at(6, "other"))
        assertEquals(listOf(MontageSpan(3*h+1, 7*h+7, listOf("e6","other"))), EditNet.plan(vfr, events, alive.copy(alive=listOf(0L..11*h))))
        assertEquals(3, EditNet.plan(pts, events + at(7)).single().eventIds.size)
        assertTrue(EditNet.plan(pts, emptyList()).isEmpty())
        assertEquals(0L, EditNet.plan(pts,listOf(at(1))).first().start)
        assertEquals(pts.last(), EditNet.plan(pts,listOf(at(31))).last().endExclusive)
    }

    @Test fun invalidAndCancelled() {
        for (bad in listOf(longArrayOf(0,1,1),longArrayOf(0,2,1),longArrayOf(4,9))) {
            assertThrows(IllegalArgumentException::class.java) { EditNet.plan(bad,emptyList()) }
        }
        for (bad in listOf(listOf(at(8), at(7)),listOf(at(1),at(1)),listOf(at(35)))) {
            assertThrows(IllegalArgumentException::class.java) { EditNet.plan(pts,bad) }
        }
        assertThrows(CancellationException::class.java) {
            EditNet.plan(pts,listOf(at(3))) { throw CancellationException() }
        }
    }

    @Test fun staleEvidenceAndTimelineTampering() {
        val src = "a".repeat(64)
        val change = CounterChange("$src:1", 8, 9, 5*h,6*h,7*h,3,"adaptive_recovery_review",true,5*h-6,7*h+h/2+6)
        val scan = ReplayEvidence(src, EditNet.MODEL, 0, pts.last()/6, pts.dropLast(1).map { it/6 }.toLongArray(),
            listOf(CounterObservation(10,5000000,5*h,6f,8,0)),emptyList(),true,emptyList(),listOf(change),
            emptyList(),ReplayDiagnostics("test",false,"",0,0,0,0,0,0))
        val video = MediaAssetRef(uriString = "content://clip", displayName = "clip", kind = MediaAssetKind.VIDEO)
        val music = video.copy(id="audio",kind=MediaAssetKind.AUDIO,durationUs=20_000_000)
        val draft = ProjectDocument(name="test",assets=listOf(video,music),autoConfig=AutoStudioConfig(musicAssetId=music.id))
        fun plan(r: ReplayEvidence) = EditNet.fromScan(video.id,src,"c".repeat(64),r,2)
        for (bad in listOf(scan.copy(clockHz=1000),scan.copy(sourceSha256="b".repeat(64)),
            scan.copy(modelSha256=""),scan.copy(candidates=listOf(change.copy(reviewRequired=false))),
            scan.copy(candidates=listOf(change.copy(protectEndExclusiveTick=7*h))))) {
            assertThrows(IllegalArgumentException::class.java) { plan(bad) }
        }
        val edl = plan(scan)
        val doc = EditNet.assemble(draft,edl)
        EditNet.verifyTimeline(doc,edl)
        val review = com.vyomyn.ai.ghost.edit.ReviewSegment.source(doc,change)
        assertNull(review.montagePlan)
        assertTrue(review.audioClips.isEmpty())
        assertTrue(review.videoClips.single().sourceStartUs*6 <= change.protectStartTick)
        assertTrue(review.videoClips.single().sourceEndUs*6 >= change.protectEndExclusiveTick)
        assertTrue(doc.montagePlan!!.candidates.single().reviewRequired)
        assertEquals(4*h,com.vyomyn.ai.media.audio.MontageAudio.targets(edl).single().tick)
        assertThrows(IllegalArgumentException::class.java) {
            com.vyomyn.ai.ghost.edit.ReviewSegment.source(doc,change.copy(id = "wrong"))
        }
        assertEquals(doc.totalDurationUs,doc.audioClips.single().sourceEndUs)
        assertEquals(6_000_000L, doc.totalDurationUs)
        val c = doc.videoClips.single()
        for (bad in listOf(doc.copy(revision=3),doc.copy(montagePlan=edl.copy(evidenceSha256=src)),
            doc.copy(videoClips=listOf(c.copy(sourceStartUs=c.sourceStartUs+1))),
            doc.copy(audioClips=emptyList()),doc.copy(montagePlan=edl.copy(candidates=emptyList())))) {
            assertThrows(IllegalArgumentException::class.java) { EditNet.verifyTimeline(bad, edl) }
        }
        assertThrows(IllegalArgumentException::class.java) { EditNet.assemble(draft, plan(scan.copy(candidates=emptyList()))) }
    }
}
