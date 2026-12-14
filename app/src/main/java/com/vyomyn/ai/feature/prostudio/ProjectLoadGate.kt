package com.vyomyn.ai.feature.prostudio

/** Main-thread generation gate: even A -> B -> A must reject the first A's completion. */
internal class ProjectLoadGate {
    data class Ticket(val projectId: String, val generation: Long)
    private var generation = 0L
    var current: Ticket? = null
        private set
    fun begin(projectId: String): Ticket = Ticket(projectId, ++generation).also { current = it }
    fun accepts(ticket: Ticket): Boolean = current == ticket
    fun invalidate() { current = null }
}
