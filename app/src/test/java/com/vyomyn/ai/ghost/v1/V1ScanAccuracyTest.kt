package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.PovRange
import org.junit.Assert.*
import org.junit.Test

class V1ScanAccuracyTest {
    private val hash="a".repeat(64)
    private val truth=V1ScanTruth("ghost.v1.scan-truth/1",hash,"CONTROL",20_000,
        listOf(V1QualificationRange(0,6_000_000)),listOf(V1QualificationKill("k",3_000_000,2_900_000,3_100_000)))
    private fun read(t: Long,v: Int)=V1CounterRead(t,V1ReadStatus.ACCEPTED,V1HudPlacement.P1,v,2.0)
    private fun transition(t:Long)=V1CounterTransition(read(t-10_000,0),read(t,1),t+20_000)
    @Test fun independentLabelsRejectDuplicatesMissesAndForeignCoverage() {
        val coverage=listOf(PovRange(0,6_000_000))
        fun score(rows:List<V1CounterTransition>,owned:List<PovRange> = coverage,unknown:List<LongRange> = emptyList())=
            V1ScanAccuracy.evaluate(truth,hash,2_000_000,rows,owned,unknown)
        assertTrue(score(listOf(transition(500_000))).passes)
        assertEquals(1,score(listOf(transition(500_000),transition(505_000))).falsePositives)
        assertEquals(1,score(emptyList()).missed)
        assertFalse(score(listOf(transition(500_000)),listOf(PovRange(0,7_000_000))).passes)
        assertFalse(score(listOf(transition(500_000)),unknown=listOf(490_000L..510_000L)).passes)
        assertFalse(score(listOf(transition(500_000)),listOf(PovRange(0,3_000_000))).passes)
        assertTrue(runCatching { V1ScanAccuracy.evaluate(truth,"b".repeat(64),2_000_000,emptyList(),coverage,emptyList()) }.isFailure)
    }
    @Test fun counterJumpRequestsDenseWindowWithoutInventingKills() {
        val coarse=listOf(read(0,0),read(500_000,2),read(1_000_000,2))
        assertEquals(listOf(0L..850_000L),V1CounterEvidence.adaptiveWindows(coarse,1_500_000))
        assertTrue(V1CounterEvidence.reconcile(coarse).isEmpty())
    }
}
