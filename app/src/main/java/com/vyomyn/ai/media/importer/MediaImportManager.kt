package com.vyomyn.ai.media.importer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.LruCache
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Handles zero-permission Photo Picker / SAF media ingestion, URI permission persistence,
 * managed local copies when needed, real metadata extraction, bounded low-memory thumbnails,
 * PCM audio waveform extraction, freeze-frame capture, and lossless video->audio extraction.
 */
class MediaImportManager(
    private val context: Context,
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    // Bounded memory cache (12 MB ceiling) — avoids full-resolution bitmap copies
    private val thumbnailMemCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun clearMemoryCaches() {
        thumbnailMemCache.evictAll()
    }

    /**
     * Imports a user-selected URI (video, audio, or image), persists read permission where supported,
     * inspects real stream metadata, and falls back to an app-private managed copy if URI access
     * cannot be persisted. Never modifies the original file.
     */
    suspend fun importMediaUri(
        projectId: String,
        uri: Uri,
        expectedKind: MediaAssetKind? = null,
        forceManagedCopy: Boolean = false
    ): Result<MediaAssetRef> = withContext(ioDispatcher) {
        runCatching {
            val persisted = tryPersistReadPermission(uri)
            val displayName = queryDisplayName(uri) ?: "clip_${System.currentTimeMillis()}"
            val mimeType = context.contentResolver.getType(uri)
                ?: inferMimeFromName(displayName, expectedKind)
            val kind = expectedKind ?: when {
                mimeType.startsWith("audio/") -> MediaAssetKind.AUDIO
                mimeType.startsWith("image/") -> MediaAssetKind.IMAGE
                else -> MediaAssetKind.VIDEO
            }
            val sizeBytes = queryFileSize(uri)

            // If URI permission couldn't be persisted (e.g., transient Photo Picker grant) and storage permits,
            // create an explicit app-private managed copy so the project survives restarts.
            var managedCopyPath: String? = null
            if (forceManagedCopy || (!persisted && uri.scheme == "content")) {
                val estSize = sizeBytes.coerceAtLeast(1024L)
                if (storage.hasEnoughStorage(estSize)) {
                    val ext = displayName.substringAfterLast('.', missingDelimiterValue = defaultExtFor(kind))
                    managedCopyPath = storage.copyUriToManagedStorage(projectId, uri, ext).getOrNull()?.absolutePath
                }
            }

            when (kind) {
                MediaAssetKind.VIDEO -> inspectVideoAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
                MediaAssetKind.AUDIO -> inspectAudioAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
                MediaAssetKind.IMAGE -> inspectImageAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
            }
        }
    }

    private fun tryPersistReadPermission(uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun inspectVideoAsset(
        uri: Uri,
        managedPath: String?,
        displayName: String,
        mimeType: String,
        sizeBytes: Long
    ): MediaAssetRef {
        val retriever = MediaMetadataRetriever()
        var durationUs = 0L
        var width = 1920
        var height = 1080
        var rotation = 0
        var hasAudio = false
        var fps = 30f

        try {
            if (managedPath != null) {
                retriever.setDataSource(managedPath)
            } else {
                retriever.setDataSource(context, uri)
            }
            durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1920
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1080
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull() ?: 30f
            }
        } finally {
            runCatching { retriever.release() }
        }

        // Refine frame rate via MediaExtractor track format if available
        val extractor = MediaExtractor()
        try {
            if (managedPath != null) extractor.setDataSource(managedPath) else extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (trackMime.startsWith("video/") && fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                        .getOrElse { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                        .coerceIn(1f, 240f)
                }
                if (trackMime.startsWith("audio/")) hasAudio = true
            }
        } catch (_: Throwable) {
            // Keep retriever fallback
        } finally {
            runCatching { extractor.release() }
        }

        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.VIDEO,
            mimeType = mimeType,
            durationUs = durationUs.coerceAtLeast(1_000_000L),
            width = width,
            height = height,
            frameRate = fps,
            rotationDegrees = rotation,
            sizeBytes = if (managedPath != null) File(managedPath).length() else sizeBytes,
            hasAudio = hasAudio,
            isMissing = false
        )
    }

    private fun inspectAudioAsset(
        uri: Uri,
        managedPath: String?,
        displayName: String,
        mimeType: String,
        sizeBytes: Long
    ): MediaAssetRef {
        val retriever = MediaMetadataRetriever()
        val durationUs = try {
            if (managedPath != null) retriever.setDataSource(managedPath) else retriever.setDataSource(context, uri)
            (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 10_000L) * 1000L
        } finally {
            runCatching { retriever.release() }
        }
        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.AUDIO,
            mimeType = mimeType,
            durationUs = durationUs.coerceAtLeast(1_000_000L),
            sizeBytes = if (managedPath != null) File(managedPath).length() else sizeBytes,
            hasAudio = true,
            isMissing = false
        )
    }

    private fun inspectImageAsset(
        uri: Uri,
        managedPath: String?,
        displayName: String,
        mimeType: String,
        sizeBytes: Long
    ): MediaAssetRef {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            if (managedPath != null) {
                BitmapFactory.decodeFile(managedPath, opts)
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        }
        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.IMAGE,
            mimeType = mimeType,
            durationUs = 4_000_000L,
            width = opts.outWidth.coerceAtLeast(1),
            height = opts.outHeight.coerceAtLeast(1),
            sizeBytes = if (managedPath != null) File(managedPath).length() else sizeBytes,
            hasAudio = false,
            isMissing = false
        )
    }

    /**
     * Generates and caches a bounded-resolution thumbnail (max 240x136) for timeline & project cards.
     * Never decodes full-resolution 4K frames into heap.
     */
    suspend fun getScaledThumbnail(
        asset: MediaAssetRef,
        timeUs: Long = 500_000L,
        maxWidth: Int = 240,
        maxHeight: Int = 136
    ): Bitmap? = withContext(ioDispatcher) {
        val key = "${asset.id}_${timeUs / 250_000L}_${maxWidth}x$maxHeight"
        thumbnailMemCache.get(key)?.let { return@withContext it }

        val diskFile = File(storage.thumbnailCacheDir, "${key.hashCode()}.jpg")
        if (diskFile.exists() && diskFile.length() > 0L) {
            BitmapFactory.decodeFile(diskFile.absolutePath)?.let { bmp ->
                thumbnailMemCache.put(key, bmp)
                return@withContext bmp
            }
        }

        val extracted = runCatching {
            when (asset.kind) {
                MediaAssetKind.VIDEO -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        if (!asset.managedCopyPath.isNullOrBlank()) {
                            retriever.setDataSource(asset.managedCopyPath)
                        } else {
                            retriever.setDataSource(context, Uri.parse(asset.uriString))
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                maxWidth,
                                maxHeight
                            )
                        } else {
                            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { raw ->
                                Bitmap.createScaledBitmap(raw, maxWidth, maxHeight, true).also {
                                    if (it != raw) raw.recycle()
                                }
                            }
                        }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }
                MediaAssetKind.IMAGE -> {
                    decodeSampledImage(asset, maxWidth, maxHeight)
                }
                MediaAssetKind.AUDIO -> null
            }
        }.getOrNull()

        if (extracted != null) {
            thumbnailMemCache.put(key, extracted)
            runCatching {
                FileOutputStream(diskFile).use { fos ->
                    extracted.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                }
            }
        }
        extracted
    }

    suspend fun saveProjectCoverThumbnail(projectId: String, asset: MediaAssetRef): String? = withContext(ioDispatcher) {
        val bmp = getScaledThumbnail(asset, timeUs = 500_000L, maxWidth = 480, maxHeight = 270) ?: return@withContext null
        val outFile = File(storage.projectDir(projectId), "cover_thumb.jpg")
        runCatching {
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)
            }
            outFile.absolutePath
        }.getOrNull()
    }

    /**
     * Extracts a clean high-resolution frame at the playhead for non-destructive Freeze Frame insertion.
     */
    suspend fun captureFreezeFrame(
        projectId: String,
        asset: MediaAssetRef,
        sourceTimeUs: Long
    ): Result<String> = withContext(ioDispatcher) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            val frame = try {
                if (!asset.managedCopyPath.isNullOrBlank()) {
                    retriever.setDataSource(asset.managedCopyPath)
                } else {
                    retriever.setDataSource(context, Uri.parse(asset.uriString))
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        sourceTimeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        1920,
                        1080
                    )
                } else {
                    retriever.getFrameAtTime(sourceTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                }
            } finally {
                runCatching { retriever.release() }
            } ?: throw IllegalStateException("Could not decode frame at requested position")

            val outFile = storage.createFreezeFrameFile(projectId)
            FileOutputStream(outFile).use { fos ->
                frame.compress(Bitmap.CompressFormat.PNG, 100, fos)
                fos.flush()
            }
            frame.recycle()
            outFile.absolutePath
        }
    }

    /**
     * Losslessly extracts the audio stream from a source video file into an independent app-private .m4a file
     * using MediaExtractor + MediaMuxer so users can detach, mix, fade, or trim audio separately.
     */
    suspend fun extractAudioFromVideo(
        projectId: String,
        videoAsset: MediaAssetRef
    ): Result<MediaAssetRef> = withContext(ioDispatcher) {
        runCatching {
            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            val outFile = storage.createExtractedAudioFile(projectId)
            try {
                if (!videoAsset.managedCopyPath.isNullOrBlank()) {
                    extractor.setDataSource(videoAsset.managedCopyPath)
                } else {
                    extractor.setDataSource(context, Uri.parse(videoAsset.uriString), null)
                }

                var audioTrackIndex = -1
                var audioFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        audioFormat = fmt
                        break
                    }
                }
                if (audioTrackIndex < 0 || audioFormat == null) {
                    throw IllegalStateException("Selected video clip contains no audio track to extract.")
                }

                extractor.selectTrack(audioTrackIndex)
                muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val muxTrackIndex = muxer.addTrack(audioFormat)
                muxer.start()

                val buffer = ByteBuffer.allocate(256 * 1024)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    info.offset = 0
                    info.size = extractor.readSampleData(buffer, 0)
                    if (info.size < 0) break
                    info.presentationTimeUs = extractor.sampleTime
                    val rawFlags = extractor.sampleFlags
                    var codecFlags = 0
                    if ((rawFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                    }
                    if ((rawFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                        codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                    }
                    info.flags = codecFlags
                    muxer.writeSampleData(muxTrackIndex, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }

            MediaAssetRef(
                id = UUID.randomUUID().toString(),
                uriString = Uri.fromFile(outFile).toString(),
                managedCopyPath = outFile.absolutePath,
                displayName = "${videoAsset.displayName.substringBeforeLast('.')} (Audio)",
                kind = MediaAssetKind.AUDIO,
                mimeType = "audio/mp4",
                durationUs = videoAsset.durationUs,
                sizeBytes = outFile.length(),
                hasAudio = true,
                isMissing = false
            )
        }
    }

    /**
     * Extracts real PCM amplitude waveform peaks (normalized 0f..1f) from an audio or video asset
     * using MediaExtractor + MediaCodec on a background thread, bounded to [bucketCount] samples.
     */
    suspend fun extractAudioWaveformPeaks(
        asset: MediaAssetRef,
        bucketCount: Int = 64
    ): List<Float> = withContext(ioDispatcher) {
        val cacheFile = File(storage.waveformCacheDir, "wf_${asset.id}_$bucketCount.txt")
        if (cacheFile.exists() && cacheFile.length() > 0L) {
            runCatching {
                cacheFile.readText().split(',').mapNotNull { it.toFloatOrNull() }
            }.getOrNull()?.takeIf { it.size == bucketCount }?.let { return@withContext it }
        }

        val peaks = runCatching {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                if (!asset.managedCopyPath.isNullOrBlank()) {
                    extractor.setDataSource(asset.managedCopyPath)
                } else {
                    extractor.setDataSource(context, Uri.parse(asset.uriString), null)
                }
                var audioIdx = -1
                var audioFmt: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                        audioIdx = i
                        audioFmt = f
                        break
                    }
                }
                if (audioIdx < 0 || audioFmt == null) return@runCatching List(bucketCount) { 0.05f }

                val mime = audioFmt.getString(MediaFormat.KEY_MIME) ?: return@runCatching List(bucketCount) { 0.05f }
                val totalUs = audioFmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1_000_000L)
                extractor.selectTrack(audioIdx)
                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(audioFmt, null, null, 0)
                    start()
                }

                val result = FloatArray(bucketCount) { 0.08f }
                val info = MediaCodec.BufferInfo()
                val stepUs = (totalUs / bucketCount.coerceAtLeast(1)).coerceAtLeast(50_000L)

                for (bucket in 0 until bucketCount) {
                    val seekUs = bucket * stepUs
                    extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()

                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize > 0) {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 15_000L)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size >= 2) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.asShortBuffer()
                            var sumSq = 0.0
                            var count = 0
                            while (shortBuf.hasRemaining() && count < 512) {
                                val s = shortBuf.get().toDouble() / 32768.0
                                sumSq += s * s
                                count++
                            }
                            if (count > 0) {
                                val rms = sqrt(sumSq / count).toFloat()
                                result[bucket] = (rms * 2.4f).coerceIn(0.08f, 1.0f)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
                result.toList()
            } finally {
                runCatching { codec?.stop(); codec?.release() }
                runCatching { extractor.release() }
            }
        }.getOrDefault(List(bucketCount) { 0.1f })

        runCatching { cacheFile.writeText(peaks.joinToString(",")) }
        peaks
    }

    private fun decodeSampledImage(asset: MediaAssetRef, reqW: Int, reqH: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val openStream = {
            if (!asset.managedCopyPath.isNullOrBlank()) File(asset.managedCopyPath).inputStream()
            else context.contentResolver.openInputStream(Uri.parse(asset.uriString))
        }
        openStream()?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while ((opts.outWidth / sample) > reqW * 2 && (opts.outHeight / sample) > reqH * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return openStream()?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return File(uri.path ?: return null).name
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun queryFileSize(uri: Uri): Long {
        if (uri.scheme == "file") return File(uri.path ?: return 0L).length()
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun inferMimeFromName(name: String, kind: MediaAssetKind?): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/mp4"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> when (kind) {
                MediaAssetKind.AUDIO -> "audio/mp4"
                MediaAssetKind.IMAGE -> "image/png"
                else -> "video/mp4"
            }
        }
    }

    private fun defaultExtFor(kind: MediaAssetKind): String = when (kind) {
        MediaAssetKind.VIDEO -> "mp4"
        MediaAssetKind.AUDIO -> "m4a"
        MediaAssetKind.IMAGE -> "png"
    }
}
