package com.vyomyn.ai.processing.jobs

import android.content.Context
import android.content.Intent
import android.os.Build
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.core.performance.UiWorkloadMode
import com.vyomyn.ai.data.database.ProcessingJobDao
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import com.vyomyn.ai.media.export.ExportBackendOutcome
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.processing.service.ExportForegroundService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

data class ActiveExportUiState(
    val jobId: String? = null,
    val projectId: String? = null,
    val state: String = "IDLE",
    val progress: Float = 0f,
    val statusMessage: String = "",
    val outputPath: String? = null,
    val outputSizeBytes: Long = 0L,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null
) {
    val isRunning: Boolean
        get() = state in setOf("QUEUED", "PREPARING", "RUNNING", "FINALIZING", "CANCELLATION_REQUESTED")
}

/**
 * Coordinates durable, single-concurrency background exports with immutable pinned revisions,
 * storage preflight, foreground service notification, immediate cancellation (< 250ms state update),
 * thermal critical interruption, and output validation.
 */
class ExportCoordinator(
    private val context: Context,
    private val projectRepository: ProjectRepository,
    private val jobDao: ProcessingJobDao,
    private val storage: ProjectStorageManager,
    private val exportBackend: MediaExportBackend,
    private val resourcePolicyManager: ResourcePolicyManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var runningJob: Job? = null

    private val _activeExport = MutableStateFlow(ActiveExportUiState())
    val activeExport: StateFlow<ActiveExportUiState> = _activeExport.asStateFlow()

    init {
        // React automatically to critical thermal pressure by safely interrupting heavy background export
        scope.launch {
            resourcePolicyManager.policy.collect { snapshot ->
                if (snapshot.shouldInterruptHeavyBackgroundWork && _activeExport.value.isRunning) {
                    interruptForThermalProtection()
                }
            }
        }
    }

    fun startExport(doc: ProjectDocument): String {
        // Default to one active heavy export per Astro Section 11.2
        if (_activeExport.value.isRunning) {
            return _activeExport.value.jobId ?: ""
        }

        val jobId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val tempFile = storage.createTempExportFile(jobId)
        val finalFile = storage.createFinalExportFile(doc.name, jobId)

        runningJob = scope.launch {
            // Pin immutable revision by flushing & committing project first
            projectRepository.commitProjectNow(doc)

            val estBytes = doc.exportSettings.estimateOutputBytes(doc.totalDurationUs)
            if (!storage.hasEnoughStorage(estBytes)) {
                val msg = "Insufficient device storage for estimated export size (${estBytes / (1024 * 1024)} MB required)."
                recordFailedJob(jobId, doc, tempFile.absolutePath, "LOW_STORAGE", msg, now)
                return@launch
            }

            val initialEntity = ProcessingJobEntity(
                jobId = jobId,
                projectId = doc.id,
                pinnedRevision = doc.revision,
                operationType = "EXPORT",
                state = "PREPARING",
                progress = 0.01f,
                statusMessage = "Preparing export (rev ${doc.revision})...",
                tempOutputPath = tempFile.absolutePath,
                finalOutputPath = null,
                failureCategory = null,
                failureDetail = null,
                createdAtMs = now,
                updatedAtMs = now
            )
            jobDao.upsertJob(initialEntity)
            _activeExport.value = ActiveExportUiState(
                jobId = jobId,
                projectId = doc.id,
                state = "PREPARING",
                progress = 0.01f,
                statusMessage = initialEntity.statusMessage
            )

            resourcePolicyManager.setUiWorkload(UiWorkloadMode.BACKGROUND_EXPORT)
            startForegroundServiceSafe(jobId, doc.name, 1, "Preparing export...")

            val outcome = exportBackend.exportProject(
                doc = doc,
                tempOutputFile = tempFile,
                finalOutputFile = finalFile,
                onProgress = { progress, message ->
                    val phase = if (progress >= 0.94f) "FINALIZING" else "RUNNING"
                    _activeExport.value = _activeExport.value.copy(
                        state = phase,
                        progress = progress,
                        statusMessage = message
                    )
                    scope.launch {
                        jobDao.updateJobState(jobId, phase, progress, message)
                    }
                    startForegroundServiceSafe(jobId, doc.name, (progress * 100).toInt(), message)
                }
            )

            stopForegroundServiceSafe()
            resourcePolicyManager.setUiWorkload(UiWorkloadMode.IDLE_STATIC)

            when (outcome) {
                is ExportBackendOutcome.Success -> {
                    jobDao.updateJobState(
                        jobId = jobId,
                        state = "COMPLETED",
                        progress = 1f,
                        statusMessage = "Export complete",
                        finalOutputPath = outcome.outputFile.absolutePath
                    )
                    val updatedDoc = doc.copy(
                        status = ProjectStatus.EXPORTED,
                        lastExportedPath = outcome.outputFile.absolutePath,
                        lastExportedSizeBytes = outcome.validation.fileSizeBytes,
                        revision = doc.revision + 1L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    projectRepository.commitProjectNow(updatedDoc)
                    _activeExport.value = ActiveExportUiState(
                        jobId = jobId,
                        projectId = doc.id,
                        state = "COMPLETED",
                        progress = 1f,
                        statusMessage = "Export complete",
                        outputPath = outcome.outputFile.absolutePath,
                        outputSizeBytes = outcome.validation.fileSizeBytes,
                        warnings = outcome.warnings
                    )
                }
                ExportBackendOutcome.Cancelled -> {
                    runCatching { tempFile.delete() }
                    jobDao.updateJobState(
                        jobId = jobId,
                        state = "CANCELLED",
                        progress = _activeExport.value.progress,
                        statusMessage = "Export cancelled — project preserved"
                    )
                    _activeExport.value = _activeExport.value.copy(
                        state = "CANCELLED",
                        statusMessage = "Export cancelled — original media and project intact"
                    )
                }
                is ExportBackendOutcome.Failure -> {
                    runCatching { tempFile.delete() }
                    recordFailedJob(jobId, doc, tempFile.absolutePath, outcome.category, outcome.message, now)
                }
            }
        }
        return jobId
    }

    /**
     * Immediately acknowledges cancellation in job state (<= 250ms), signals backend, and cleans up.
     */
    fun cancelActiveExport() {
        val current = _activeExport.value
        val jobId = current.jobId ?: return
        if (!current.isRunning) return

        _activeExport.value = current.copy(
            state = "CANCELLATION_REQUESTED",
            statusMessage = "Cancelling export & releasing codecs..."
        )
        scope.launch {
            jobDao.updateJobState(
                jobId = jobId,
                state = "CANCELLATION_REQUESTED",
                progress = current.progress,
                statusMessage = "Cancelling export..."
            )
        }
        exportBackend.cancelActiveExport()
    }

    fun resetExportUiState() {
        if (!_activeExport.value.isRunning) {
            _activeExport.value = ActiveExportUiState()
        }
    }

    private fun interruptForThermalProtection() {
        val current = _activeExport.value
        val jobId = current.jobId ?: return
        exportBackend.cancelActiveExport()
        scope.launch {
            jobDao.updateJobState(
                jobId = jobId,
                state = "WAITING_FOR_RESOURCES",
                progress = current.progress,
                statusMessage = "Paused for device thermal protection — project safely preserved",
                failureCategory = "THERMAL_CRITICAL",
                failureDetail = "Export interrupted automatically to protect device thermals."
            )
        }
        _activeExport.value = current.copy(
            state = "WAITING_FOR_RESOURCES",
            statusMessage = "Interrupted for thermal safety. Restart export once device cools.",
            errorMessage = "Device reached critical thermal threshold. Your project revision is intact."
        )
        stopForegroundServiceSafe()
    }

    private suspend fun recordFailedJob(
        jobId: String,
        doc: ProjectDocument,
        tempPath: String,
        category: String,
        message: String,
        createdAtMs: Long
    ) {
        jobDao.upsertJob(
            ProcessingJobEntity(
                jobId = jobId,
                projectId = doc.id,
                pinnedRevision = doc.revision,
                operationType = "EXPORT",
                state = "FAILED",
                progress = _activeExport.value.progress,
                statusMessage = message,
                tempOutputPath = tempPath,
                finalOutputPath = null,
                failureCategory = category,
                failureDetail = message,
                createdAtMs = createdAtMs,
                updatedAtMs = System.currentTimeMillis()
            )
        )
        _activeExport.value = ActiveExportUiState(
            jobId = jobId,
            projectId = doc.id,
            state = "FAILED",
            progress = 0f,
            statusMessage = message,
            errorMessage = message
        )
    }

    private fun startForegroundServiceSafe(jobId: String, title: String, progressPct: Int, status: String) {
        runCatching {
            val intent = Intent(context, ExportForegroundService::class.java).apply {
                action = ExportForegroundService.ACTION_UPDATE_PROGRESS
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
