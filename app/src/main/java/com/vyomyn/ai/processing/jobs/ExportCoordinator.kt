package com.vyomyn.ai.processing.jobs

import android.content.Context
import android.content.Intent
import android.os.Build
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.core.performance.UiWorkloadMode
import com.vyomyn.ai.data.database.ProcessingJobDao
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.preferences.UserPreferences
import com.vyomyn.ai.data.preferences.VyomynPreferencesRepository
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.media.export.ExportBackendOutcome
import com.vyomyn.ai.media.export.ExportCancelReason
import com.vyomyn.ai.media.export.ExportCancellationToken
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.processing.service.ExportForegroundService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ActiveExportUiState(
    val jobId: String? = null,
    val projectId: String? = null,
    val projectNameAtExport: String = "",
    val pinnedRevision: Long = 0L,
    val state: String = "IDLE",
    val progress: Float = 0f,
    val statusMessage: String = "",
    val measuredStage: Float? = null,
    val outputPath: String? = null,
    val outputSizeBytes: Long = 0L,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null
) {
    val isRunning: Boolean
        get() = state in setOf("QUEUED", "PREPARING", "RUNNING", "FINALIZING", "CANCELLATION_REQUESTED")

    val isTerminal: Boolean
        get() = state in setOf("COMPLETED", "CANCELLED", "FAILED")
}

data class GlobalRunningExportInfo(
    val jobId: String,
    val projectId: String,
    val projectName: String,
    val progress: Float
)

/**
 * Coordinates durable, single-flight background exports with:
 * - Atomic admission lock rejecting concurrent double-taps (D3)
 * - Project-scoped export UI state so Project B never sees/cancels/shares Project A's export (C3)
 * - Immutable pinned snapshots & compare-and-set completion records (C1)
 * - Per-job cancellation token that cannot be cleared across async hops (D4)
 * - Monotonic stateSeq + terminal-state immutability guarding against late progress overwrites (D3)
 * - Temp & project storage leases protecting active exports from cache clears/deletes (D6)
 * - Single FGS start + NotificationManager progress/completion updates respecting user preferences (D5, G4)
 */
