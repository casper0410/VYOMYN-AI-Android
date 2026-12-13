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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    val primaryDocPath: String,
    val checksumSha256: String
)

/**
 * Manages app-private local storage, atomic project snapshot writes, SHA-256 verification,
 * temp/project leases, isolated deep-copy duplication (C2), low-storage preflight, and bounded caches.
 * Never modifies or deletes original user media.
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

    /** Active file/directory paths leased by running exports/proxies so cache clears never delete in-use files (D6). */
    private val activeTempLeases = ConcurrentHashMap.newKeySet<String>()
    private val activeProjectLeases = ConcurrentHashMap<String, MutableSet<String>>()

    companion object {
        const val MIN_SAFE_SNAPSHOT_BYTES = 20L * 1024L * 1024L // 20 MB minimum headroom
        const val MIN_RECOVERY_SNAPSHOTS = 3
    }

    fun acquireTempLease(path: String) {
        activeTempLeases.add(File(path).canonicalPathOrAbs())
    }

    fun releaseTempLease(path: String) {
        activeTempLeases.remove(File(path).canonicalPathOrAbs())
    }

    fun isTempLeased(file: File): Boolean {
        val target = file.canonicalPathOrAbs()
        return activeTempLeases.any { leased -> target == leased || target.startsWith("$leased/") || leased.startsWith("$target/") }
    }

    fun acquireProjectLease(projectId: String, jobId: String) {
        activeProjectLeases.computeIfAbsent(projectId) { ConcurrentHashMap.newKeySet() }.add(jobId)
    }

    fun releaseProjectLease(projectId: String, jobId: String): Boolean {
        val set = activeProjectLeases[projectId] ?: return false
        set.remove(jobId)
        if (set.isEmpty()) {
            activeProjectLeases.remove(projectId)
            return true
        }
        return false
    }

    fun hasActiveProjectLease(projectId: String): Boolean =
        activeProjectLeases[projectId]?.isNotEmpty() == true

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
     * Atomically writes and verifies a project document snapshot (Audit D1):
     * 1. Checks available storage headroom so low storage can never corrupt the last valid snapshot.
     * 2. Serializes JSON and computes SHA-256 checksum.
     * 3. Writes to an immutable snapshot tmp file, flushes & fsyncs, reads back & verifies parsed doc + checksum.
     * 4. Promotes immutable snapshot file, then atomically writes & fsyncs primary `document.json`.
     */
    fun writeVerifiedDocumentSnapshot(doc: ProjectDocument): Result<SavedSnapshotInfo> {
        return runCatching {
            val encoded = json.encodeToString(doc)
            val bytes = encoded.toByteArray(Charsets.UTF_8)
            if (!hasEnoughStorage(bytes.size.toLong() * 3L, MIN_SAFE_SNAPSHOT_BYTES)) {
                throw IllegalStateException("Low device storage: cannot safely commit snapshot without risking data integrity.")
            }

            val dir = projectDir(doc.id)
            val token = UUID.randomUUID().toString().take(8)
            val snapshotTmp = File(dir, "snapshot_seq_${doc.commitSeq}_rev_${doc.revision}_$token.tmp")
            val snapshotFile = File(dir, "snapshot_seq_${doc.commitSeq}_rev_${doc.revision}_$token.json")

            try {
                FileOutputStream(snapshotTmp).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    fos.fd.sync()
                }

                // Re-read & deserialize from disk to verify byte integrity before promoting
                val readBackBytes = snapshotTmp.readBytes()
                val sha256 = sha256Hex(readBackBytes)
                require(sha256 == sha256Hex(bytes)) { "Snapshot write checksum mismatch for project ${doc.id}" }

                val verifiedDoc = json.decodeFromString<ProjectDocument>(readBackBytes.toString(Charsets.UTF_8))
                require(verifiedDoc.id == doc.id && verifiedDoc.revision == doc.revision && verifiedDoc.commitSeq == doc.commitSeq) {
                    "Snapshot verification mismatch for project ${doc.id}"
                }

                promoteAtomically(snapshotTmp, snapshotFile)

                // Atomically write & fsync primary document.json from the verified bytes
                val primaryTmp = File(dir, "document_$token.tmp")
                try {
                    FileOutputStream(primaryTmp).use { fos ->
                        fos.write(readBackBytes)
                        fos.flush()
                        fos.fd.sync()
                    }
                    promoteAtomically(primaryTmp, currentDocFile(doc.id))
                } finally {
                    if (primaryTmp.exists()) primaryTmp.delete()
                }

                SavedSnapshotInfo(
                    filePath = snapshotFile.absolutePath,
                    primaryDocPath = currentDocFile(doc.id).absolutePath,
                    checksumSha256 = sha256
                )
            } finally {
                if (snapshotTmp.exists()) snapshotTmp.delete()
            }
        }
    }

    fun readDocumentFromFile(filePath: String, expectedChecksum: String? = null): ProjectDocument? {
        return runCatching {
            val file = File(filePath)
            if (!file.exists() || !file.canRead() || file.length() == 0L) return null
            val bytes = file.readBytes()
            if (!expectedChecksum.isNullOrBlank() && sha256Hex(bytes) != expectedChecksum) {
                return null
            }
            json.decodeFromString<ProjectDocument>(bytes.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    /**
     * Deep-copies every project-owned managed media, voice-over, freeze frame, custom LUT,
     * custom font, and thumbnail into [targetProjectId]'s isolated private folder and returns
     * a fully remapped [ProjectDocument] (Audit C2). Deleting the source project afterward
     * leaves the duplicate 100% intact.
     */
    fun deepCopyProjectManagedFilesAndRemap(
        sourceDoc: ProjectDocument,
        targetProjectId: String
    ): Result<ProjectDocument> {
        val targetMediaDir = File(managedMediaDir, targetProjectId).apply { mkdirs() }
        val copiedPaths = mutableMapOf<String, String>()

        fun copyManagedIfExists(originalPath: String?, prefix: String): String? {
            if (originalPath.isNullOrBlank()) return null
            val src = File(originalPath)
            if (!src.exists() || !src.isFile || !src.canRead()) return originalPath
            val canonical = src.canonicalPathOrAbs()
            copiedPaths[canonical]?.let { return it }

            val ext = src.extension.ifBlank { "bin" }.replace(Regex("[^a-zA-Z0-9]"), "")
            val dest = File(targetMediaDir, "${prefix}_${UUID.randomUUID().toString().take(10)}.$ext")
            if (!hasEnoughStorage(src.length(), MIN_SAFE_SNAPSHOT_BYTES)) {
                throw IllegalStateException("Insufficient storage to duplicate project media (${src.name}).")
            }
            src.inputStream().use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.flush()
                    output.fd.sync()
                }
            }
            copiedPaths[canonical] = dest.absolutePath
            return dest.absolutePath
        }

        val sourcePrivateRoot = File(managedMediaDir, sourceDoc.id).canonicalPathOrAbs()

        return runCatching {
            val remappedAssets = sourceDoc.assets.map { asset ->
                val newManaged = copyManagedIfExists(asset.managedCopyPath, "asset")
                val uriParsed = runCatching { Uri.parse(asset.uriString) }.getOrNull()
                val newUriString = if (uriParsed?.scheme == "file" && uriParsed.path != null) {
                    val f = File(uriParsed.path!!)
                    val fCanon = f.canonicalPathOrAbs()
                    if (fCanon.startsWith(sourcePrivateRoot)) {
                        val copied = newManaged ?: copyManagedIfExists(f.absolutePath, "asset")
                        if (copied != null) Uri.fromFile(File(copied)).toString() else asset.uriString
                    } else {
                        asset.uriString
                    }
                } else {
                    asset.uriString
                }
                asset.copy(
                    uriString = newUriString,
                    managedCopyPath = newManaged
                )
            }

            val remappedVideoClips = sourceDoc.videoClips.map { clip ->
                val newFreeze = copyManagedIfExists(clip.freezeFrameImagePath, "freeze")
                val newLut = copyManagedIfExists(clip.colorGrade.customLutPath, "lut")
                clip.copy(
                    freezeFrameImagePath = newFreeze,
                    colorGrade = clip.colorGrade.copy(customLutPath = newLut)
                )
            }

            val remappedTextOverlays = sourceDoc.textOverlays.map { item ->
                val newFont = copyManagedIfExists(item.customFontPath, "font")
                item.copy(customFontPath = newFont)
            }

            val newThumb = copyManagedIfExists(sourceDoc.thumbnailPath, "thumb")

            sourceDoc.copy(
                id = targetProjectId,
                assets = remappedAssets,
                videoClips = remappedVideoClips,
                textOverlays = remappedTextOverlays,
                thumbnailPath = newThumb
            )
        }.onFailure {
            runCatching { targetMediaDir.deleteRecursively() }
        }
    }

    fun copyUriToManagedStorage(projectId: String, uri: Uri, extension: String): Result<File> {
        return runCatching {
            val projMediaDir = File(managedMediaDir, projectId).apply { mkdirs() }
            val safeExt = extension.ifBlank { "bin" }.replace(Regex("[^a-zA-Z0-9]"), "")
            val dest = File(projMediaDir, "media_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$safeExt")
            try {
                var totalBytes = 0L
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            totalBytes += read
                        }
                        output.flush()
                        output.fd.sync()
                    }
                } ?: throw IllegalStateException("Cannot open input stream for selected media.")
                if (totalBytes <= 0L) {
                    throw IllegalStateException("Selected media stream is empty.")
                }
                dest
            } catch (t: Throwable) {
                runCatching { dest.delete() }
                throw t
            }
        }
    }

    fun createTempExportFile(jobId: String): File =
        File(tempExportsDir, "export_tmp_$jobId.mp4")

    fun createTempWorkDir(jobId: String): File =
        File(tempExportsDir, "work_$jobId").apply { mkdirs() }

    /**
     * Uses the full sanitized job UUID so concurrent or rapid exports can never collide (Audit X5).
     */
    fun createFinalExportFile(projectName: String, jobId: String): File {
        val safeName = projectName
            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            .take(32)
            .ifBlank { "vyomyn_export" }
        val safeJob = jobId.replace(Regex("[^a-zA-Z0-9_\\-]"), "")
        return File(exportsDir, "${safeName}_$safeJob.mp4")
    }

    fun createVoiceOverFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "voiceover_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a")
    }

    fun createExtractedAudioFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "extracted_audio_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a")
    }

    fun createFreezeFrameFile(projectId: String): File {
        val dir = File(managedMediaDir, projectId).apply { mkdirs() }
        return File(dir, "freeze_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.png")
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
        tempExportsDir.listFiles()?.forEach { file ->
            if (!isTempLeased(file)) {
                file.deleteRecursively()
            }
        }
    }

    /**
     * Clears regenerable caches while protecting any active leased export/proxy temp files (Audit D6).
     */
    fun clearRegenerableCaches(): Long {
        var freed = 0L
        fun deleteIfNotLeased(dir: File) {
            dir.listFiles()?.forEach { child ->
                if (!isTempLeased(child)) {
                    val size = dirSize(child)
                    if (child.deleteRecursively()) {
                        freed += size
                    }
                }
            }
        }
        deleteIfNotLeased(thumbnailCacheDir)
        deleteIfNotLeased(waveformCacheDir)
        deleteIfNotLeased(proxyCacheDir)
        deleteIfNotLeased(tempExportsDir)
        return freed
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

    private fun promoteAtomically(src: File, dest: File) {
        if (!src.renameTo(dest)) {
            src.copyTo(dest, overwrite = true)
            src.delete()
        }
    }

    private fun File.canonicalPathOrAbs(): String =
        runCatching { canonicalPath }.getOrElse { absolutePath }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
