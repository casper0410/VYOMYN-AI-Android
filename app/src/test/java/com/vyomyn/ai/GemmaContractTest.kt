package com.vyomyn.ai

import com.vyomyn.ai.ghost.creative.GemmaContract
import org.junit.Assert.*
import org.junit.Test

class GemmaContractTest {
    @Test fun acceptsOnlyKnownIds() {
        assertEquals(listOf(0, 2), GemmaContract.parse("""{"ids":[2,0]}""", 3))
        assertEquals(emptyList<Int>(), GemmaContract.parse("""{"ids":[]}""", 3))
    }
    @Test fun acceptsAStandaloneJsonFenceSeenInLocalE4bInference() {
        val fenced = "```json\n{\n  \"ids\": [\n    1\n  ]\n}\n```"
        assertEquals(listOf(1), GemmaContract.parse(fenced, 2))
        assertNull(GemmaContract.parse("Here are the edits:\n$fenced", 2))
        assertNull(GemmaContract.parse("$fenced\n$fenced", 2))
        assertNull(GemmaContract.parse(fenced.replace("1", "2"), 2))
    }
    @Test fun rejectsInvalidAndDuplicateIds() {
        for (raw in listOf("""{"ids":[3]}""", """{"ids":[-1]}""", """{"ids":[1,1]}""",
            """{"ids":[0],"speed":2}""", """{"ids":["0"]}""", "not json")) {
            assertNull(raw, GemmaContract.parse(raw, 3))
        }
    }
}
