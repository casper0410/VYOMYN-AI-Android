package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.core.performance.MEDIA_STORAGE_RESERVE
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class V1WorkProgress(val stage: V1PlanStage, val completed: Long, val total: Long?) {
    init { require(completed >= 0 && (total == null || total > 0 && completed <= total)) }
}

internal class V1WorkScope(
    val directory: File,
    val checkpoint: () -> Unit,
    val progress: (completed: Long, total: Long?) -> Unit
)

/**
 * For new long-running stage adapters. Existing scanner and export entry points already own
 * this media lease. Call them outside this scope. Stage resources must be closed inside block.
 */
internal class V1MediaWorkspace(
    private val storage: ProjectStorageManager,
    private val policy: ResourcePolicyManager
) {
    suspend fun <T> run(
        stage: V1PlanStage,
        temporaryBytes: Long,
        progress: (V1WorkProgress) -> Unit,
        block: suspend (V1WorkScope) -> T
    ): T = withContext(Dispatchers.IO) {
        require(temporaryBytes in 0..Long.MAX_VALUE - MEDIA_STORAGE_RESERVE)
        val owner = coroutineContext
        check(!policy.exportPending && policy.mediaStage.tryLock()) { "Another media stage owns the codec budget" }
        try {
            var lastPressureCheck: Long? = null
            fun checkpoint() {
                owner.ensureActive()
                if (policy.exportPending) throw CancellationException("Media resources reserved for an export")
                if (policy.policy.value.shouldInterruptHeavyBackgroundWork) {
                    throw CancellationException("Device thermal limits interrupted processing")
                }
                val now = System.nanoTime()
                if (lastPressureCheck?.let { now - it < 1_000_000_000L } == true) return
                lastPressureCheck = now
                check(!policy.lowExportMemory()) { "Device memory is too low for media processing" }
                check(storage.hasEnoughStorage(0, MEDIA_STORAGE_RESERVE)) { "Free storage fell below the media reserve" }
            }
            checkpoint()
            check(storage.hasEnoughStorage(temporaryBytes, MEDIA_STORAGE_RESERVE)) { "Insufficient temporary space for $stage" }
            val work = File(storage.tempExportsDir, "work_ghost-v1-${UUID.randomUUID()}")
            storage.acquireTempLease(work.absolutePath)
            try {
                check(work.mkdir()) { "Cannot create a stage work directory" }
                val scope = V1WorkScope(work, ::checkpoint) { done, total ->
                    checkpoint()
                    progress(V1WorkProgress(stage, done, total))
                }
                block(scope).also { checkpoint() }
            } finally {
                try { work.deleteRecursively() } finally { storage.releaseTempLease(work.absolutePath) }
            }
        } finally {
            policy.mediaStage.unlock()
        }
    }
}
