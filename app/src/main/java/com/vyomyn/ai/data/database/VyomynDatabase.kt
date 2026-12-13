package com.vyomyn.ai.data.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String, // MONTAGE or EDIT
    val status: String, // DRAFT, EXPORTED, INTERRUPTED
    val folderName: String?,
    val aspectRatio: String,
    val durationUs: Long,
    val estimatedSizeBytes: Long,
    val revision: Long,
    val commitSeq: Long = 1L,
    val schemaVersion: Int,
    val documentFilePath: String,
    val documentChecksumSha256: String = "",
    val thumbnailPath: String?,
    val lastExportedPath: String?,
    val hasMissingAssets: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(
    tableName = "project_snapshots",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["projectId", "revision"]), Index(value = ["projectId", "commitSeq"])]
)
data class ProjectSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val snapshotId: Long = 0,
    val projectId: String,
    val revision: Long,
    val commitSeq: Long = 1L,
    val filePath: String,
    val checksumSha256: String,
    val createdAtMs: Long,
    val verified: Boolean,
    val isPinned: Boolean = false
)

@Entity(
    tableName = "project_exports",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["projectId", "createdAtMs"])]
)
data class ExportRecordEntity(
    @PrimaryKey val exportId: String,
    val projectId: String,
    val jobId: String,
    val snapshotId: Long,
    val pinnedRevision: Long,
    val pinnedCommitSeq: Long,
    val projectNameAtExport: String,
    val outputPath: String,
    val fileSizeBytes: Long,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationUs: Long,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val createdAtMs: Long
)

@Entity(tableName = "project_folders")
data class ProjectFolderEntity(
    @PrimaryKey val name: String,
    val createdAtMs: Long
)

