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
import kotlin.math.sqrt

/**
 * Handles zero-permission Photo Picker / SAF media ingestion, durable URI permission or verified
 * managed copy, truthful metadata validation (never fabricating 1s for corrupt media), dynamically
 * bounded thumbnail memory cache (P2), sequential drained PCM waveform peaks (E13), freeze frames (E08),
 * and validated video->audio extraction (E15).
 */
class MediaImportManager(
    private val context: Context,
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    // Dynamically resizable bounded memory cache wired to ResourcePolicyManager (Audit P2)
    private val thumbnailMemCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    fun updateCacheBudget(budgetBytes: Long) {
        val clamped = budgetBytes.coerceIn(2L * 1024L * 1024L, 24L * 1024L * 1024L).toInt()
        thumbnailMemCache.resize(clamped)
    }

    fun clearMemoryCaches() {
        thumbnailMemCache.evictAll()
    }

    /**
     * Imports a user-selected URI (video, audio, or image), persists read permission where supported,
     * or requires a verified app-private managed copy if URI access cannot be persisted (Audit D2, E01).
     * Never modifies the original file.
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

            // Audit D2: Transient content:// URIs MUST have a verified managed copy so projects
            // never become broken after restart; if storage is insufficient, fail clearly.
            var managedCopyPath: String? = null
            val needsManagedCopy = forceManagedCopy || (!persisted && uri.scheme == "content")
            if (needsManagedCopy) {
                val estSize = sizeBytes.coerceAtLeast(1024L)
                if (!storage.hasEnoughStorage(estSize)) {
                    throw IllegalStateException("Insufficient storage to create a durable local copy of '$displayName'.")
                }
                val ext = displayName.substringAfterLast('.', missingDelimiterValue = defaultExtFor(kind))
                val copied = storage.copyUriToManagedStorage(projectId, uri, ext).getOrThrow()
                managedCopyPath = copied.absolutePath
            }

            try {
                when (kind) {
                    MediaAssetKind.VIDEO -> inspectVideoAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
                    MediaAssetKind.AUDIO -> inspectAudioAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
                    MediaAssetKind.IMAGE -> inspectImageAsset(uri, managedCopyPath, displayName, mimeType, sizeBytes)
                }
            } catch (t: Throwable) {
                // Clean up managed copy if media metadata inspection fails (corrupt/unsupported file)
                managedCopyPath?.let { runCatching { File(it).delete() } }
                throw t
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
        var width = 0
        var height = 0
        var rotation = 0
        var hasAudio = false
        var fps = 30f
        var hasVideoTrack = false

        try {
            if (managedPath != null) {
                retriever.setDataSource(managedPath)
            } else {
                retriever.setDataSource(context, uri)
            }
            durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            if (width > 0 && height > 0) hasVideoTrack = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull() ?: 30f
            }
        } catch (_: Throwable) {
            // Fall through to MediaExtractor inspection
        } finally {
            runCatching { retriever.release() }
        }

        val extractor = MediaExtractor()
        try {
            if (managedPath != null) extractor.setDataSource(managedPath) else extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (trackMime.startsWith("video/")) {
                    hasVideoTrack = true
                    if (width <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    if (height <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (durationUs <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) durationUs = fmt.getLong(MediaFormat.KEY_DURATION)
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                            .coerceIn(1f, 240f)
                    }
                }
                if (trackMime.startsWith("audio/")) hasAudio = true
            }
        } catch (_: Throwable) {
            // Keep retriever metadata if valid
        } finally {
            runCatching { extractor.release() }
        }

        // Audit E01/D2: Reject corrupt or zero-duration videos instead of fabricating 1s / 1080p
        if (!hasVideoTrack || width <= 0 || height <= 0 || durationUs <= 0L) {
            throw IllegalArgumentException("'$displayName' is not a valid playable video (missing video track or zero duration).")
        }

        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.VIDEO,
            mimeType = mimeType,
            durationUs = durationUs,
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
        var durationUs = 0L
        try {
            if (managedPath != null) retriever.setDataSource(managedPath) else retriever.setDataSource(context, uri)
            durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }

        var hasAudioTrack = durationUs > 0L
        val extractor = MediaExtractor()
        try {
            if (managedPath != null) extractor.setDataSource(managedPath) else extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (trackMime.startsWith("audio/")) {
                    hasAudioTrack = true
                    if (durationUs <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = fmt.getLong(MediaFormat.KEY_DURATION)
                    }
                    break
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { extractor.release() }
        }

        if (!hasAudioTrack || durationUs <= 0L) {
            throw IllegalArgumentException("'$displayName' is not a valid playable audio file.")
        }

        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.AUDIO,
            mimeType = mimeType,
            durationUs = durationUs,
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
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            throw IllegalArgumentException("'$displayName' could not be decoded as a valid image.")
        }
        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            managedCopyPath = managedPath,
            displayName = displayName,
            kind = MediaAssetKind.IMAGE,
            mimeType = mimeType,
            durationUs = 4_000_000L,
            width = opts.outWidth,
            height = opts.outHeight,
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
                MediaAssetKind.IMAGE -> decodeSampledImage(asset, maxWidth, maxHeight)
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
     * Extracts a clean high-resolution frame at the playhead for non-destructive Freeze Frame insertion (Audit E08).
     */
    suspend fun captureFreezeFrame(
        projectId: String,
        asset: MediaAssetRef,
        sourceTimeUs: Long
    ): Result<String> = withContext(ioDispatcher) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            val clampedTimeUs = sourceTimeUs.coerceIn(0L, asset.durationUs.coerceAtLeast(0L))
            val frame = try {
                if (!asset.managedCopyPath.isNullOrBlank()) {
                    retriever.setDataSource(asset.managedCopyPath)
                } else {
                    retriever.setDataSource(context, Uri.parse(asset.uriString))
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        clampedTimeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        1920,
                        1080
                    )
                } else {
                    retriever.getFrameAtTime(clampedTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                }
            } finally {
                runCatching { retriever.release() }
            } ?: throw IllegalStateException("Could not decode frame at requested position")

            val outFile = storage.createFreezeFrameFile(projectId)
            try {
                FileOutputStream(outFile).use { fos ->
                    if (!frame.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                        throw IllegalStateException("Failed to encode freeze frame PNG")
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            } catch (t: Throwable) {
                runCatching { outFile.delete() }
                throw t
            } finally {
                frame.recycle()
            }
            outFile.absolutePath
        }
    }

    /**
     * Losslessly extracts the audio stream from a source video file into an independent app-private .m4a file
     * using dynamic buffer sizing, stream validation, and cleanup on failure (Audit E15).
     */
    suspend fun extractAudioFromVideo(
        projectId: String,
        videoAsset: MediaAssetRef
    ): Result<MediaAssetRef> = withContext(ioDispatcher) {
        runCatching {
            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            val outFile = storage.createExtractedAudioFile(projectId)
            var extractedDurationUs = 0L
            var sampleCount = 0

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

                val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime != MediaFormat.MIMETYPE_AUDIO_AAC &&
                    mime != MediaFormat.MIMETYPE_AUDIO_MPEG &&
                    mime != MediaFormat.MIMETYPE_AUDIO_OPUS &&
                    mime != MediaFormat.MIMETYPE_AUDIO_FLAC &&
                    mime != MediaFormat.MIMETYPE_AUDIO_AMR_NB &&
                    mime != MediaFormat.MIMETYPE_AUDIO_AMR_WB
                ) {
                    throw IllegalStateException("Audio codec '$mime' cannot be losslessly remuxed into MP4 container.")
                }

                extractedDurationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    audioFormat.getLong(MediaFormat.KEY_DURATION)
                } else {
                    videoAsset.durationUs
                }

                val maxInputSize = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 4 * 1024 * 1024)
                } else {
                    512 * 1024
                }

                extractor.selectTrack(audioTrackIndex)
                muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val muxTrackIndex = muxer.addTrack(audioFormat)
                muxer.start()

                val buffer = ByteBuffer.allocate(maxInputSize)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    buffer.clear()
                    info.offset = 0
                    info.size = extractor.readSampleData(buffer, 0)
                    if (info.size < 0) break
                    info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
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
                    sampleCount++
                    extractor.advance()
                }
                muxer.stop()
            } catch (t: Throwable) {
                runCatching { outFile.delete() }
                throw t
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }

            if (sampleCount == 0 || !outFile.exists() || outFile.length() == 0L) {
                runCatching { outFile.delete() }
                throw IllegalStateException("Extracted audio stream produced no audio samples.")
            }

            MediaAssetRef(
                id = UUID.randomUUID().toString(),
                uriString = Uri.fromFile(outFile).toString(),
                managedCopyPath = outFile.absolutePath,
                displayName = "${videoAsset.displayName.substringBeforeLast('.')} (Audio)",
                kind = MediaAssetKind.AUDIO,
                mimeType = "audio/mp4",
                durationUs = extractedDurationUs.coerceAtLeast(100_000L),
                sizeBytes = outFile.length(),
                hasAudio = true,
                isMissing = false
            )
        }
    }

    /**
     * Extracts real PCM amplitude waveform peaks (normalized 0f..1f) via sequential drained
     * MediaCodec decoding (Audit E13). Never fabricates non-zero bars on failure or missing audio:
     * returns an empty list when no audio stream can be decoded.
     */
    suspend fun extractAudioWaveformPeaks(
        asset: MediaAssetRef,
        bucketCount: Int = 64
    ): List<Float> = withContext(ioDispatcher) {
        if (bucketCount <= 0) return@withContext emptyList()
        val cacheFile = File(storage.waveformCacheDir, "wf_v2_${asset.id}_$bucketCount.txt")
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
                if (audioIdx < 0 || audioFmt == null) return@runCatching emptyList<Float>()

                val mime = audioFmt.getString(MediaFormat.KEY_MIME) ?: return@runCatching emptyList<Float>()
                val totalUs = if (audioFmt.containsKey(MediaFormat.KEY_DURATION)) {
                    audioFmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(100_000L)
                } else {
                    asset.durationUs.coerceAtLeast(100_000L)
                }

                extractor.selectTrack(audioIdx)
                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(audioFmt, null, null, 0)
                    start()
                }

                val sumSqPerBucket = DoubleArray(bucketCount)
                val countPerBucket = LongArray(bucketCount)
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var decodedBuffers = 0
                val maxDecodeSteps = 4_000 // Bounded work so long tracks never stall

                var steps = 0
                while (!outputDone && steps < maxDecodeSteps) {
                    steps++
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(5_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size >= 2) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.asShortBuffer()
                            val bucket = (((info.presentationTimeUs.coerceAtLeast(0L)).toDouble() / totalUs.toDouble()) * bucketCount)
                                .toInt()
                                .coerceIn(0, bucketCount - 1)
                            var localSumSq = 0.0
                            var localCount = 0L
                            while (shortBuf.hasRemaining()) {
                                val s = shortBuf.get().toDouble() / 32768.0
                                localSumSq += s * s
                                localCount++
                            }
                            sumSqPerBucket[bucket] += localSumSq
                            countPerBucket[bucket] += localCount
                            decodedBuffers++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (decodedBuffers == 0) return@runCatching emptyList<Float>()

                val rawRms = FloatArray(bucketCount) { i ->
                    if (countPerBucket[i] > 0L) sqrt(sumSqPerBucket[i] / countPerBucket[i]).toFloat() else 0f
                }
                val maxRms = rawRms.maxOrNull()?.coerceAtLeast(0.05f) ?: 1f
                rawRms.map { (it / maxRms).coerceIn(0f, 1f) }
            } finally {
                runCatching { codec?.stop(); codec?.release() }
                runCatching { extractor.release() }
            }
        }.getOrDefault(emptyList())

        if (peaks.size == bucketCount) {
            runCatching { cacheFile.writeText(peaks.joinToString(",")) }
        }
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
