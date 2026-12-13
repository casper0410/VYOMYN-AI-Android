package com.vyomyn.ai

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.data.database.ExportRecordEntity
import com.vyomyn.ai.data.database.VyomynDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies real SQLite v1 -> v2 schema migration using the exact committed v1 schema DDL
 * from app/schemas/com.vyomyn.ai.data.database.VyomynDatabase/1.json (Audit B2, C1, C4, D3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomMigrationTest {

    private lateinit var context: Context
    private val dbName = "vyomyn_migration_test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration1To2_preservesAllV1Rows_addsV2ColumnsAndProjectExportsTable() = runBlocking {
        // 1. Seed a genuine v1 SQLite database using the exact committed 1.json DDL
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlite ->
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `projects` (" +
                    "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                    "`folderName` TEXT, `aspectRatio` TEXT NOT NULL, `durationUs` INTEGER NOT NULL, " +
                    "`estimatedSizeBytes` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `schemaVersion` INTEGER NOT NULL, " +
                    "`documentFilePath` TEXT NOT NULL, `thumbnailPath` TEXT, `lastExportedPath` TEXT, " +
                    "`hasMissingAssets` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `project_snapshots` (" +
                    "`snapshotId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` TEXT NOT NULL, " +
                    "`revision` INTEGER NOT NULL, `filePath` TEXT NOT NULL, `checksumSha256` TEXT NOT NULL, " +
                    "`createdAtMs` INTEGER NOT NULL, `verified` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_project_snapshots_projectId_revision` ON `project_snapshots` (`projectId`, `revision`)"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `project_folders` (`name` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, PRIMARY KEY(`name`))"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `processing_jobs` (" +
                    "`jobId` TEXT NOT NULL, `projectId` TEXT NOT NULL, `pinnedRevision` INTEGER NOT NULL, " +
                    "`operationType` TEXT NOT NULL, `state` TEXT NOT NULL, `progress` REAL NOT NULL, " +
                    "`statusMessage` TEXT NOT NULL, `tempOutputPath` TEXT, `finalOutputPath` TEXT, " +
                    "`failureCategory` TEXT, `failureDetail` TEXT, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`jobId`))"
            )
            sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_processing_jobs_projectId` ON `processing_jobs` (`projectId`)")
            sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_processing_jobs_state` ON `processing_jobs` (`state`)")
            sqlite.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            sqlite.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'd044d75f5c16bda0790781d91577da18')")

            // Populate real v1 user data
            sqlite.execSQL(
                "INSERT INTO `project_folders` (`name`, `createdAtMs`) VALUES ('Ranked', 1000)"
            )
            sqlite.execSQL(
                "INSERT INTO `projects` (`id`, `name`, `type`, `status`, `folderName`, `aspectRatio`, `durationUs`, " +
                    "`estimatedSizeBytes`, `revision`, `schemaVersion`, `documentFilePath`, `thumbnailPath`, `lastExportedPath`, " +
                    "`hasMissingAssets`, `createdAtMs`, `updatedAtMs`) VALUES (" +
                    "'p-v1-1', 'Tournament Clip', 'PRO_STUDIO', 'DRAFT', 'Ranked', '16:9', 12000000, " +
                    "4096, 4, 1, '/tmp/p-v1-1/document.json', NULL, NULL, 0, 1000, 2000)"
            )
            sqlite.execSQL(
                "INSERT INTO `project_snapshots` (`projectId`, `revision`, `filePath`, `checksumSha256`, `createdAtMs`, `verified`) " +
                    "VALUES ('p-v1-1', 4, '/tmp/p-v1-1/snap_4.json', 'abc123', 2000, 1)"
            )
            sqlite.execSQL(
                "INSERT INTO `processing_jobs` (`jobId`, `projectId`, `pinnedRevision`, `operationType`, `state`, `progress`, " +
                    "`statusMessage`, `tempOutputPath`, `finalOutputPath`, `failureCategory`, `failureDetail`, `createdAtMs`, `updatedAtMs`) " +
                    "VALUES ('job-v1-1', 'p-v1-1', 4, 'EXPORT', 'RUNNING', 0.4, 'Encoding...', '/tmp/part.mp4', NULL, NULL, NULL, 1500, 1900)"
            )
            sqlite.version = 1
        }

        // 2. Open via Room v2 with explicit MIGRATION_1_2 (no destructive migration!)
        val migratedDb = Room.databaseBuilder(context, VyomynDatabase::class.java, dbName)
            .addMigrations(VyomynDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        try {
            // 3. Verify all v1 rows survived intact
            val project = migratedDb.projectDao().getProjectById("p-v1-1")
            assertNotNull(project)
            assertEquals("Tournament Clip", project!!.name)
            assertEquals("Ranked", project.folderName)
            assertEquals(4L, project.revision)
            assertEquals(4L, project.commitSeq) // Backfilled from revision

            val snaps = migratedDb.projectDao().getVerifiedSnapshotsForProject("p-v1-1")
            assertEquals(1, snaps.size)
            assertEquals("abc123", snaps.first().checksumSha256)
            assertEquals(4L, snaps.first().commitSeq)

            val job = migratedDb.processingJobDao().getJobById("job-v1-1")
            assertNotNull(job)
            assertEquals("RUNNING", job!!.state)
            assertEquals(0L, job.stateSeq)

            // 4. Verify new v2 project_exports table works and cascades cleanly on delete
            migratedDb.projectDao().insertExportRecord(
                ExportRecordEntity(
                    exportId = "exp-v2-1",
                    projectId = "p-v1-1",
                    jobId = "job-v1-1",
                    snapshotId = 1L,
                    pinnedRevision = 4L,
                    pinnedCommitSeq = 4L,
                    projectNameAtExport = "Tournament Clip",
                    outputPath = "/tmp/out.mp4",
                    fileSizeBytes = 102400L,
                    durationUs = 12_000_000L,
                    width = 1920,
                    height = 1080,
                    fps = 60,
                    hasVideo = true,
                    hasAudio = true,
                    createdAtMs = 3000L
                )
            )
            val exports = migratedDb.projectDao().getExportsForProject("p-v1-1")
            assertEquals(1, exports.size)
            assertEquals("exp-v2-1", exports.first().exportId)

            migratedDb.projectDao().deleteProjectById("p-v1-1")
            assertTrue(migratedDb.projectDao().getExportsForProject("p-v1-1").isEmpty())
            assertTrue(migratedDb.projectDao().getVerifiedSnapshotsForProject("p-v1-1").isEmpty())
        } finally {
            migratedDb.close()
        }
    }
}