@Entity(
    tableName = "processing_jobs",
    indices = [Index(value = ["projectId"]), Index(value = ["state"])]
)
data class ProcessingJobEntity(
    @PrimaryKey val jobId: String,
    val projectId: String,
    val pinnedRevision: Long,
    val pinnedSnapshotId: Long = 0L,
    val pinnedCommitSeq: Long = 0L,
    val pinnedSnapshotPath: String? = null,
    val pinnedSnapshotChecksum: String? = null,
    val operationType: String, // EXPORT, PROXY, AUDIO_EXTRACT, GHOST
    val state: String, // QUEUED, PREPARING, RUNNING, FINALIZING, COMPLETED, CANCELLATION_REQUESTED, CANCELLED, INTERRUPTED, WAITING_FOR_RESOURCES, WAITING_FOR_USER, FAILED
    val stateSeq: Long = 0L,
    val progress: Float,
    val statusMessage: String,
    val tempOutputPath: String?,
    val finalOutputPath: String?,
    val cancelReason: String? = null,
    val failureCategory: String?,
    val failureDetail: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAtMs DESC")
    fun observeAllProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY updatedAtMs DESC LIMIT :limit")
    fun observeRecentProjects(limit: Int = 5): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    fun observeProject(projectId: String): Flow<ProjectEntity?>

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    suspend fun getProjectById(projectId: String): ProjectEntity?

    @Query("SELECT MAX(commitSeq) FROM project_snapshots WHERE projectId = :projectId")
    suspend fun getMaxSnapshotCommitSeq(projectId: String): Long?

    @Upsert
    suspend fun upsertProject(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun deleteProjectById(projectId: String)

    @Query("UPDATE projects SET name = :name, updatedAtMs = :updatedAtMs WHERE id = :projectId")
    suspend fun renameProject(projectId: String, name: String, updatedAtMs: Long)

    @Query("UPDATE projects SET folderName = :folderName, updatedAtMs = :updatedAtMs WHERE id = :projectId")
    suspend fun updateProjectFolder(projectId: String, folderName: String?, updatedAtMs: Long)

    @Query("UPDATE projects SET status = :status, updatedAtMs = :updatedAtMs WHERE id = :projectId")
    suspend fun updateProjectStatus(projectId: String, status: String, updatedAtMs: Long)

    /**
     * Compare-and-set export completion metadata update (Audit C1, D6):
     * Only marks project EXPORTED if the project still exists AND its commitSeq matches the
     * pinned snapshot commitSeq — never overwrites newer edits/renames and never resurrects
     * a deleted project.
     */
    @Query(
        "UPDATE projects SET status = 'EXPORTED', lastExportedPath = :outputPath, " +
            "estimatedSizeBytes = :outputSizeBytes, updatedAtMs = :updatedAtMs " +
            "WHERE id = :projectId AND commitSeq = :expectedCommitSeq"
    )
    suspend fun markExportCompletedMetadataIfCurrent(
        projectId: String,
        expectedCommitSeq: Long,
        outputPath: String,
        outputSizeBytes: Long,
        updatedAtMs: Long
    ): Int

    /**
     * Updates only lastExportedPath if the project still exists but has newer edits,
     * leaving status as DRAFT and preserving all newer edits/name intact (Audit C1).
     */
    @Query(
        "UPDATE projects SET lastExportedPath = :outputPath WHERE id = :projectId AND commitSeq != :expectedCommitSeq"
    )
    suspend fun updateLastExportedPathOnlyIfEdited(
        projectId: String,
        expectedCommitSeq: Long,
        outputPath: String
    ): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: ProjectSnapshotEntity): Long

    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId AND verified = 1 ORDER BY commitSeq DESC, snapshotId DESC")
    suspend fun getVerifiedSnapshotsForProject(projectId: String): List<ProjectSnapshotEntity>

    @Query("SELECT * FROM project_snapshots WHERE snapshotId = :snapshotId LIMIT 1")
    suspend fun getSnapshotById(snapshotId: Long): ProjectSnapshotEntity?

    @Query("UPDATE project_snapshots SET isPinned = :pinned WHERE snapshotId = :snapshotId")
    suspend fun setSnapshotPinned(snapshotId: Long, pinned: Boolean)

    @Query("DELETE FROM project_snapshots WHERE snapshotId = :snapshotId")
    suspend fun deleteSnapshotById(snapshotId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExportRecord(record: ExportRecordEntity)

    @Query("SELECT * FROM project_exports WHERE projectId = :projectId ORDER BY createdAtMs DESC")
    fun observeExportsForProject(projectId: String): Flow<List<ExportRecordEntity>>

    @Query("SELECT * FROM project_exports WHERE projectId = :projectId ORDER BY createdAtMs DESC")
    suspend fun getExportsForProject(projectId: String): List<ExportRecordEntity>

    @Query("SELECT * FROM project_folders ORDER BY name ASC")
    fun observeFolders(): Flow<List<ProjectFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFolder(folder: ProjectFolderEntity)

    @Query("DELETE FROM project_folders WHERE name = :name")
    suspend fun deleteFolder(name: String)

    @Transaction
    suspend fun upsertProjectWithSnapshot(
        project: ProjectEntity,
        snapshot: ProjectSnapshotEntity
    ): Long {
        upsertProject(project)
        return insertSnapshot(snapshot)
    }
}

@Dao
interface ProcessingJobDao {
    @Query("SELECT * FROM processing_jobs ORDER BY updatedAtMs DESC")
    fun observeAllJobs(): Flow<List<ProcessingJobEntity>>

    @Query("SELECT * FROM processing_jobs WHERE jobId = :jobId LIMIT 1")
    fun observeJob(jobId: String): Flow<ProcessingJobEntity?>

    @Query("SELECT * FROM processing_jobs WHERE jobId = :jobId LIMIT 1")
    suspend fun getJobById(jobId: String): ProcessingJobEntity?

    @Query("SELECT * FROM processing_jobs WHERE projectId = :projectId ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeLatestJobForProject(projectId: String): Flow<ProcessingJobEntity?>

    @Query(
        "SELECT * FROM processing_jobs WHERE state IN " +
            "('QUEUED', 'PREPARING', 'RUNNING', 'FINALIZING', 'CANCELLATION_REQUESTED', 'WAITING_FOR_RESOURCES', 'WAITING_FOR_USER')"
    )
    suspend fun getInFlightJobs(): List<ProcessingJobEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: ProcessingJobEntity)

    /**
     * Guarded monotonic state update (Audit D3):
     * Rejects stale/out-of-order progress writes and prevents overwriting terminal states
     * (COMPLETED, CANCELLED, FAILED).
     */
    @Query(
        "UPDATE processing_jobs SET state = :state, stateSeq = :stateSeq, progress = :progress, " +
            "statusMessage = :statusMessage, cancelReason = COALESCE(:cancelReason, cancelReason), " +
            "failureCategory = COALESCE(:failureCategory, failureCategory), " +
            "failureDetail = COALESCE(:failureDetail, failureDetail), " +
            "finalOutputPath = COALESCE(:finalOutputPath, finalOutputPath), " +
            "updatedAtMs = :updatedAtMs " +
            "WHERE jobId = :jobId AND state NOT IN ('COMPLETED', 'CANCELLED', 'FAILED') AND stateSeq < :stateSeq"
    )
    suspend fun updateJobStateIfNotTerminal(
        jobId: String,
        state: String,
        stateSeq: Long,
        progress: Float,
        statusMessage: String,
        cancelReason: String? = null,
        failureCategory: String? = null,
        failureDetail: String? = null,
        finalOutputPath: String? = null,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Int
}

@Database(
    entities = [
        ProjectEntity::class,
        ProjectSnapshotEntity::class,
        ExportRecordEntity::class,
        ProjectFolderEntity::class,
        ProcessingJobEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class VyomynDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun processingJobDao(): ProcessingJobDao

    companion object {
        private const val DB_NAME = "vyomyn_ai_local.db"

        /**
         * Explicit non-destructive migration from schema v1 (baseline) to v2 (Audit C1, C4, D1, D3, D4, B2).
         * Preserves every existing project, snapshot, folder, and job row without data loss.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `projects` ADD COLUMN `commitSeq` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `projects` ADD COLUMN `documentChecksumSha256` TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE `projects` SET `commitSeq` = `revision` WHERE `revision` > 1")

                db.execSQL("ALTER TABLE `project_snapshots` ADD COLUMN `commitSeq` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `project_snapshots` ADD COLUMN `isPinned` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `project_snapshots` SET `commitSeq` = `revision` WHERE `revision` > 1")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_snapshots_projectId_commitSeq` " +
                        "ON `project_snapshots` (`projectId`, `commitSeq`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project_exports` (" +
                        "`exportId` TEXT NOT NULL, " +
                        "`projectId` TEXT NOT NULL, " +
                        "`jobId` TEXT NOT NULL, " +
                        "`snapshotId` INTEGER NOT NULL, " +
                        "`pinnedRevision` INTEGER NOT NULL, " +
                        "`pinnedCommitSeq` INTEGER NOT NULL, " +
                        "`projectNameAtExport` TEXT NOT NULL, " +
                        "`outputPath` TEXT NOT NULL, " +
                        "`fileSizeBytes` INTEGER NOT NULL, " +
                        "`width` INTEGER NOT NULL, " +
                        "`height` INTEGER NOT NULL, " +
                        "`fps` INTEGER NOT NULL, " +
                        "`durationUs` INTEGER NOT NULL, " +
                        "`hasVideo` INTEGER NOT NULL, " +
                        "`hasAudio` INTEGER NOT NULL, " +
                        "`createdAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`exportId`), " +
                        "FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_exports_projectId_createdAtMs` " +
                        "ON `project_exports` (`projectId`, `createdAtMs`)"
                )

                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `pinnedSnapshotId` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `pinnedCommitSeq` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `pinnedSnapshotPath` TEXT")
                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `pinnedSnapshotChecksum` TEXT")
                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `stateSeq` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `processing_jobs` ADD COLUMN `cancelReason` TEXT")
            }
        }

        fun create(context: Context): VyomynDatabase {
            // Strictly NO destructive migration fallback per Astro & CI safety rules.
            return Room.databaseBuilder(
                context.applicationContext,
                VyomynDatabase::class.java,
                DB_NAME
            )
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
