package com.vyomyn.ai.media.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class ExportValidationResult(
    val isValid: Boolean,
    val fileSizeBytes: Long = 0L,
    val durationUs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val errorReason: String? = null
)

/**
 * Validates exported MP4 files before publishing so partial or corrupted temporary files
 * are never exposed as completed exports. Also publishes safely via MediaStore IS_PENDING.
 */
object ExportOutputValidator {

    suspend fun validateFile(file: File): ExportValidationResult = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canRead() || file.length() <= 1024L) {
            return@withContext ExportValidationResult(
                isValid = false,
                errorReason = "Exported file is empty or missing."
            )
        }

        var hasVideo = false
        var hasAudio = false
        var durationUs = 0L
        var width = 0
        var height = 0

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
        } catch (t: Throwable) {
            return@withContext ExportValidationResult(
                isValid = false,
                errorReason = "Container stream inspection failed: ${t.message}"
            )
        } finally {
            runCatching { extractor.release() }
        }

        if (durationUs <= 0L) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
            } catch (_: Throwable) {
            } finally {
                runCatching { retriever.release() }
            }
        }

        if (!hasVideo || width <= 0 || height <= 0) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                errorReason = "Validated output contains no playable video stream."
            )
        }

        ExportValidationResult(
            isValid = true,
            fileSizeBytes = file.length(),
            durationUs = durationUs,
            width = width,
            height = height,
            hasVideoTrack = hasVideo,
            hasAudioTrack = hasAudio
        )
    }

    /**
     * Publishes a validated local export into MediaStore (Movies/VYOMYN AI) using IS_PENDING
     * so incomplete writes are never visible to gallery apps.
     */
    suspend fun saveToGalleryMediaStore(
        context: Context,
        sourceFile: File,
        displayName: String
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) { "Export file does not exist." }
            val safeFileName = displayName
                .replace(Regex("[^a-zA-Z0-9_\\- ]"), "_")
                .trim()
                .ifBlank { "VYOMYN_Export" } + ".mp4"

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeFileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VYOMYN AI")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore rejected gallery output entry.")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                        out.flush()
                    }
                } ?: throw IllegalStateException("Cannot open gallery output stream.")

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val completeValues = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, completeValues, null, null)
                }
                uri
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }
    }
}
