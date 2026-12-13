package com.vyomyn.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.data.database.ProcessingJobEntity
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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

        // Commit 4 revisions so snapshot pruning retains >= 3 verified snapshots
        for (rev in 2L..5L) {
            doc = doc.copy(name = "Scrim Highlight r$rev", revision = rev)
            assertTrue(repo.commitProjectNow(doc).isSuccess)
        }

        val snapshots = db.projectDao().getVerifiedSnapshotsForProject(doc.id)
        assertEquals(ProjectStorageManager.MIN_RECOVERY_SNAPSHOTS, snapshots.size)

        // Simulate abrupt crash corrupting primary document.json
        val primaryFile = storage.currentDocFile(doc.id)
        primaryFile.writeText("{ CORRUPTED_TRUNCATED_JSON")

        // Loading must automatically fall back to latest checksum-verified snapshot
        val recovered = repo.loadProjectDocument(doc.id)
        assertNotNull(recovered)
        assertEquals("Scrim Highlight r5", recovered!!.name)
        assertEquals(5L, recovered.revision)
    }

    @Test
    fun renameDuplicateMoveToFolderAndDeleteProject_persistAcrossRepository() = runTest {
        val base = ProjectDocument(id = "proj-crud-1", name = "Initial Montage", revision = 1L)
        assertTrue(repo.commitProjectNow(base).isSuccess)

        val renamed = repo.renameProject(base.id, "Rank Push Final").getOrThrow()
        assertEquals("Rank Push Final", renamed.name)

        val moved = repo.moveProjectToFolder(base.id, "Tournament").getOrThrow()
        assertEquals("Tournament", moved.folderName)

        val copy = repo.duplicateProject(base.id).getOrThrow()
        assertEquals("Rank Push Final (Copy)", copy.name)
        assertEquals(2, repo.allProjects.first().size)

        repo.deleteProject(base.id)
        assertNull(repo.loadProjectDocument(base.id))
        assertEquals(1, repo.allProjects.first().size)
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
                progress = 0.62f,
                statusMessage = "Encoding...",
                tempOutputPath = orphanTemp.absolutePath,
                finalOutputPath = null,
                failureCategory = null,
                failureDetail = null,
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
