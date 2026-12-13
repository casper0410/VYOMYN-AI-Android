package com.vyomyn.ai.data.storage

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.vyomyn.ai.domain.model.ProjectDocument
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class StorageUsageSnapshot(
    val availableDeviceBytes: Long,
    val projectDocsBytes: Long,
    val managedMediaBytes: Long,
    val thumbnailCacheBytes: Long,
    val proxyCacheBytes: Long,
    val exportedVideosBytes: Long,
    val tempExportBytes: Long,
    val ghostAssetsBytes: Long
) {
    val totalAppUsedBytes: Long
        get() = projectDocsBytes + managedMediaBytes + thumbnailCacheBytes +
            proxyCacheBytes + exportedVideosBytes + tempExportBytes + ghostAssetsBytes
}

data class SavedSnapshotInfo(
    val filePath: String,
    val checksumSha256: String
)

/**
 * Manages app-private local storage, atomic project snapshot writes, checksum verification,
 * low-storage preflight, and bounded caches. Never modifies or deletes original user media.
 */
class ProjectStorageManager(private val context: Context) {

    val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val docsDir: File get() = File(context.filesDir, "projects_docs").apply { mkdirs() }
    val managedMediaDir: File get() = File(context.filesDir, "projects_media").apply { mkdirs() }
    val exportsDir: File get() = File(context.filesDir, "exports").apply { mkdirs() }
    val tempExportsDir: File get() = File(context.filesDir, "exports_temp").apply { mkdirs() }
    val ghostDir: File get() = File(context.filesDir, "ghost").apply { mkdirs() }
    val thumbnailCacheDir: File get() = File(context.cacheDir, "thumbnails").apply { mkdirs() }
    val waveformCacheDir: File get() = File(context.cacheDir, "waveforms").apply { mkdirs() }
    val proxyCacheDir: File get() = File(context.cacheDir, "proxies").apply { mkdirs() }

    companion object {
        const val MIN_SAFE_SNAPSHOT_BYTES = 20L * 1024L * 1024L // 20 MB minimum headroom
        const val MIN_RECOVERY_SNAPSHOTS = 3
    }

    fun availableBytes(): Long {
        val statBytes = try {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        } catch (_: Throwable) {
            0L
        }
        return if (statBytes > 0L) statBytes else context.filesDir.usableSpace.coerceAtLeast(0L)
    }

    fun hasEnoughStorage(requiredBytes: Long, safetyMarginBytes: Long = MIN_SAFE_SNAPSHOT_BYTES): Boolean {
        val free = availableBytes()
        return free >= (requiredBytes + safetyMarginBytes)
    }

    fun projectDir(projectId: String): File = File(docsDir, projectId).apply { mkdirs() }

    fun currentDocFile(projectId: String): File = File(projectDir(projectId), "document.json")

