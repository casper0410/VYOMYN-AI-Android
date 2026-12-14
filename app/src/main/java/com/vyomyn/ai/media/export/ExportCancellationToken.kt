package com.vyomyn.ai.media.export

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class ExportCancelReason {
    USER_CANCEL,
    THERMAL_CRITICAL,
    LOW_MEMORY,
    LOW_STORAGE,
    SYSTEM_FGS_TIMEOUT
}

/**
 * Per-job immutable cancellation token (Audit D4).
 * Once cancelled, its state can NEVER be cleared on backend entry or across async hops.
 */
class ExportCancellationToken(val jobId: String) {
    private val cancelled = AtomicBoolean(false)
    private val reasonRef = AtomicReference<ExportCancelReason?>(null)
    private val listeners = CopyOnWriteArrayList<(ExportCancelReason) -> Unit>()

    val isCancelled: Boolean get() = cancelled.get()
    val reason: ExportCancelReason? get() = reasonRef.get()

    fun cancel(cancelReason: ExportCancelReason = ExportCancelReason.USER_CANCEL): Boolean {
        if (cancelled.compareAndSet(false, true)) {
            reasonRef.set(cancelReason)
            listeners.forEach { listener ->
                runCatching { listener(cancelReason) }
            }
            return true
        }
        return false
    }

    fun addOnCancelListener(listener: (ExportCancelReason) -> Unit) {
        listeners.add(listener)
        val currentReason = reasonRef.get()
        if (cancelled.get() && currentReason != null) {
            runCatching { listener(currentReason) }
        }
    }
}
