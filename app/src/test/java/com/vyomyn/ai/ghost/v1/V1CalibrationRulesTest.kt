package com.vyomyn.ai.ghost.v1
import org.junit.Assert.*
import org.junit.Test
class V1CalibrationRulesTest {
    @Test fun fixedProfileReuseRequiresUniqueSupport() {
        assertEquals(0,V1CalibrationRules.uniqueMatch(intArrayOf(7,0)))
        assertEquals(1,V1CalibrationRules.uniqueMatch(intArrayOf(0,6)))
        assertNull(V1CalibrationRules.uniqueMatch(intArrayOf(7,7)))
        assertNull(V1CalibrationRules.uniqueMatch(intArrayOf(1,2)))
        assertNull(V1CalibrationRules.uniqueMatch(intArrayOf()))
    }
    @Test fun threeDistinctCountsAndMoments() {
        val t=listOf(2_000_000L,20_000_000L,10_000_000L)
        assertTrue(V1CalibrationRules.complete(t,listOf(1,8,13)))
        assertFalse(V1CalibrationRules.complete(t,listOf(1,8,8)))
        assertFalse(V1CalibrationRules.complete(t.take(2),listOf(1,8)))
        assertFalse(V1CalibrationRules.complete(listOf(0L,100_000L,2_000_000L)))
        assertTrue(V1CalibrationRules.complete(t))
        assertFalse(V1CalibrationRules.newMoment(listOf(1_000_000L),1_500_000L))
    }
}
