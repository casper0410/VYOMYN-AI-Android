package com.vyomyn.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.data.database.ExportRecordEntity
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProjectPersistenceRecoveryTest {

    private lateinit var context: Context
    private lateinit var db: VyomynDatabase
    private lateinit var storage: ProjectStorageManager
    private lateinit var repo: ProjectRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, VyomynDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = ProjectStorageManager(context)
        repo = ProjectRepository(
            projectDao = db.projectDao(),
            jobDao = db.processingJobDao(),
            storage = storage,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun atomicSave_retainsAtLeastThreeRecoverySnapshots_andRecoversFromCorruptedPrimaryDocument() = runTest {
        var doc = ProjectDocument(id = "proj-recovery-1", name = "Scrim Highlight", revision = 1L)
        assertTrue(repo.commitProjectNow(doc).isSuccess)

        for (rev in 2L..5L) {
            doc = doc.copy(name = "Scrim Highlight r$rev", revision = rev)
            assertTrue(repo.commitProjectNow(doc).isSuccess)
        }

        val snapshots = db.projectDao().getVerifiedSnapshotsForProject(doc.id)
        assertEquals(ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS, snapshots.size)

        // Simulate abrupt crash corrupting primary document.json (D1)
        val primaryFile = storage.currentDocFile(doc.id)
        primaryFile.writeText("{ CORRUPTED_TRUNCATED_JSON")

        val recovered = repo.loadProjectDocument(doc.id)
        assertNotNull(recovered)
        assertEquals("Scrim Highlight r5", recovered!!.name)
        assertEquals(5L, recovered.revision)
    }

    @Test
    fun undoCommit_incrementsMonotonicCommitSeq_andSurvivesCorruptedPrimaryRecovery() = runTest {
        val rev1 = ProjectDocument(id = "proj-undo-1", name = "Rev One", revision = 1L)
        val rev2 = ProjectDocument(id = "proj-undo-1", name = "Rev Two", revision = 2L)
        val rev3 = ProjectDocument(id = "proj-undo-1", name = "Rev Three", revision = 3L)

        assertTrue(repo.commitProjectNow(rev1).isSuccess)
        assertTrue(repo.commitProjectNow(rev2).isSuccess)
        assertTrue(repo.commitProjectNow(rev3).isSuccess)

        // Undo back to rev2 (lower revision number, MUST get strictly higher commitSeq per Audit C4)
        assertTrue(repo.commitProjectNow(rev2).isSuccess)
        val entityAfterUndo = db.projectDao().getProjectById("proj-undo-1")
        assertNotNull(entityAfterUndo)
        assertTrue("commitSeq must exceed 3 after undo", entityAfterUndo!!.commitSeq > 3L)

        // Corrupt primary file and ensure recovery restores undone state (Rev Two), NOT Rev Three
        storage.currentDocFile("proj-undo-1").writeText("BROKEN")
        val recovered = repo.loadProjectDocument("proj-undo-1")
        assertNotNull(recovered)
        assertEquals("Rev Two", recovered!!.name)
        assertEquals(2L, recovered.revision)
    }

    @Test
    fun renameDuplicateMoveToFolderAndDeleteProject_deepCopiesManagedMediaWithoutSharedPaths() = runTest {
        // Create managed media file inside original project (Audit C2)
        val mediaFile = File(File(storage.managedMediaDir, "proj-crud-1").apply { mkdirs() }, "clip_managed.mp4").apply {
            writeText("managed-video-payload")
        }
        val asset = MediaAssetRef(
            id = "a-managed-1",
            displayName = "clip_managed.mp4",
            uriString = "content://media/video/99",
            managedCopyPath = mediaFile.absolutePath,
            kind = MediaAssetKind.VIDEO,
            durationUs = 4_000_000L
        )
        val base = ProjectDocument(
            id = "proj-crud-1",
            name = "Initial Montage",
            assets = listOf(asset),
            revision = 1L
        )
        assertTrue(repo.commitProjectNow(base).isSuccess)

        val renamed = repo.renameProject(base.id, "Rank Push Final").getOrThrow()
        assertEquals("Rank Push Final", renamed.name)

        val moved = repo.moveProjectToFolder(base.id, "Tournament").getOrThrow()
        assertEquals("Tournament", moved.folderName)

        // Duplicate project and delete original — duplicate's managed file MUST stay intact (Audit C2)
        val copy = repo.duplicateProject(base.id).getOrThrow()
        assertEquals("Rank Push Final (Copy)", copy.name)
        val copiedAssetPath = copy.assets.first().managedCopyPath
        assertNotNull(copiedAssetPath)
        assertTrue(copiedAssetPath != mediaFile.absolutePath)
        assertTrue(File(copiedAssetPath!!).exists())

        repo.deleteProject(base.id)
        assertNull(repo.loadProjectDocument(base.id))
        assertFalse(mediaFile.exists())
        assertTrue("Duplicate's deep-copied media must survive original deletion", File(copiedAssetPath).exists())
        assertEquals("managed-video-payload", File(copiedAssetPath).readText())
        assertEquals(1, repo.allProjects.first().size)
    }

    @Test
    fun casExportCompletion_neverOverwritesNewerEditsOrResurrectsDeletedProject() = runTest {
        val docV1 = ProjectDocument(id = "proj-cas-1", name = "Before Edit", revision = 1L)
        assertTrue(repo.commitProjectNow(docV1).isSuccess)

        val pinned = repo.pinSnapshotForExport(docV1).getOrThrow()
        assertEquals(1L, pinned.revision)

        // User edits & renames project while export is running
        val docV2 = docV1.copy(name = "Renamed During Export", revision = 2L)
        assertTrue(repo.commitProjectNow(docV2).isSuccess)

        // Export finishes for rev 1
        val recorded = repo.recordCompletedExport(
            projectId = docV1.id,
            jobId = "job-cas-1",
            snapshotId = pinned.snapshotId,
            pinnedRevision = pinned.revision,
            pinnedCommitSeq = pinned.commitSeq,
            projectNameAtExport = docV1.name,
            outputPath = "/tmp/export_v1.mp4",
            fileSizeBytes = 10_000L,
            width = 1920,
            height = 1080,
            fps = 60,
            durationUs = 3_000_000L,
            hasVideo = true,
            hasAudio = true
        )
        assertTrue(recorded)

        // Newer edit & name must remain intact (Audit C1)
        val reloaded = repo.loadProjectDocument(docV1.id)
        assertNotNull(reloaded)
        assertEquals("Renamed During Export", reloaded!!.name)
        assertEquals(2L, reloaded.revision)
        assertEquals(1, repo.getExportsForProject(docV1.id).size)

        // Now delete project and ensure late export completion NEVER resurrects it (Audit C1)
        repo.deleteProject(docV1.id)
        val lateRecorded = repo.recordCompletedExport(
            projectId = docV1.id,
            jobId = "job-cas-2",
            snapshotId = pinned.snapshotId,
            pinnedRevision = pinned.revision,
            pinnedCommitSeq = pinned.commitSeq,
            projectNameAtExport = docV1.name,
            outputPath = "/tmp/export_late.mp4",
            fileSizeBytes = 10_000L,
            width = 1920,
            height = 1080,
            fps = 60,
            durationUs = 3_000_000L,
            hasVideo = true,
            hasAudio = true
        )
        assertFalse(lateRecorded)
        assertNull(db.projectDao().getProjectById(docV1.id))
    }

    @Test
    fun activeTempLease_protectsActiveExportFromCacheCleanup() = runTest {
        val activeTmp = storage.createTempExportFile("job-leased-1").apply { writeText("active-bytes") }
        val staleTmp = storage.createTempExportFile("job-stale-1").apply { writeText("stale-bytes") }

        storage.acquireTempLease(activeTmp.absolutePath)
        try {
            storage.cleanupTempExports()
            assertTrue("Leased temp export file must survive cache clear", activeTmp.exists())
            assertFalse("Unleased temp export file should be cleaned", staleTmp.exists())
        } finally {
            storage.releaseTempLease(activeTmp.absolutePath)
        }
        storage.cleanupTempExports()
        assertFalse(activeTmp.exists())
    }

    @Test
    fun coalescedAutosave_flushesLatestPendingRevisionCleanly() = runBlocking {
        val asyncRepo = ProjectRepository(
            projectDao = db.projectDao(),
            jobDao = db.processingJobDao(),
            storage = storage,
            ioDispatcher = Dispatchers.IO
        )
        val base = ProjectDocument(id = "proj-auto-1", name = "Draft 1", revision = 1L)
        assertTrue(asyncRepo.commitProjectNow(base).isSuccess)

        // Rapidly schedule multiple revisions and flush (Audit C4)
        asyncRepo.scheduleAutosave(base.copy(name = "Draft 2", revision = 2L))
        asyncRepo.scheduleAutosave(base.copy(name = "Draft 3", revision = 3L))
        asyncRepo.scheduleAutosave(base.copy(name = "Draft 4 Final", revision = 4L))
        delay(50L)
        asyncRepo.flushPendingSave(base.id)

        val loaded = asyncRepo.loadProjectDocument(base.id)
        assertNotNull(loaded)
        assertEquals("Draft 4 Final", loaded!!.name)
        assertEquals(4L, loaded.revision)
    }

    @Test
    fun startupReconciliation_marksInterruptedInFlightJobsAndCleansTempFile() = runTest {
        val doc = ProjectDocument(id = "proj-job-1", name = "Crash Recovery Project", revision = 3L)
        assertTrue(repo.commitProjectNow(doc).isSuccess)

        val orphanTemp = storage.createTempExportFile("job-interrupted-1").apply {
            writeText("partial-mp4-bytes")
        }
        assertTrue(orphanTemp.exists())

        db.processingJobDao().upsertJob(
            ProcessingJobEntity(
                jobId = "job-interrupted-1",
                projectId = doc.id,
                pinnedRevision = 3L,
                operationType = "EXPORT",
                state = "RUNNING",
                stateSeq = 1L,
                progress = 0.62f,
                statusMessage = "Encoding...",
                tempOutputPath = orphanTemp.absolutePath,
                finalOutputPath = null,
                failureCategory = null,
                failureDetail = null,
                cancelReason = null,
                createdAtMs = 1_000L,
                updatedAtMs = 2_000L
            )
        )

        val reconciled = repo.reconcileInterruptedJobsOnStartup()
        assertEquals(1, reconciled)
        assertTrue(!File(orphanTemp.absolutePath).exists())

        val latestJob = db.processingJobDao().observeLatestJobForProject(doc.id).first()
        assertEquals("INTERRUPTED", latestJob?.state)
        assertEquals("PROCESS_INTERRUPTED", latestJob?.failureCategory)

        val projEntity = db.projectDao().getProjectById(doc.id)
        assertEquals(ProjectStatus.INTERRUPTED.name, projEntity?.status)
    }
}