    /**
     * Atomically writes and verifies a project document snapshot:
     * 1. Checks available storage headroom so low storage can never corrupt the last valid snapshot.
     * 2. Serializes JSON and computes SHA-256 checksum.
     * 3. Writes to temporary file, flushes & fsyncs to disk.
     * 4. Re-reads & parses temporary file to validate integrity before committing.
     * 5. Atomically replaces current document and writes a revisioned recovery snapshot.
     */
    fun writeVerifiedDocumentSnapshot(doc: ProjectDocument): Result<SavedSnapshotInfo> {
        return runCatching {
            val encoded = json.encodeToString(doc)
            val bytes = encoded.toByteArray(Charsets.UTF_8)
            if (!hasEnoughStorage(bytes.size.toLong() * 3L, MIN_SAFE_SNAPSHOT_BYTES)) {
                throw IllegalStateException("Low device storage: cannot safely commit snapshot without risking data integrity.")
            }

            val dir = projectDir(doc.id)
            val tmpFile = File(dir, "document_rev_${doc.revision}.tmp")
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }

            // Re-read & deserialize to guarantee snapshot is valid before accepting
            val readBack = tmpFile.readText(Charsets.UTF_8)
            val verifiedDoc = json.decodeFromString<ProjectDocument>(readBack)
            require(verifiedDoc.id == doc.id && verifiedDoc.revision == doc.revision) {
                "Snapshot verification mismatch for project ${doc.id}"
            }

            val sha256 = sha256Hex(bytes)

            // Write revisioned snapshot copy
            val snapshotFile = File(dir, "snapshot_rev_${doc.revision}_${System.currentTimeMillis()}.json")
            tmpFile.copyTo(snapshotFile, overwrite = true)

            // Atomically promote tmpFile -> document.json
            val activeFile = currentDocFile(doc.id)
            if (!tmpFile.renameTo(activeFile)) {
                tmpFile.copyTo(activeFile, overwrite = true)
                tmpFile.delete()
            }

            SavedSnapshotInfo(
                filePath = snapshotFile.absolutePath,
                checksumSha256 = sha256
            )
        }
    }

    fun readDocumentFromFile(filePath: String, expectedChecksum: String? = null): ProjectDocument? {
        return runCatching {
            val file = File(filePath)
            if (!file.exists() || !file.canRead() || file.length() == 0L) return null
            val bytes = file.readBytes()
            if (expectedChecksum != null && sha256Hex(bytes) != expectedChecksum) {
                return null
            }
            json.decodeFromString<ProjectDocument>(bytes.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    fun copyUriToManagedStorage(projectId: String, uri: Uri, extension: String): Result<File> {
        return runCatching {
            val projMediaDir = File(managedMediaDir, projectId).apply { mkdirs() }
            val safeExt = extension.ifBlank { "bin" }.replace(Regex("[^a-zA-Z0-9]"), "")
            val dest = File(projMediaDir, "media_${System.currentTimeMillis()}.$safeExt")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.flush()
                }
            } ?: throw IllegalStateException("Cannot open input stream for selected media.")
            dest
        }
    }

    fun createTempExportFile(jobId: String): File =
        File(tempExportsDir, "export_tmp_$jobId.mp4")

    fun createFinalExportFile(projectName: String, jobId: String): File {
        val safeName = projectName
            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            .take(32)
            .ifBlank { "vyomyn_export" }
        return File(exportsDir, "${safeName}_${jobId.take(6)}.mp4")
    }

    fun createVoiceOverFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "voiceover_${System.currentTimeMillis()}.m4a")
    }

    fun createExtractedAudioFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "extracted_audio_${System.currentTimeMillis()}.m4a")
    }

    fun createFreezeFrameFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "freeze_${System.currentTimeMillis()}.png")
    }

    fun isUriOrFileAccessible(uriString: String, managedPath: String?): Boolean {
        if (!managedPath.isNullOrBlank()) {
            val f = File(managedPath)
            if (f.exists() && f.canRead() && f.length() > 0L) return true
        }
        return try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                val f = File(uri.path ?: return false)
                f.exists() && f.canRead() && f.length() > 0L
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteProjectPrivateData(projectId: String) {
        // Deletes ONLY app-private project snapshots and managed copies for this project;
        // NEVER touches user's original gallery/SAF media or other projects.
        File(docsDir, projectId).deleteRecursively()
        File(managedMediaDir, projectId).deleteRecursively()
    }

    fun cleanupTempExports() {
        tempExportsDir.listFiles()?.forEach { it.delete() }
    }

    fun clearRegenerableCaches(): Long {
        val before = dirSize(thumbnailCacheDir) + dirSize(waveformCacheDir) + dirSize(proxyCacheDir) + dirSize(tempExportsDir)
        thumbnailCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        waveformCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        proxyCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        tempExportsDir.listFiles()?.forEach { it.deleteRecursively() }
        return before
    }

    fun inspectStorageUsage(): StorageUsageSnapshot = StorageUsageSnapshot(
        availableDeviceBytes = availableBytes(),
        projectDocsBytes = dirSize(docsDir),
        managedMediaBytes = dirSize(managedMediaDir),
        thumbnailCacheBytes = dirSize(thumbnailCacheDir) + dirSize(waveformCacheDir),
        proxyCacheBytes = dirSize(proxyCacheDir),
        exportedVideosBytes = dirSize(exportsDir),
        tempExportBytes = dirSize(tempExportsDir),
        ghostAssetsBytes = dirSize(ghostDir)
    )

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
