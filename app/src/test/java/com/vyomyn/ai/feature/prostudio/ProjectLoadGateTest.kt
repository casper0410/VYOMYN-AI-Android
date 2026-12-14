package com.vyomyn.ai.feature.prostudio

import org.junit.Assert.*
import org.junit.Test

class ProjectLoadGateTest {
    @Test fun supersededLoadCannotPublishEvenWhenReturningToSameProject() {
        val gate = ProjectLoadGate()
        val first = gate.begin("A")
        val second = gate.begin("B")
        val third = gate.begin("A")
        assertFalse(gate.accepts(first))
        assertFalse(gate.accepts(second))
        assertTrue(gate.accepts(third))
        gate.invalidate()
        assertFalse(gate.accepts(third))
    }

    @Test fun newLoadImmediatelyRevokesPreviousTicket() {
        val gate = ProjectLoadGate()
        val old = gate.begin("old")
        val missing = gate.begin("missing")
        assertFalse(gate.accepts(old))
        assertTrue(gate.accepts(missing))
        assertEquals("missing", gate.current?.projectId)
    }
}