class ExportCoordinator(
    private val context: Context,
    private val projectRepository: ProjectRepository,
    private val jobDao: ProcessingJobDao,
    private val storage: ProjectStorageManager,
    private val exportBackend: MediaExportBackend,
    private val resourcePolicyManager: ResourcePolicyManager,
    private val preferencesRepository: VyomynPreferencesRepository? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prepareExport: () -> Unit = {}
) {
    companion object {
        private val TERMINAL_STATES = setOf("COMPLETED", "CANCELLED", "FAILED")
        private const val REFRESH_LEASE_EXPORT = "active_background_export"
    }

    private class RunningJobContext(
        val jobId: String,
        val projectId: String,
        val projectName: String,
        val token: ExportCancellationToken,
        val stateMutex: Mutex = Mutex(),
        val seq: AtomicLong = AtomicLong(0L),
        @Volatile var terminalReached: Boolean = false,
        @Volatile var currentState: String = "QUEUED",
        @Volatile var currentProgress: Float = 0f
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val admissionLock = AtomicBoolean(false)
    private val activeJobs = ConcurrentHashMap<String, RunningJobContext>()
    @Volatile
    private var currentRunningJobId: String? = null
    @Volatile
    private var runningCoroutine: Job? = null

    private val _exportsByProject = MutableStateFlow<Map<String, ActiveExportUiState>>(emptyMap())
    val exportsByProject: StateFlow<Map<String, ActiveExportUiState>> = _exportsByProject.asStateFlow()

    private val _globalActiveJob = MutableStateFlow<GlobalRunningExportInfo?>(null)
    val globalActiveJob: StateFlow<GlobalRunningExportInfo?> = _globalActiveJob.asStateFlow()

    /**
     * Convenience flow for legacy observers — returns the currently active export if any, or idle.
     * Screens MUST use [observeExportForProject] to guarantee cross-project isolation (C3).
     */
    fun observeExportForProject(projectId: String): Flow<ActiveExportUiState> =
        exportsByProject
            .map { map -> map[projectId] ?: ActiveExportUiState(projectId = projectId) }
            .distinctUntilChanged()

    fun getExportStateForProject(projectId: String): ActiveExportUiState =
        _exportsByProject.value[projectId] ?: ActiveExportUiState(projectId = projectId)

    init {
        // React automatically to critical thermal pressure by safely interrupting heavy background export
        scope.launch {
            resourcePolicyManager.policy.collect { snapshot ->
                if (snapshot.shouldInterruptHeavyBackgroundWork) {
                    currentRunningJobId?.let { runningId ->
                        cancelJob(runningId, ExportCancelReason.THERMAL_CRITICAL)
                    }
                }
            }
        }
    }

    /**
     * Atomically admits at most one heavy export at a time (Audit D3).
     * Returns the admitted jobId, or null if another export is already running.
     */
    fun startExport(doc: ProjectDocument, fromPreview: Boolean = false): String? {
        if (!admissionLock.compareAndSet(false, true)) {
            return null
        }

        val jobId = UUID.randomUUID().toString()
        val token = ExportCancellationToken(jobId)
        val jobCtx = RunningJobContext(
            jobId = jobId,
            projectId = doc.id,
            projectName = doc.name,
            token = token
        )
        activeJobs[jobId] = jobCtx
        currentRunningJobId = jobId

        val now = System.currentTimeMillis()
        val tempFile = storage.createTempExportFile(jobId)
        val workDir = storage.createTempWorkDir(jobId)
        val finalFile = storage.createFinalExportFile(doc.name, jobId)

        storage.acquireTempLease(tempFile.absolutePath)
        storage.acquireTempLease(workDir.absolutePath)
        storage.acquireProjectLease(doc.id, jobId)

        updateProjectUiState(
            doc.id,
            ActiveExportUiState(
                jobId = jobId,
                projectId = doc.id,
                projectNameAtExport = doc.name,
                pinnedRevision = doc.revision,
                state = "PREPARING",
                progress = 0f,
                statusMessage = "Pinning immutable project revision ${doc.revision}..."
            )
        )
        _globalActiveJob.value = GlobalRunningExportInfo(
            jobId = jobId,
            projectId = doc.id,
            projectName = doc.name,
            progress = 0f
        )

        runningCoroutine = scope.launch {
            var stageHeld = false
            var monitor: Job? = null
            var pinnedSnapshotId = 0L
            val prefs = runCatching { preferencesRepository?.preferences?.firstOrNull() }.getOrNull() ?: UserPreferences()
            try {
                if (token.isCancelled) {
                    finalizeCancelled(jobCtx, tempFile, workDir)
                    return@launch
                }

                // 1. Pin immutable snapshot before encoding (Audit C1, D4)
                val pinnedRes = if (fromPreview) projectRepository.pinPreview(doc) else projectRepository.pinSnapshotForExport(doc)
                if (pinnedRes.isFailure) {
                    val msg = pinnedRes.exceptionOrNull()?.message ?: "Unable to commit & pin project snapshot before export."
                    recordFailureSerialized(jobCtx, doc.revision, 0L, 0L, null, null, tempFile.absolutePath, "SNAPSHOT_PIN_FAILED", msg, now)
                    return@launch
                }
                val pinned = pinnedRes.getOrThrow()
                pinnedSnapshotId = pinned.snapshotId
                val pinnedDoc = pinned.committedDoc

                if (token.isCancelled) {
                    persistInitialJobRow(jobCtx, pinned, tempFile.absolutePath, now)
                    finalizeCancelled(jobCtx, tempFile, workDir)
                    return@launch
                }

                // 2. Storage headroom preflight
                val estBytes = ExportBudget.requiredBytes(pinnedDoc)
                if (!storage.hasEnoughStorage(estBytes)) {
                    val msg = "Insufficient device storage for estimated export size (${estBytes / (1024 * 1024)} MB required)."
                    recordFailureSerialized(
                        jobCtx = jobCtx,
                        pinnedRevision = pinned.revision,
                        pinnedSnapshotId = pinned.snapshotId,
                        pinnedCommitSeq = pinned.commitSeq,
                        pinnedSnapshotPath = pinned.filePath,
                        pinnedSnapshotChecksum = pinned.checksumSha256,
                        tempPath = tempFile.absolutePath,
                        category = "LOW_STORAGE",
                        message = msg,
                        createdAtMs = now
                    )
                    return@launch
                }

                // 3. Persist initial PREPARING job row with pinned snapshot coordinates
                persistInitialJobRow(jobCtx, pinned, tempFile.absolutePath, now)

                resourcePolicyManager.acquireRefreshLease(REFRESH_LEASE_EXPORT, UiWorkloadMode.BACKGROUND_EXPORT)
                if (prefs.exportProgressNotifications) {
                    startForegroundServiceOnce(jobId, pinnedDoc.name, 1, "Preparing export...")
                }

                resourcePolicyManager.exportPending = true
                prepareExport()
                // The scanner exits its model/codec use blocks before releasing the stage.
                while (!token.isCancelled && !stageHeld) {
                    stageHeld = resourcePolicyManager.mediaStage.tryLock()
                    if (!stageHeld) delay(100)
                }
                if (token.isCancelled) {
                    finalizeCancelled(jobCtx, tempFile, workDir)
                    return@launch
                }
                resourcePolicyManager.refreshSystemConditions()
                fun checkResources() {
                    when {
                        resourcePolicyManager.policy.value.shouldInterruptHeavyBackgroundWork ->
                            cancelJob(jobId, ExportCancelReason.THERMAL_CRITICAL)
                        resourcePolicyManager.lowExportMemory() -> cancelJob(jobId, ExportCancelReason.LOW_MEMORY)
                        !storage.hasEnoughStorage(0L, ExportBudget.RESERVE) -> cancelJob(jobId, ExportCancelReason.LOW_STORAGE)
                    }
                }
                checkResources()
                if (token.isCancelled) {
                    finalizeCancelled(jobCtx, tempFile, workDir)
                    return@launch
                }
                monitor = launch {
                    while (!token.isCancelled) {
                        delay(1000)
                        checkResources()
                    }
                }
                // 4. Execute export on immutable pinnedDoc with per-job cancellation token
                val outcome = exportBackend.exportProject(
                    doc = pinnedDoc,
                    tempOutputFile = tempFile,
                    finalOutputFile = finalFile,
                    cancellationToken = token,
                    onProgress = { progress, message ->
                        if (token.isCancelled || jobCtx.terminalReached) return@exportProject
                        val measured = progress.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        val clamped = measured ?: 0f
                        val phase = if (message.startsWith("Validating exported") || message.startsWith("Export validated")) "FINALIZING" else "RUNNING"
                        scope.launch {
                            transitionNonTerminal(jobCtx, phase, clamped, message, measuredStage = measured)
                            if (prefs.exportProgressNotifications && !jobCtx.terminalReached) {
                                ExportForegroundService.updateProgressNotification(
                                    context = context,
                                    jobId = jobId,
                                    title = pinnedDoc.name,
                                    progress = measured?.let { (it * 100).toInt() } ?: 0,
                                    status = message
                                )
                            }
                        }
                    }
                )

                monitor.cancel()
                // 5. Settle terminal state atomically (terminal states cannot be overwritten)
                when (outcome) {
                    is ExportBackendOutcome.Success -> {
                        if (token.isCancelled) {
                            // User/thermal cancelled right as backend finished — never publish cancelled output
                            runCatching { outcome.outputFile.delete() }
                            finalizeCancelled(jobCtx, tempFile, workDir)
                        } else {
                            transitionTerminal(
                                jobCtx = jobCtx,
                                terminalState = "COMPLETED",
                                progress = 1f,
                                statusMessage = "Export complete",
                                finalOutputPath = outcome.outputFile.absolutePath,
                                outputSizeBytes = outcome.validation.fileSizeBytes,
                                warnings = outcome.warnings
                            )
                            // Compare-and-set immutable ExportRecord + conditional project metadata update (C1)
                            projectRepository.recordCompletedExport(
                                projectId = pinnedDoc.id,
                                jobId = jobId,
                                snapshotId = pinned.snapshotId,
                                pinnedRevision = pinned.revision,
                                pinnedCommitSeq = pinned.commitSeq,
                                projectNameAtExport = pinnedDoc.name,
                                outputPath = outcome.outputFile.absolutePath,
                                fileSizeBytes = outcome.validation.fileSizeBytes,
                                width = outcome.validation.width,
                                height = outcome.validation.height,
                                fps = pinnedDoc.exportSettings.frameRate,
                                durationUs = outcome.validation.durationUs,
                                hasVideo = outcome.validation.hasVideoTrack,
                                hasAudio = outcome.validation.hasAudioTrack
                            )
                            if (prefs.exportCompleteNotifications) {
                                ExportForegroundService.postCompletionNotification(
                                    context = context,
                                    title = "Export Complete",
                                    message = "${pinnedDoc.name} is ready (${outcome.validation.width}×${outcome.validation.height})"
                                )
                            }
                        }
                    }
                    ExportBackendOutcome.Cancelled -> {
                        finalizeCancelled(jobCtx, tempFile, workDir)
                    }
                    is ExportBackendOutcome.Failure -> {
                        if (token.isCancelled) {
                            finalizeCancelled(jobCtx, tempFile, workDir)
                        } else {
                            runCatching { tempFile.delete() }
                            runCatching { workDir.deleteRecursively() }
                            transitionTerminal(
                                jobCtx = jobCtx,
                                terminalState = "FAILED",
                                progress = jobCtx.currentProgress,
                                statusMessage = outcome.message,
                                failureCategory = outcome.category,
                                failureDetail = outcome.message,
                                errorMessage = outcome.message
                            )
                            if (prefs.exportCompleteNotifications) {
                                ExportForegroundService.postCompletionNotification(
                                    context = context,
                                    title = "Export Failed",
                                    message = outcome.message
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                runCatching { tempFile.delete() }
                runCatching { workDir.deleteRecursively() }
                if (token.isCancelled) {
                    finalizeCancelled(jobCtx, tempFile, workDir)
                } else {
                    val msg = t.message ?: "Unexpected export failure."
                    transitionTerminal(
                        jobCtx = jobCtx,
                        terminalState = "FAILED",
                        progress = jobCtx.currentProgress,
                        statusMessage = msg,
                        failureCategory = "UNEXPECTED_ERROR",
                        failureDetail = msg,
                        errorMessage = msg
                    )
                }
            } finally {
                monitor?.cancel()
                runCatching { stopForegroundServiceSafe() }
                runCatching { resourcePolicyManager.releaseRefreshLease(REFRESH_LEASE_EXPORT) }
                if (pinnedSnapshotId > 0L) {
                    runCatching { projectRepository.unpinSnapshot(doc.id, pinnedSnapshotId) }
                }
                runCatching { tempFile.delete() }
                runCatching { workDir.deleteRecursively() }
                runCatching { storage.releaseTempLease(tempFile.absolutePath) }
                runCatching { storage.releaseTempLease(workDir.absolutePath) }
                runCatching { storage.releaseProjectLease(doc.id, jobId) }
                runCatching { projectRepository.onProjectLeaseReleased(doc.id) }
                if (stageHeld) resourcePolicyManager.mediaStage.unlock()
                resourcePolicyManager.exportPending = false
                activeJobs.remove(jobId)
                if (currentRunningJobId == jobId) {
                    currentRunningJobId = null
                    _globalActiveJob.value = null
                }
                admissionLock.set(false)
            }
        }
        return jobId
    }

    /**
     * Restarts an interrupted or waiting export job strictly from its immutable pinned snapshot (Audit D4).
     */
    suspend fun restartInterruptedJob(jobId: String): Result<String> {
        val entity = jobDao.getJobById(jobId)
            ?: return Result.failure(NoSuchElementException("Export job not found"))
        val snapshotPath = entity.pinnedSnapshotPath
            ?: return Result.failure(IllegalStateException("Pinned snapshot path is missing for this job"))
        val pinnedDoc = projectRepository.loadPinnedSnapshotDocument(snapshotPath, entity.pinnedSnapshotChecksum)
            ?: return Result.failure(IllegalStateException("Pinned snapshot failed checksum verification"))
        val newJobId = startExport(pinnedDoc)
            ?: return Result.failure(IllegalStateException("Another export is already in progress"))
        return Result.success(newJobId)
    }

    /**
     * Cancels a specific job by jobId (used by notification action, FGS timeout, thermal guard, and UI).
     */
    fun cancelJob(jobId: String, reason: ExportCancelReason = ExportCancelReason.USER_CANCEL) {
        val jobCtx = activeJobs[jobId] ?: return
        val firstCancel = jobCtx.token.cancel(reason)
        if (!firstCancel) return

        val statusMsg = when (reason) {
            ExportCancelReason.LOW_MEMORY -> "Stopping export for low memory..."
            ExportCancelReason.LOW_STORAGE -> "Stopping export for low storage..."
            ExportCancelReason.USER_CANCEL -> "Cancelling export & releasing codecs..."
            ExportCancelReason.THERMAL_CRITICAL -> "Pausing export for device thermal protection..."
            ExportCancelReason.SYSTEM_FGS_TIMEOUT -> "Stopping export due to Android foreground timeout..."
        }
        scope.launch {
            transitionNonTerminal(jobCtx, "CANCELLATION_REQUESTED", jobCtx.currentProgress, statusMsg, reason.name)
        }
        exportBackend.cancelExport(jobId)
    }

    /**
     * Cancels ONLY the active export belonging to [projectId] — never another project's job (Audit C3).
     */
    fun cancelExportForProject(projectId: String) {
        val state = _exportsByProject.value[projectId] ?: return
        val jobId = state.jobId ?: return
        if (!state.isRunning) return
        cancelJob(jobId, ExportCancelReason.USER_CANCEL)
    }

    fun resetExportUiStateForProject(projectId: String) {
        val current = _exportsByProject.value[projectId] ?: return
        if (!current.isRunning) {
            updateProjectUiState(projectId, ActiveExportUiState(projectId = projectId))
        }
    }

    private suspend fun persistInitialJobRow(
        jobCtx: RunningJobContext,
        pinned: com.vyomyn.ai.data.repository.PinnedExportSnapshot,
        tempPath: String,
        createdAtMs: Long
    ) {
        val seq = jobCtx.seq.incrementAndGet()
        jobCtx.currentState = "PREPARING"
        jobCtx.currentProgress = 0f
        val entity = ProcessingJobEntity(
            jobId = jobCtx.jobId,
            projectId = jobCtx.projectId,
            pinnedRevision = pinned.revision,
            pinnedSnapshotId = pinned.snapshotId,
            pinnedCommitSeq = pinned.commitSeq,
            pinnedSnapshotPath = pinned.filePath,
            pinnedSnapshotChecksum = pinned.checksumSha256,
            operationType = "EXPORT",
            state = "PREPARING",
            stateSeq = seq,
            progress = 0f,
            statusMessage = "Preparing export (rev ${pinned.revision})...",
            tempOutputPath = tempPath,
            finalOutputPath = null,
            cancelReason = null,
            failureCategory = null,
            failureDetail = null,
            createdAtMs = createdAtMs,
            updatedAtMs = System.currentTimeMillis()
        )
        jobDao.upsertJob(entity)
    }

    private suspend fun transitionNonTerminal(
        jobCtx: RunningJobContext,
        nextState: String,
        progress: Float,
        statusMessage: String,
        cancelReason: String? = null,
        measuredStage: Float? = null
    ) {
        jobCtx.stateMutex.withLock {
            if (jobCtx.terminalReached) return
            // Once CANCELLATION_REQUESTED, ignore late RUNNING/FINALIZING updates
            if (jobCtx.currentState == "CANCELLATION_REQUESTED" && nextState != "CANCELLATION_REQUESTED") {
                return
            }
            val nextSeq = jobCtx.seq.incrementAndGet()
            jobCtx.currentState = nextState
            jobCtx.currentProgress = progress
            jobDao.updateJobStateIfNotTerminal(
                jobId = jobCtx.jobId,
                state = nextState,
                stateSeq = nextSeq,
                progress = progress,
                statusMessage = statusMessage,
                cancelReason = cancelReason
            )
            val prev = _exportsByProject.value[jobCtx.projectId] ?: ActiveExportUiState(projectId = jobCtx.projectId)
            updateProjectUiState(
                jobCtx.projectId,
                prev.copy(
                    jobId = jobCtx.jobId,
                    projectId = jobCtx.projectId,
                    projectNameAtExport = jobCtx.projectName,
                    state = nextState,
                    progress = progress,
                    measuredStage = measuredStage,
                    statusMessage = statusMessage
                )
            )
            if (currentRunningJobId == jobCtx.jobId) {
                _globalActiveJob.value = GlobalRunningExportInfo(
                    jobId = jobCtx.jobId,
                    projectId = jobCtx.projectId,
                    projectName = jobCtx.projectName,
                    progress = progress
                )
            }
        }
    }

    private suspend fun transitionTerminal(
        jobCtx: RunningJobContext,
        terminalState: String,
        progress: Float,
        statusMessage: String,
        cancelReason: String? = null,
        failureCategory: String? = null,
        failureDetail: String? = null,
        finalOutputPath: String? = null,
        outputSizeBytes: Long = 0L,
        warnings: List<String> = emptyList(),
        errorMessage: String? = null
    ) {
        jobCtx.stateMutex.withLock {
            if (jobCtx.terminalReached) return
            if (terminalState in TERMINAL_STATES || terminalState == "WAITING_FOR_RESOURCES") {
                jobCtx.terminalReached = true
            }
            val nextSeq = jobCtx.seq.incrementAndGet()
            jobCtx.currentState = terminalState
            jobCtx.currentProgress = progress
            jobDao.updateJobStateIfNotTerminal(
                jobId = jobCtx.jobId,
                state = terminalState,
                stateSeq = nextSeq,
                progress = progress,
                statusMessage = statusMessage,
                cancelReason = cancelReason,
                failureCategory = failureCategory,
                failureDetail = failureDetail,
                finalOutputPath = finalOutputPath
            )
            val prev = _exportsByProject.value[jobCtx.projectId] ?: ActiveExportUiState(projectId = jobCtx.projectId)
            updateProjectUiState(
                jobCtx.projectId,
                prev.copy(
                    jobId = jobCtx.jobId,
                    projectId = jobCtx.projectId,
                    projectNameAtExport = jobCtx.projectName,
                    state = terminalState,
                    progress = progress,
                    statusMessage = statusMessage,
                    outputPath = finalOutputPath ?: prev.outputPath,
                    outputSizeBytes = if (outputSizeBytes > 0L) outputSizeBytes else prev.outputSizeBytes,
                    warnings = warnings,
                    errorMessage = errorMessage
                )
            )
        }
    }

    private suspend fun finalizeCancelled(
        jobCtx: RunningJobContext,
        tempFile: File,
        workDir: File
    ) {
        runCatching { tempFile.delete() }
        runCatching { workDir.deleteRecursively() }
        val reason = jobCtx.token.reason ?: ExportCancelReason.USER_CANCEL
        when (reason) {
            ExportCancelReason.LOW_MEMORY, ExportCancelReason.LOW_STORAGE -> {
                val message = if (reason == ExportCancelReason.LOW_MEMORY) "Low memory. Close other apps and retry."
                    else "Low storage. Free up device space and retry."
                transitionTerminal(
                    jobCtx = jobCtx, terminalState = "WAITING_FOR_RESOURCES", progress = jobCtx.currentProgress,
                    statusMessage = message, cancelReason = reason.name, failureCategory = reason.name,
                    failureDetail = message, errorMessage = message
                )
            }
            ExportCancelReason.THERMAL_CRITICAL -> {
                transitionTerminal(
                    jobCtx = jobCtx,
                    terminalState = "WAITING_FOR_RESOURCES",
                    progress = jobCtx.currentProgress,
                    statusMessage = "Paused for device thermal protection — restart once cooled",
                    cancelReason = reason.name,
                    failureCategory = "THERMAL_CRITICAL",
                    failureDetail = "Export interrupted automatically to protect device thermals.",
                    errorMessage = "Device reached critical thermal threshold. Your project revision is intact."
                )
            }
            ExportCancelReason.SYSTEM_FGS_TIMEOUT -> {
                transitionTerminal(
                    jobCtx = jobCtx,
                    terminalState = "FAILED",
                    progress = jobCtx.currentProgress,
                    statusMessage = "Stopped by Android foreground service timeout — project intact",
                    cancelReason = reason.name,
                    failureCategory = "SYSTEM_FGS_TIMEOUT",
                    failureDetail = "Android ended background media processing quota. Re-open app to resume export.",
                    errorMessage = "Export stopped due to Android background processing time limit."
                )
            }
            ExportCancelReason.USER_CANCEL -> {
                transitionTerminal(
                    jobCtx = jobCtx,
                    terminalState = "CANCELLED",
                    progress = jobCtx.currentProgress,
                    statusMessage = "Export cancelled — original media and project intact",
                    cancelReason = reason.name
                )
            }
        }
    }

    private suspend fun recordFailureSerialized(
        jobCtx: RunningJobContext,
        pinnedRevision: Long,
        pinnedSnapshotId: Long,
        pinnedCommitSeq: Long,
        pinnedSnapshotPath: String?,
        pinnedSnapshotChecksum: String?,
        tempPath: String,
        category: String,
        message: String,
        createdAtMs: Long
    ) {
        jobCtx.stateMutex.withLock {
            if (jobCtx.terminalReached) return
            jobCtx.terminalReached = true
            val nextSeq = jobCtx.seq.incrementAndGet()
            jobCtx.currentState = "FAILED"
            jobDao.upsertJob(
                ProcessingJobEntity(
                    jobId = jobCtx.jobId,
                    projectId = jobCtx.projectId,
                    pinnedRevision = pinnedRevision,
                    pinnedSnapshotId = pinnedSnapshotId,
                    pinnedCommitSeq = pinnedCommitSeq,
                    pinnedSnapshotPath = pinnedSnapshotPath,
                    pinnedSnapshotChecksum = pinnedSnapshotChecksum,
                    operationType = "EXPORT",
                    state = "FAILED",
                    stateSeq = nextSeq,
                    progress = 0f,
                    statusMessage = message,
                    tempOutputPath = tempPath,
                    finalOutputPath = null,
                    cancelReason = null,
                    failureCategory = category,
                    failureDetail = message,
                    createdAtMs = createdAtMs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            updateProjectUiState(
                jobCtx.projectId,
                ActiveExportUiState(
                    jobId = jobCtx.jobId,
                    projectId = jobCtx.projectId,
                    projectNameAtExport = jobCtx.projectName,
                    pinnedRevision = pinnedRevision,
                    state = "FAILED",
                    progress = 0f,
                    statusMessage = message,
                    errorMessage = message
                )
            )
        }
    }

    private fun updateProjectUiState(projectId: String, state: ActiveExportUiState) {
        val next = _exportsByProject.value.toMutableMap()
        next[projectId] = state
        _exportsByProject.value = next
    }

    private fun startForegroundServiceOnce(jobId: String, title: String, progressPct: Int, status: String) {
        runCatching {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ExportForegroundService.ACTION_START
                putExtra(ExportForegroundService.EXTRA_JOB_ID, jobId)
                putExtra(ExportForegroundService.EXTRA_TITLE, title)
                putExtra(ExportForegroundService.EXTRA_PROGRESS, progressPct)
                putExtra(ExportForegroundService.EXTRA_STATUS, status)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private fun stopForegroundServiceSafe() {
        runCatching {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ExportForegroundService.ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
