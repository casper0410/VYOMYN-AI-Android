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
    val schemaVersion: Int,
    val documentFilePath: String,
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
    indices = [Index(value = ["projectId", "revision"])]
)
data class ProjectSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val snapshotId: Long = 0,
    val projectId: String,
    val revision: Long,
    val filePath: String,
    val checksumSha256: String,
    val createdAtMs: Long,
    val verified: Boolean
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
    val operationType: String, // EXPORT, PROXY, AUDIO_EXTRACT, GHOST
    val state: String, // QUEUED, PREPARING, RUNNING, FINALIZING, COMPLETED, CANCELLATION_REQUESTED, CANCELLED, INTERRUPTED, WAITING_FOR_RESOURCES, WAITING_FOR_USER, FAILED
    val progress: Float,
    val statusMessage: String,
    val tempOutputPath: String?,
    val finalOutputPath: String?,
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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: ProjectSnapshotEntity): Long

    @Query("SELECT * FROM project_snapshots WHERE projectId = :projectId AND verified = 1 ORDER BY revision DESC, createdAtMs DESC")
    suspend fun getVerifiedSnapshotsForProject(projectId: String): List<ProjectSnapshotEntity>

    @Query("DELETE FROM project_snapshots WHERE snapshotId = :snapshotId")
    suspend fun deleteSnapshotById(snapshotId: Long)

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
    ) {
        upsertProject(project)
        insertSnapshot(snapshot)
    }
}

@Dao
interface ProcessingJobDao {
    @Query("SELECT * FROM processing_jobs ORDER BY updatedAtMs DESC")
    fun observeAllJobs(): Flow<List<ProcessingJobEntity>>

    @Query("SELECT * FROM processing_jobs WHERE jobId = :jobId LIMIT 1")
    fun observeJob(jobId: String): Flow<ProcessingJobEntity?>

    @Query("SELECT * FROM processing_jobs WHERE projectId = :projectId ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeLatestJobForProject(projectId: String): Flow<ProcessingJobEntity?>

    @Query("SELECT * FROM processing_jobs WHERE state IN ('QUEUED', 'PREPARING', 'RUNNING', 'FINALIZING', 'CANCELLATION_REQUESTED')")
    suspend fun getInFlightJobs(): List<ProcessingJobEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: ProcessingJobEntity)

    @Query(
        "UPDATE processing_jobs SET state = :state, progress = :progress, statusMessage = :statusMessage, " +
            "failureCategory = :failureCategory, failureDetail = :failureDetail, finalOutputPath = :finalOutputPath, " +
            "updatedAtMs = :updatedAtMs WHERE jobId = :jobId"
    )
    suspend fun updateJobState(
        jobId: String,
        state: String,
        progress: Float,
        statusMessage: String,
        failureCategory: String? = null,
        failureDetail: String? = null,
        finalOutputPath: String? = null,
        updatedAtMs: Long = System.currentTimeMillis()
    )
}

@Database(
    entities = [
        ProjectEntity::class,
        ProjectSnapshotEntity::class,
        ProjectFolderEntity::class,
        ProcessingJobEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class VyomynDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun processingJobDao(): ProcessingJobDao

    companion object {
        private const val DB_NAME = "vyomyn_ai_local.db"

        fun create(context: Context): VyomynDatabase {
            // Strictly NO fallbackToDestructiveMigration() per Astro & CI safety rules.
            return Room.databaseBuilder(
                context.applicationContext,
                VyomynDatabase::class.java,
                DB_NAME
            ).build()
        }
    }
}
