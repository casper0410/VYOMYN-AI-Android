package com.vyomyn.ai.data.repository

import com.vyomyn.ai.data.database.ExportRecordEntity
import com.vyomyn.ai.data.database.ProcessingJobDao
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.database.ProjectDao
import com.vyomyn.ai.data.database.ProjectEntity
import com.vyomyn.ai.data.database.ProjectFolderEntity
import com.vyomyn.ai.data.database.ProjectSnapshotEntity
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import kotlinx.coroutines.CompletableDeferred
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
import java.util.concurrent.atomic.AtomicLong

sealed interface SaveState {
    data object Idle : SaveState
    data object Saving : SaveState
    data class Saved(val revision: Long, val timestampMs: Long) : SaveState
    data class Failed(val message: String, val unsavedRevision: Long) : SaveState
}

/**
 * Immutable pinned snapshot passed to background export jobs so concurrent user edits,
 * renames, or project deletion cannot corrupt the export or be overwritten upon completion (Audit C1, D4).
 */
data class PinnedExportSnapshot(
    val snapshotId: Long,
    val revision: Long,
    val commitSeq: Long,
    val filePath: String,
    val checksumSha256: String,
    val committedDoc: ProjectDocument
)

/**
 * Serialized per-project persistence repository implementing:
 * - Single supervised per-project writer loop with immutable generation tokens (C4)
 * - Strictly monotonic commitSeq on every commit including undo/redo so undo is never overridden on recovery (C4)
 * - Coalesced debounced autosave (650 ms debounce, max 2,000 ms ceiling) where timer cancellation never cancels active writes (C4)
 * - Retention of >= 3 unpinned verified recovery snapshots per project + pinned export snapshots (C1, D1)
 * - Checksum verification on primary document load with automatic recovery fallback (D1)
 * - Isolated deep-copy project duplication remapping all managed files (C2)
 * - Compare-and-set export completion records that never overwrite newer edits or resurrect deleted projects (C1, D6)
 */
