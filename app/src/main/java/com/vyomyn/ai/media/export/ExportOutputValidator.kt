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
import kotlin.math.abs

data class ExportValidationResult(
    val isValid: Boolean,
    val fileSizeBytes: Long = 0L,
    val durationUs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val decodedFrameCheckCount: Int = 0,
    val errorReason: String? = null
)

/**
 * Validates exported MP4 files before publishing so partial, truncated, dimension-mismatched,
 * audio-missing, or undecodable outputs are never exposed as completed exports (Audit X4, X5).
 * Also publishes safely via MediaStore IS_PENDING and verifies update row count == 1.
 */
object ExportOutputValidator {

    suspend fun validateFile(
        file: File,
        expectedWidth: Int = 0,
        expectedHeight: Int = 0,
        expectedDurationUs: Long = 0L,
        expectAudioTrack: Boolean = false,
        verifyDecodedFrames: Boolean = true
    ): ExportValidationResult = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canRead() || file.length() <= 1024L) {
            return@withContext ExportValidationResult(
                isValid = false,
                errorReason = "Exported file is empty or missing."
            )
        }

        var hasVideo = false
        var hasAudio = false
        var durationUs = 0L
        var rawWidth = 0
        var rawHeight = 0
        var rotation = 0

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    rawWidth = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    rawHeight = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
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

        var decodedCount = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            if (durationUs <= 0L) {
                durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
            }
            if (rotation == 0) {
                rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            }
            if (verifyDecodedFrames && hasVideo && durationUs > 0L) {
                val samplePoints = listOf(
                    0L,
                    (durationUs / 2L).coerceAtLeast(0L),
                    (durationUs - 100_000L).coerceAtLeast(0L)
                ).distinct()
                for (pt in samplePoints) {
                    val bmp = runCatching {
                        retriever.getScaledFrameAtTime(pt, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                    }.getOrNull()
                    if (bmp != null) {
                        decodedCount++
                        bmp.recycle()
                    }
                }
            }
        } catch (_: Throwable) {
            // Retriever may throw on incomplete streams; caught by duration/frame checks below
        } finally {
            runCatching { retriever.release() }
        }

        val visibleW = if (rotation == 90 || rotation == 270) rawHeight else rawWidth
        val visibleH = if (rotation == 90 || rotation == 270) rawWidth else rawHeight

        if (!hasVideo || visibleW <= 0 || visibleH <= 0) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                errorReason = "Validated output contains no playable video stream."
            )
        }

        if (durationUs <= 0L) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                width = visibleW,
                height = visibleH,
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                errorReason = "Validated output has zero or invalid duration."
            )
        }

        if (expectedWidth > 0 && expectedHeight > 0 && (visibleW != expectedWidth || visibleH != expectedHeight)) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                durationUs = durationUs,
                width = visibleW,
                height = visibleH,
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                errorReason = "Exported dimensions (${visibleW}×${visibleH}) do not match requested ${expectedWidth}×${expectedHeight}."
            )
        }

        if (expectedDurationUs > 0L) {
            val toleranceUs = maxOf(750_000L, (expectedDurationUs * 0.15).toLong())
            if (abs(durationUs - expectedDurationUs) > toleranceUs) {
                return@withContext ExportValidationResult(
                    isValid = false,
                    fileSizeBytes = file.length(),
                    durationUs = durationUs,
                    width = visibleW,
                    height = visibleH,
                    hasVideoTrack = hasVideo,
                    hasAudioTrack = hasAudio,
                    errorReason = "Exported duration (${durationUs / 1000} ms) deviates from timeline duration (${expectedDurationUs / 1000} ms)."
                )
            }
        }

        if (expectAudioTrack && !hasAudio) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                durationUs = durationUs,
                width = visibleW,
                height = visibleH,
                hasVideoTrack = hasVideo,
                hasAudioTrack = false,
                errorReason = "Expected audio track is missing from exported MP4."
            )
        }

        if (verifyDecodedFrames && decodedCount == 0) {
            return@withContext ExportValidationResult(
                isValid = false,
                fileSizeBytes = file.length(),
                durationUs = durationUs,
                width = visibleW,
                height = visibleH,
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                errorReason = "Exported video frames could not be decoded during playback verification."
            )
        }

        ExportValidationResult(
            isValid = true,
            fileSizeBytes = file.length(),
            durationUs = durationUs,
            width = visibleW,
            height = visibleH,
            hasVideoTrack = hasVideo,
            hasAudioTrack = hasAudio,
            decodedFrameCheckCount = decodedCount
        )
    }

    /**
     * Publishes a validated local export into MediaStore (Movies/VYOMYN Studio) using IS_PENDING
     * and verifies the final `update` call commits cleanly (Audit X5).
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
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VYOMYN Studio")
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
                    val updatedRows = resolver.update(uri, completeValues, null, null)
                    if (updatedRows < 1) {
                        throw IllegalStateException("MediaStore did not finalize IS_PENDING=0 for gallery video.")
                    }
                }
                uri
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }
    }
}
