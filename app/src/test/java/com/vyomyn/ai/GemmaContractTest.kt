package com.vyomyn.ai

import com.vyomyn.ai.ghost.creative.GemmaContract
import org.junit.Assert.*
import org.junit.Test

class GemmaContractTest {
    @Test fun acceptsOnlyKnownIds() {
        assertEquals(listOf(0, 2), GemmaContract.parse("""{"ids":[2,0]}""", 3))
        assertEquals(emptyList<Int>(), GemmaContract.parse("""{"ids":[]}""", 3))
    }
    @Test fun rejectsInvalidAndDuplicateIds() {
        for (raw in listOf("""{"ids":[3]}""", """{"ids":[-1]}""", """{"ids":[1,1]}""",
            """{"ids":[0],"speed":2}""", """{"ids":["0"]}""", "not json")) {
            assertNull(raw, GemmaContract.parse(raw, 3))
        }
    }
}
