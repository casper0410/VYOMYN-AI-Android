package com.vyomyn.ai.data.repository

import com.vyomyn.ai.data.database.ProcessingJobDao
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.database.ProjectDao
import com.vyomyn.ai.data.database.ProjectEntity
import com.vyomyn.ai.data.database.ProjectFolderEntity
import com.vyomyn.ai.data.database.ProjectSnapshotEntity
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface SaveState {
    data object Idle : SaveState
    data object Saving : SaveState
    data class Saved(val revision: Long, val timestampMs: Long) : SaveState
    data class Failed(val message: String, val unsavedRevision: Long) : SaveState
}

/**
 * Serialized per-project persistence repository implementing:
 * - Immediate commit for major completed operations
 * - Coalesced debounced autosave (650 ms debounce, max 2,000 ms outstanding window)
 * - Retention of >= 3 verified recovery snapshots per project
 * - Startup crash/interrupted job reconciliation
 * - Missing source media detection without discarding edits
 */
class ProjectRepository(
    private val projectDao: ProjectDao,
    private val jobDao: ProcessingJobDao,
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val persistenceScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val projectLocks = ConcurrentHashMap<String, Mutex>()
    private val pendingDocs = ConcurrentHashMap<String, ProjectDocument>()
    private val pendingSinceMs = ConcurrentHashMap<String, Long>()
    private val debounceJobs = ConcurrentHashMap<String, Job>()

    private val _saveState = MutableStateFlow<SaveState>(SaveState.Idle)
    val saveState: StateFlow<SaveState> = _saveState.asStateFlow()

    val allProjects: Flow<List<ProjectEntity>> = projectDao.observeAllProjects()
    val recentProjects: Flow<List<ProjectEntity>> = projectDao.observeRecentProjects(limit = 5)
    val folders: Flow<List<ProjectFolderEntity>> = projectDao.observeFolders()
    val allJobs: Flow<List<ProcessingJobEntity>> = jobDao.observeAllJobs()

    fun observeProject(projectId: String): Flow<ProjectEntity?> = projectDao.observeProject(projectId)

    fun observeLatestJob(projectId: String): Flow<ProcessingJobEntity?> =
        jobDao.observeLatestJobForProject(projectId)

    private fun lockFor(projectId: String): Mutex =
        projectLocks.computeIfAbsent(projectId) { Mutex() }

    /**
     * Reconciles interrupted background jobs on startup and cleans orphaned temporary exports.
     */
    suspend fun reconcileInterruptedJobsOnStartup(): Int = withContext(ioDispatcher) {
        val inFlight = jobDao.getInFlightJobs()
        val now = System.currentTimeMillis()
        inFlight.forEach { job ->
            job.tempOutputPath?.let { path ->
                runCatching { File(path).delete() }
            }
            jobDao.updateJobState(
                jobId = job.jobId,
                state = "INTERRUPTED",
                progress = job.progress,
                statusMessage = "Interrupted when app terminated — ready to restart from revision ${job.pinnedRevision}",
                failureCategory = "PROCESS_INTERRUPTED",
                failureDetail = "App process stopped before export completed. Original project is intact.",
                updatedAtMs = now
            )
            val proj = projectDao.getProjectById(job.projectId)
            if (proj != null && proj.status != ProjectStatus.EXPORTED.name) {
                projectDao.updateProjectStatus(job.projectId, ProjectStatus.INTERRUPTED.name, now)
            }
        }
        inFlight.size
    }

    /**
     * Schedules a debounced autosave for continuous slider/drag edits (650 ms debounce, max 2 s ceiling).
     */
    fun scheduleAutosave(doc: ProjectDocument) {
        pendingDocs[doc.id] = doc
        val firstPending = pendingSinceMs.putIfAbsent(doc.id, System.currentTimeMillis()) ?: System.currentTimeMillis()
        val elapsed = System.currentTimeMillis() - firstPending

        if (elapsed >= 2_000L) {
            debounceJobs.remove(doc.id)?.cancel()
            persistenceScope.launch {
                flushPendingSave(doc.id)
            }
            return
        }

        debounceJobs.remove(doc.id)?.cancel()
        debounceJobs[doc.id] = persistenceScope.launch {
            delay(650L)
            flushPendingSave(doc.id)
        }
    }

    /**
     * Flushes any pending autosave immediately (called on backgrounding, project close, or export start).
     */
    suspend fun flushPendingSave(projectId: String): Result<ProjectDocument> {
        debounceJobs.remove(projectId)?.cancel()
        val pending = pendingDocs[projectId] ?: return Result.failure(NoSuchElementException("No pending changes"))
        return commitProjectNow(pending)
    }

    suspend fun flushAllPendingSaves() {
        val ids = pendingDocs.keys.toList()
        ids.forEach { id ->
            runCatching { flushPendingSave(id) }
        }
    }

    /**
     * Immediately persists a project document with atomic snapshot verification + Room transaction.
     * On failure, preserves pending state in memory and exposes SaveState.Failed truthfully.
     */
    suspend fun commitProjectNow(doc: ProjectDocument): Result<ProjectDocument> = withContext(ioDispatcher) {
        lockFor(doc.id).withLock {
            _saveState.value = SaveState.Saving
            val writeResult = storage.writeVerifiedDocumentSnapshot(doc)
            if (writeResult.isFailure) {
                val err = writeResult.exceptionOrNull()?.message ?: "Unable to write project snapshot"
                pendingDocs[doc.id] = doc
                _saveState.value = SaveState.Failed(err, doc.revision)
                return@withContext Result.failure(writeResult.exceptionOrNull() ?: IllegalStateException(err))
            }

            val savedInfo = writeResult.getOrThrow()
            val entity = doc.toEntity(storage.currentDocFile(doc.id).absolutePath)
            val snapshotEntity = ProjectSnapshotEntity(
                projectId = doc.id,
                revision = doc.revision,
                filePath = savedInfo.filePath,
                checksumSha256 = savedInfo.checksumSha256,
                createdAtMs = System.currentTimeMillis(),
                verified = true
            )

            return@withContext try {
                projectDao.upsertProjectWithSnapshot(entity, snapshotEntity)
                pruneOldSnapshots(doc.id)
                pendingDocs.remove(doc.id)
                pendingSinceMs.remove(doc.id)
                _saveState.value = SaveState.Saved(doc.revision, System.currentTimeMillis())
                Result.success(doc)
            } catch (t: Throwable) {
                pendingDocs[doc.id] = doc
                _saveState.value = SaveState.Failed(t.message ?: "Database commit failed", doc.revision)
                Result.failure(t)
            }
        }
    }

    /**
     * Loads a project document, verifying active document or falling back automatically to the latest
     * checksum-verified recovery snapshot if process death occurred mid-write. Also refreshes missing asset status.
     */
    suspend fun loadProjectDocument(projectId: String): ProjectDocument? = withContext(ioDispatcher) {
        // Return in-memory unsaved revision if present so no edits are lost on rotation/re-entry
        pendingDocs[projectId]?.let { return@withContext verifyAssetAvailability(it) }

        val entity = projectDao.getProjectById(projectId) ?: return@withContext null
        val primary = storage.readDocumentFromFile(entity.documentFilePath)
        val recovered = primary ?: recoverFromLatestValidSnapshot(projectId) ?: return@withContext null
        verifyAssetAvailability(recovered)
    }

    private suspend fun recoverFromLatestValidSnapshot(projectId: String): ProjectDocument? {
        val snapshots = projectDao.getVerifiedSnapshotsForProject(projectId)
        for (snap in snapshots) {
            val doc = storage.readDocumentFromFile(snap.filePath, snap.checksumSha256)
            if (doc != null) return doc
        }
        return null
    }

    private fun verifyAssetAvailability(doc: ProjectDocument): ProjectDocument {
        val checkedAssets = doc.assets.map { asset ->
            val accessible = storage.isUriOrFileAccessible(asset.uriString, asset.managedCopyPath)
            asset.copy(isMissing = !accessible)
        }
        return if (checkedAssets != doc.assets) {
            doc.copy(assets = checkedAssets)
        } else {
            doc
        }
    }

    private suspend fun pruneOldSnapshots(projectId: String) {
        val snapshots = projectDao.getVerifiedSnapshotsForProject(projectId)
        if (snapshots.size <= ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS) return
        val toRemove = snapshots.drop(ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS)
        toRemove.forEach { snap ->
            runCatching { File(snap.filePath).delete() }
            projectDao.deleteSnapshotById(snap.snapshotId)
        }
    }

    suspend fun renameProject(projectId: String, newName: String): Result<ProjectDocument> = withContext(ioDispatcher) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Project name cannot be empty"))
        val doc = loadProjectDocument(projectId)
            ?: return@withContext Result.failure(NoSuchElementException("Project not found"))
        val updated = doc.copy(
            name = trimmed,
            revision = doc.revision + 1L,
            updatedAtMs = System.currentTimeMillis()
        )
        commitProjectNow(updated)
    }

    suspend fun moveProjectToFolder(projectId: String, folderName: String?): Result<ProjectDocument> = withContext(ioDispatcher) {
        val cleaned = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleaned != null) {
            projectDao.insertFolder(ProjectFolderEntity(cleaned, System.currentTimeMillis()))
        }
        val doc = loadProjectDocument(projectId)
            ?: return@withContext Result.failure(NoSuchElementException("Project not found"))
        val updated = doc.copy(
            folderName = cleaned,
            revision = doc.revision + 1L,
            updatedAtMs = System.currentTimeMillis()
        )
        commitProjectNow(updated)
    }

    suspend fun createFolder(folderName: String) = withContext(ioDispatcher) {
        val cleaned = folderName.trim()
        if (cleaned.isNotEmpty()) {
            projectDao.insertFolder(ProjectFolderEntity(cleaned, System.currentTimeMillis()))
        }
    }

    suspend fun duplicateProject(projectId: String): Result<ProjectDocument> = withContext(ioDispatcher) {
        val original = loadProjectDocument(projectId)
            ?: return@withContext Result.failure(NoSuchElementException("Project not found"))
        val now = System.currentTimeMillis()
        val copyDoc = original.copy(
            id = UUID.randomUUID().toString(),
            name = "${original.name} (Copy)",
            status = ProjectStatus.DRAFT,
            createdAtMs = now,
            updatedAtMs = now,
            revision = 1L,
            lastExportedPath = null,
            lastExportedSizeBytes = 0L
        )
        commitProjectNow(copyDoc)
    }

    suspend fun deleteProject(projectId: String) = withContext(ioDispatcher) {
        lockFor(projectId).withLock {
            debounceJobs.remove(projectId)?.cancel()
            pendingDocs.remove(projectId)
            pendingSinceMs.remove(projectId)
            projectDao.deleteProjectById(projectId)
            storage.deleteProjectPrivateData(projectId)
        }
    }

    private fun ProjectDocument.toEntity(docPath: String): ProjectEntity {
        val sizeEstimate = if (lastExportedSizeBytes > 0L) {
            lastExportedSizeBytes
        } else {
            assets.sumOf { it.sizeBytes }.takeIf { it > 0L }
                ?: exportSettings.estimateOutputBytes(totalDurationUs)
        }
        return ProjectEntity(
            id = id,
            name = name,
            type = type.name,
            status = status.name,
            folderName = folderName,
            aspectRatio = aspectRatio.name,
            durationUs = totalDurationUs,
            estimatedSizeBytes = sizeEstimate,
            revision = revision,
            schemaVersion = schemaVersion,
            documentFilePath = docPath,
            thumbnailPath = thumbnailPath,
            lastExportedPath = lastExportedPath,
            hasMissingAssets = hasMissingAssets,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs
        )
    }
}
