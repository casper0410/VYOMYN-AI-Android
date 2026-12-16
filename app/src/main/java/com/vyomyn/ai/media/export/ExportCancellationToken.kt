package com.vyomyn.ai.media.export

enum class ExportCancelReason {
    USER_CANCEL,
    THERMAL_CRITICAL,
    LOW_MEMORY,
    LOW_STORAGE,
    SYSTEM_FGS_TIMEOUT
}

/** Publishes the first reason and each registered cancellation callback at most once. */
class ExportCancellationToken(val jobId: String) {
    private val lock = Any()
    private val listeners = mutableListOf<(ExportCancelReason) -> Unit>()
    @Volatile private var firstReason: ExportCancelReason? = null

    val isCancelled: Boolean get() = firstReason != null
    val reason: ExportCancelReason? get() = firstReason

    fun cancel(cancelReason: ExportCancelReason = ExportCancelReason.USER_CANCEL): Boolean {
        val callbacks = synchronized(lock) {
            if (firstReason != null) return false
            firstReason = cancelReason
            listeners.toList().also { listeners.clear() }
        }
        callbacks.forEach { listener -> runCatching { listener(cancelReason) } }
        return true
    }

    fun addOnCancelListener(listener: (ExportCancelReason) -> Unit): () -> Unit {
        val registration: (ExportCancelReason) -> Unit = { listener(it) }
        val alreadyCancelled = synchronized(lock) {
            firstReason.also { if (it == null) listeners.add(registration) }
        }
        if (alreadyCancelled != null) runCatching { listener(alreadyCancelled) }
        return { synchronized(lock) { listeners.remove(registration) } }
    }
}
