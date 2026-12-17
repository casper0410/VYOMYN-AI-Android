package com.vyomyn.ai.ghost.v1

import org.junit.Assert.*
import org.junit.Test

class V1T13Test {
    @Test fun inverseSmoothstepMatchesIndependentPolynomialOnAll18Frames() {
        val fade = requireNotNull(V1T13.eligible(100L, listOf(52L), listOf(47L..70L)))
        assertEquals(82L, fade.startFrame)
        assertEquals(1.0, fade.gain(81), 0.0)
        assertEquals(1.0, fade.gain(82), 0.0)
        for (i in 0..17) {
            // Independent integer polynomial form with common denominator 17^3.
            val expected = (4913 - 51 * i * i + 2 * i * i * i) / 4913.0
            assertEquals(expected, fade.gain(82L + i), 1e-12)
            if (i > 0) assertTrue(fade.gain(82L + i) < fade.gain(81L + i))
        }
        assertEquals(0.0, fade.gain(99), 0.0)
    }

    @Test fun refusesLateKillsAndProtectedTailWithoutAQualifiedFallback() {
        assertNotNull(V1T13.eligible(100, listOf(52), listOf(50L..81L)))
        assertNull(V1T13.eligible(100, listOf(53), listOf(50L..81L)))
        assertNull(V1T13.eligible(100, listOf(52), listOf(50L..82L)))
        assertNull(V1T13.eligible(100, listOf(52), emptyList()))
        assertNull(V1T13.eligible(100, listOf(52), listOf(40L..51L)))
        assertNull(V1T13.eligible(17, listOf(5), listOf(4L..6L)))
        assertNull(V1T13.eligible(100, emptyList(), emptyList()))
    }
}