class ProjectRepository(
    private val projectDao: ProjectDao,
    private val jobDao: ProcessingJobDao,
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private data class PendingEntry(
        val generation: Long,
        val doc: ProjectDocument
    )

    private val persistenceScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val projectLocks = ConcurrentHashMap<String, Mutex>()
    private val pendingEntries = ConcurrentHashMap<String, PendingEntry>()
    private val generationCounters = ConcurrentHashMap<String, AtomicLong>()
    private val commitSeqCounters = ConcurrentHashMap<String, AtomicLong>()
    private val pendingSinceMs = ConcurrentHashMap<String, Long>()
    private val debounceTimerJobs = ConcurrentHashMap<String, Job>()
    private val activeDrainJobs = ConcurrentHashMap<String, Job>()
    private val deletedProjects = ConcurrentHashMap.newKeySet<String>()
    private val deferredCleanupProjects = ConcurrentHashMap.newKeySet<String>()

    private val _saveState = MutableStateFlow<SaveState>(SaveState.Idle)
    val saveState: StateFlow<SaveState> = _saveState.asStateFlow()

    val allProjects: Flow<List<ProjectEntity>> = projectDao.observeAllProjects()
    val recentProjects: Flow<List<ProjectEntity>> = projectDao.observeRecentProjects(limit = 5)
    val folders: Flow<List<ProjectFolderEntity>> = projectDao.observeFolders()
    val allJobs: Flow<List<ProcessingJobEntity>> = jobDao.observeAllJobs()

    fun observeProject(projectId: String): Flow<ProjectEntity?> = projectDao.observeProject(projectId)

    fun observeLatestJob(projectId: String): Flow<ProcessingJobEntity?> =
        jobDao.observeLatestJobForProject(projectId)

    fun observeExportsForProject(projectId: String): Flow<List<ExportRecordEntity>> =
        projectDao.observeExportsForProject(projectId)

    suspend fun getExportsForProject(projectId: String): List<ExportRecordEntity> = withContext(ioDispatcher) {
        projectDao.getExportsForProject(projectId)
    }

    private fun lockFor(projectId: String): Mutex =
        projectLocks.computeIfAbsent(projectId) { Mutex() }

    private fun nextGeneration(projectId: String): Long =
        generationCounters.computeIfAbsent(projectId) { AtomicLong(0L) }.incrementAndGet()

    private suspend fun allocateNextCommitSeq(projectId: String, docCommitSeq: Long, docRevision: Long): Long {
        val counter = commitSeqCounters.computeIfAbsent(projectId) { AtomicLong(0L) }
        val dbProjectSeq = projectDao.getProjectById(projectId)?.commitSeq ?: 0L
        val dbSnapSeq = projectDao.getMaxSnapshotCommitSeq(projectId) ?: 0L
        val baseline = maxOf(counter.get(), dbProjectSeq, dbSnapSeq, docCommitSeq, docRevision - 1L)
        var current = counter.get()
        while (current < baseline) {
            if (counter.compareAndSet(current, baseline)) break
            current = counter.get()
        }
        return counter.incrementAndGet()
    }

    /**
     * Reconciles interrupted & waiting background jobs on startup and cleans unleased orphaned temporary exports (Audit D4).
     */
    suspend fun reconcileInterruptedJobsOnStartup(): Int = withContext(ioDispatcher) {
        val inFlight = jobDao.getInFlightJobs()
        val now = System.currentTimeMillis()
        inFlight.forEach { job ->
            job.tempOutputPath?.let { path ->
                val f = File(path)
                if (!storage.isTempLeased(f)) {
                    runCatching { f.deleteRecursively() }
                }
            }
            val nextSeq = job.stateSeq + 1L
            jobDao.updateJobStateIfNotTerminal(
                jobId = job.jobId,
                state = "INTERRUPTED",
                stateSeq = nextSeq,
                progress = job.progress,
                statusMessage = "Interrupted when app stopped — ready to restart from revision ${job.pinnedRevision}",
                failureCategory = if (job.state == "WAITING_FOR_RESOURCES") "THERMAL_INTERRUPTED" else "PROCESS_INTERRUPTED",
                failureDetail = "App process stopped before export completed. Original project is intact.",
                updatedAtMs = now
            )
            val proj = projectDao.getProjectById(job.projectId)
            if (proj != null && proj.status != ProjectStatus.EXPORTED.name) {
                projectDao.updateProjectStatus(job.projectId, ProjectStatus.INTERRUPTED.name, now)
            }
        }
        storage.cleanupTempExports()
        inFlight.size
    }

    /**
     * Schedules a coalesced debounced autosave (650 ms debounce, max 2,000 ms ceiling).
     * Cancels ONLY the debounce timer — NEVER cancels an active disk/DB commit, and never drops
     * newer edits that arrive while a slower write is in flight (Audit C4).
     */
    fun scheduleAutosave(doc: ProjectDocument) {
        if (deletedProjects.contains(doc.id)) return
        val gen = nextGeneration(doc.id)
        pendingEntries[doc.id] = PendingEntry(gen, doc)
        val firstPending = pendingSinceMs.putIfAbsent(doc.id, System.currentTimeMillis()) ?: System.currentTimeMillis()
        val elapsed = System.currentTimeMillis() - firstPending

        debounceTimerJobs.remove(doc.id)?.cancel()
        if (elapsed >= 2_000L) {
            triggerDrain(doc.id)
            return
        }

        debounceTimerJobs[doc.id] = persistenceScope.launch {
            delay(650L)
            triggerDrain(doc.id)
        }
    }

    private fun triggerDrain(projectId: String) {
        val existing = activeDrainJobs[projectId]
        if (existing != null && existing.isActive) {
            // The active drain loop re-checks pendingEntries before exiting, so no lost updates.
            return
        }
        val job = persistenceScope.launch {
            drainPendingLoop(projectId)
        }
        activeDrainJobs[projectId] = job
    }

    private suspend fun drainPendingLoop(projectId: String) {
        while (true) {
            val entry = pendingEntries[projectId] ?: break
            val result = commitEntrySerialized(entry.doc, expectedPendingGen = entry.generation)
            if (result.isFailure) {
                // Keep pending entry intact so next retry/flush can recover
                break
            }
            val latest = pendingEntries[projectId]
            if (latest == null || latest.generation == entry.generation) {
                break
            }
        }
    }

    /**
     * Flushes any pending autosave immediately (called on backgrounding, project close, or export start).
     */
    suspend fun flushPendingSave(projectId: String): Result<ProjectDocument> = withContext(ioDispatcher) {
        debounceTimerJobs.remove(projectId)?.cancel()
        val pending = pendingEntries[projectId]
            ?: return@withContext Result.failure(NoSuchElementException("No pending changes"))
        var lastResult: Result<ProjectDocument> = Result.failure(IllegalStateException("Flush did not run"))
        while (true) {
            val current = pendingEntries[projectId] ?: break
            lastResult = commitEntrySerialized(current.doc, expectedPendingGen = current.generation)
            if (lastResult.isFailure) return@withContext lastResult
            val after = pendingEntries[projectId]
            if (after == null || after.generation == current.generation) break
        }
        lastResult
    }

    suspend fun flushAllPendingSaves() {
        val ids = pendingEntries.keys.toList()
        ids.forEach { id ->
            runCatching { flushPendingSave(id) }
        }
    }

    /**
     * Immediately persists a project document with atomic snapshot verification + Room transaction,
     * serialized through the per-project lock with monotonic commitSeq (Audit C4, D1, D6).
     */
    suspend fun commitProjectNow(doc: ProjectDocument): Result<ProjectDocument> = withContext(ioDispatcher) {
        debounceTimerJobs.remove(doc.id)?.cancel()
        deletedProjects.remove(doc.id)
        val gen = nextGeneration(doc.id)
        pendingEntries[doc.id] = PendingEntry(gen, doc)
        val deferred = CompletableDeferred<Result<ProjectDocument>>()
        val result = commitEntrySerialized(doc, expectedPendingGen = gen)
        deferred.complete(result)
        // If newer edits arrived while we wrote, ensure drain runs so they aren't stranded
        if (pendingEntries.containsKey(doc.id)) {
            triggerDrain(doc.id)
        }
        deferred.await()
    }

    private suspend fun commitEntrySerialized(
        rawDoc: ProjectDocument,
        expectedPendingGen: Long?
    ): Result<ProjectDocument> = withContext(ioDispatcher) {
        lockFor(rawDoc.id).withLock {
            if (deletedProjects.contains(rawDoc.id)) {
                pendingEntries.remove(rawDoc.id)
                pendingSinceMs.remove(rawDoc.id)
                return@withContext Result.failure(IllegalStateException("Project was deleted"))
            }

            _saveState.value = SaveState.Saving
            val nextSeq = allocateNextCommitSeq(rawDoc.id, rawDoc.commitSeq, rawDoc.revision)
            // Any new edit after an export clears stale EXPORTED status back to DRAFT (Audit D6)
            val normalizedStatus = if (
                rawDoc.status == ProjectStatus.EXPORTED &&
                rawDoc.lastExportedRevision != null &&
                rawDoc.revision != rawDoc.lastExportedRevision
            ) {
                ProjectStatus.DRAFT
            } else {
                rawDoc.status
            }

            val docToCommit = rawDoc.copy(
                commitSeq = nextSeq,
                status = normalizedStatus,
                updatedAtMs = System.currentTimeMillis()
            )

            val writeResult = storage.writeVerifiedDocumentSnapshot(docToCommit)
            if (writeResult.isFailure) {
                val err = writeResult.exceptionOrNull()?.message ?: "Unable to write project snapshot"
                _saveState.value = SaveState.Failed(err, docToCommit.revision)
                return@withContext Result.failure(writeResult.exceptionOrNull() ?: IllegalStateException(err))
            }

            val savedInfo = writeResult.getOrThrow()
            val entity = docToCommit.toEntity(savedInfo.primaryDocPath, savedInfo.checksumSha256)
            val snapshotEntity = ProjectSnapshotEntity(
                projectId = docToCommit.id,
                revision = docToCommit.revision,
                commitSeq = docToCommit.commitSeq,
                filePath = savedInfo.filePath,
                checksumSha256 = savedInfo.checksumSha256,
                createdAtMs = System.currentTimeMillis(),
                verified = true,
                isPinned = false
            )

            return@withContext try {
                projectDao.upsertProjectWithSnapshot(entity, snapshotEntity)
                pruneOldSnapshots(docToCommit.id)
                // Remove pending entry ONLY if no newer generation arrived while we were writing (Audit C4)
                if (expectedPendingGen != null) {
                    pendingEntries.compute(docToCommit.id) { _, existing ->
                        if (existing != null && existing.generation == expectedPendingGen) null else existing
                    }
                    if (!pendingEntries.containsKey(docToCommit.id)) {
                        pendingSinceMs.remove(docToCommit.id)
                    }
                }
                _saveState.value = SaveState.Saved(docToCommit.revision, System.currentTimeMillis())
                Result.success(docToCommit)
            } catch (t: Throwable) {
                _saveState.value = SaveState.Failed(t.message ?: "Database commit failed", docToCommit.revision)
                Result.failure(t)
            }
        }
    }

    /**
     * Commits & pins an immutable snapshot for a background export job (Audit C1, D4).
     * Pinned snapshots are never pruned while the export job is active.
     */
    /** Auto Studio must never create a fresh revision or silently pick a newer snapshot. */
    suspend fun pinPreview(doc: ProjectDocument): Result<PinnedExportSnapshot> = withContext(ioDispatcher) {
        lockFor(doc.id).withLock {
            runCatching {
                check(!pendingEntries.containsKey(doc.id) && !deletedProjects.contains(doc.id))
                val snap = checkNotNull(projectDao.getVerifiedSnapshotsForProject(doc.id).maxByOrNull { it.commitSeq })
                check(snap.commitSeq == doc.commitSeq && snap.revision == doc.revision &&
                    loadPinnedSnapshotDocument(snap.filePath, snap.checksumSha256) == doc) {
                    "Project changed since preview. Reopen the latest revision."
                }
                projectDao.setSnapshotPinned(snap.snapshotId, true)
                PinnedExportSnapshot(snap.snapshotId, doc.revision, doc.commitSeq, snap.filePath, snap.checksumSha256, doc)
            }
        }
    }

    suspend fun pinSnapshotForExport(doc: ProjectDocument): Result<PinnedExportSnapshot> = withContext(ioDispatcher) {
        val committedResult = commitProjectNow(doc)
        if (committedResult.isFailure) {
            return@withContext Result.failure(
                committedResult.exceptionOrNull() ?: IllegalStateException("Failed to commit export snapshot")
            )
        }
        val committed = committedResult.getOrThrow()
        lockFor(committed.id).withLock {
            val latestSnap = projectDao.getVerifiedSnapshotsForProject(committed.id)
                .firstOrNull { it.commitSeq == committed.commitSeq }
                ?: return@withContext Result.failure(IllegalStateException("Pinned snapshot not found in database"))

            if (latestSnap.revision != committed.revision ||
                loadPinnedSnapshotDocument(latestSnap.filePath, latestSnap.checksumSha256) != committed) {
                return@withContext Result.failure(IllegalStateException("Export snapshot identity mismatch"))
            }
            projectDao.setSnapshotPinned(latestSnap.snapshotId, true)
            Result.success(
                PinnedExportSnapshot(
                    snapshotId = latestSnap.snapshotId,
                    revision = committed.revision,
                    commitSeq = committed.commitSeq,
                    filePath = latestSnap.filePath,
                    checksumSha256 = latestSnap.checksumSha256,
                    committedDoc = committed
                )
            )
        }
    }

    suspend fun unpinSnapshot(projectId: String, snapshotId: Long) = withContext(ioDispatcher) {
        if (snapshotId <= 0L) return@withContext
        lockFor(projectId).withLock {
            runCatching {
                projectDao.setSnapshotPinned(snapshotId, false)
                pruneOldSnapshots(projectId)
            }
        }
    }

    /**
     * Records a completed export immutably in `project_exports` and updates project metadata
     * via compare-and-set ONLY if the project still exists and has NOT been edited/renamed
     * since the export started (Audit C1, D6). Never resurrects deleted projects.
     */
    suspend fun recordCompletedExport(
        projectId: String,
        jobId: String,
        snapshotId: Long,
        pinnedRevision: Long,
        pinnedCommitSeq: Long,
        projectNameAtExport: String,
        outputPath: String,
        fileSizeBytes: Long,
        width: Int,
        height: Int,
        fps: Int,
        durationUs: Long,
        hasVideo: Boolean,
        hasAudio: Boolean
    ): Boolean = withContext(ioDispatcher) {
        lockFor(projectId).withLock {
            if (deletedProjects.contains(projectId)) return@withContext false
            val existingProject = projectDao.getProjectById(projectId) ?: return@withContext false

            val now = System.currentTimeMillis()
            projectDao.insertExportRecord(
                ExportRecordEntity(
                    exportId = UUID.randomUUID().toString(),
                    projectId = projectId,
                    jobId = jobId,
                    snapshotId = snapshotId,
                    pinnedRevision = pinnedRevision,
                    pinnedCommitSeq = pinnedCommitSeq,
                    projectNameAtExport = projectNameAtExport,
                    outputPath = outputPath,
                    fileSizeBytes = fileSizeBytes,
                    width = width,
                    height = height,
                    fps = fps,
                    durationUs = durationUs,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    createdAtMs = now
                )
            )

            // Compare-and-set: only mark EXPORTED if head commitSeq still equals pinnedCommitSeq.
            // If user edited or renamed the project during export, keep their newer head untouched!
            val updatedExact = projectDao.markExportCompletedMetadataIfCurrent(
                projectId = projectId,
                expectedCommitSeq = pinnedCommitSeq,
                outputPath = outputPath,
                outputSizeBytes = fileSizeBytes,
                updatedAtMs = now
            )
            if (updatedExact == 0 && existingProject.commitSeq != pinnedCommitSeq) {
                projectDao.updateLastExportedPathOnlyIfEdited(
                    projectId = projectId,
                    expectedCommitSeq = pinnedCommitSeq,
                    outputPath = outputPath
                )
            }
            true
        }
    }

    /**
     * Loads a project document, verifying primary `document.json` against its stored SHA-256
     * checksum (Audit D1) and falling back automatically to the latest verified recovery snapshot
     * ordered by monotonic `commitSeq DESC, snapshotId DESC` (Audit C4).
     */
    suspend fun loadProjectDocument(projectId: String): ProjectDocument? = withContext(ioDispatcher) {
        if (deletedProjects.contains(projectId)) return@withContext null
        pendingEntries[projectId]?.let { return@withContext verifyAssetAvailability(it.doc) }

        val entity = projectDao.getProjectById(projectId) ?: return@withContext null
        val expectedChecksum = entity.documentChecksumSha256.takeIf { it.isNotBlank() }
        val primary = storage.readDocumentFromFile(entity.documentFilePath, expectedChecksum)
        val recovered = primary ?: recoverFromLatestValidSnapshot(projectId) ?: return@withContext null
        verifyAssetAvailability(recovered)
    }

    fun loadPinnedSnapshotDocument(snapshotPath: String, expectedChecksum: String?): ProjectDocument? {
        return storage.readDocumentFromFile(snapshotPath, expectedChecksum)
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
        val unpinned = snapshots.filterNot { it.isPinned }
        if (unpinned.size <= ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS) return
        val toRemove = unpinned.drop(ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS)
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

    /**
     * Duplicates a project with full isolation: deep-copies every project-owned managed file
     * (media, voice-overs, freeze frames, custom LUTs, custom fonts, thumbnails) into the clone's
     * own storage directory and remaps all paths before committing (Audit C2).
     */
    suspend fun duplicateProject(projectId: String): Result<ProjectDocument> = withContext(ioDispatcher) {
        val original = loadProjectDocument(projectId)
            ?: return@withContext Result.failure(NoSuchElementException("Project not found"))
        val targetId = UUID.randomUUID().toString()
        val remappedResult = storage.deepCopyProjectManagedFilesAndRemap(original, targetId)
        if (remappedResult.isFailure) {
            return@withContext Result.failure(
                remappedResult.exceptionOrNull() ?: IllegalStateException("Unable to copy project media")
            )
        }
        val now = System.currentTimeMillis()
        val copyDoc = remappedResult.getOrThrow().copy(
            id = targetId,
            name = "${original.name} (Copy)",
            status = ProjectStatus.DRAFT,
            createdAtMs = now,
            updatedAtMs = now,
            revision = 1L,
            commitSeq = 1L,
            lastExportedPath = null,
            lastExportedSizeBytes = 0L,
            lastExportedRevision = null
        )
        val commitRes = commitProjectNow(copyDoc)
        if (commitRes.isFailure) {
            runCatching { storage.deleteProjectPrivateData(targetId) }
        }
        commitRes
    }

    suspend fun deleteProject(projectId: String) = withContext(ioDispatcher) {
        lockFor(projectId).withLock {
            deletedProjects.add(projectId)
            debounceTimerJobs.remove(projectId)?.cancel()
            pendingEntries.remove(projectId)
            pendingSinceMs.remove(projectId)
            projectDao.deleteProjectById(projectId)
            if (storage.hasActiveProjectLease(projectId)) {
                // Defer disk deletion until the active export releases its lease
                deferredCleanupProjects.add(projectId)
            } else {
                storage.deleteProjectPrivateData(projectId)
            }
        }
    }

    fun onProjectLeaseReleased(projectId: String) {
        if (deferredCleanupProjects.remove(projectId) && !storage.hasActiveProjectLease(projectId)) {
            persistenceScope.launch {
                storage.deleteProjectPrivateData(projectId)
            }
        }
    }

    private fun ProjectDocument.toEntity(docPath: String, checksumSha256: String): ProjectEntity {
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
            commitSeq = commitSeq,
            schemaVersion = schemaVersion,
            documentFilePath = docPath,
            documentChecksumSha256 = checksumSha256,
            thumbnailPath = thumbnailPath,
            lastExportedPath = lastExportedPath,
            hasMissingAssets = hasMissingAssets,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs
        )
    }
}
