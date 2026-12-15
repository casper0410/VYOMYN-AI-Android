package com.vyomyn.ai.feature.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkMatchingTest {
    @Test fun onePredictionCannotCoverTwoExpectedEvents() {
        assertEquals(BenchMatch(1, 0, 1), matchBenchEvents(
            listOf(BenchEvent(2, 100), BenchEvent(2, 200)), listOf(BenchEvent(2, 150)), 100))
    }
    @Test fun wrongCounterAndOutOfToleranceAreNotMatches() {
        assertEquals(BenchMatch(0, 2, 2), matchBenchEvents(
            listOf(BenchEvent(1, 100), BenchEvent(2, 300)), listOf(BenchEvent(9, 100), BenchEvent(2, 900)), 100))
    }
    @Test fun exactMatchAndFalsePositive() {
        assertEquals(BenchMatch(1, 1, 0), matchBenchEvents(
            listOf(BenchEvent(1, 100)), listOf(BenchEvent(1, 100), BenchEvent(1, 200)), 10))
    }
}
