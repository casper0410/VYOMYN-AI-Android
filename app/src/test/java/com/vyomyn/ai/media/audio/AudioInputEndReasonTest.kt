package com.vyomyn.ai.media.audio

import org.junit.Assert.*
import org.junit.Test

class AudioInputEndReasonTest {
    @Test fun signedPresentationIsNotEndOfStream() {
        for (pts in listOf(-21_333L, -1L, 0L, 21_333L)) {
            assertNull(audioInputEndReason(0, pts, 1_000_000L))
        }
    }

    @Test fun extractorExhaustionIsIndependentOfPresentation() {
        assertEquals("extractor exhausted", audioInputEndReason(-1, -1L, 1_000_000L))
        assertEquals("extractor exhausted", audioInputEndReason(-1, 50_000L, 1_000_000L))
    }

    @Test fun clipEndIsExclusiveAndPrerollRemainsDecodable() {
        assertNull(audioInputEndReason(2, 99_999L, 100_000L))
        assertEquals("clip end", audioInputEndReason(2, 100_000L, 100_000L))
        assertEquals("clip end", audioInputEndReason(2, 121_333L, 100_000L))
    }
}
