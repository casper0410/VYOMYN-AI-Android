package com.vyomyn.ai.media.proxy

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Automatic bounded 720p preview proxy manager (Audit P1).
 *
 * - Automatically creates 720p H.264 preview proxies for large (>= 180 MB) or >1080p clips
 *   when [ResourcePolicyManager] allows optional proxy generation and storage permits.
 * - Keyed by source fingerprint (path/URI + size + duration + rotation + profile).
 * - Writes atomically via `.tmp` under a storage temp lease.
 * - Enforces a strict 256 MB disk LRU cap on [ProjectStorageManager.proxyCacheDir].
 * - Used ONLY for smooth preview playback; final exports ALWAYS use original source media.
 */
@OptIn(UnstableApi::class)
class ProxyMediaManager(
    private val context: Context,
    private val storage: ProjectStorageManager,
    private val resourcePolicyManager: ResourcePolicyManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    companion object {
        const val PROXY_SIZE_THRESHOLD_BYTES = 180L * 1024L * 1024L // 180 MB
        const val PROXY_MAX_DIMENSION_TRIGGER = 1920
        const val PROXY_DISK_BUDGET_BYTES = 256L * 1024L * 1024L // 256 MB LRU cap
        const val PROXY_TARGET_SHORT_EDGE = 720
    }

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generationMutex = Mutex()
    @Volatile
    private var cancelCurrent: (() -> Unit)? = null

    private val _proxiesByAssetId = MutableStateFlow<Map<String, String>>(emptyMap())
    val proxiesByAssetId: StateFlow<Map<String, String>> = _proxiesByAssetId.asStateFlow()

    fun shouldUseProxy(asset: MediaAssetRef): Boolean {
        if (asset.kind != MediaAssetKind.VIDEO || asset.isMissing) return false
        val maxDim = maxOf(asset.width, asset.height)
        return asset.sizeBytes >= PROXY_SIZE_THRESHOLD_BYTES || maxDim > PROXY_MAX_DIMENSION_TRIGGER
    }

    fun proxyFileForAsset(asset: MediaAssetRef): File {
        val fingerprintInput = "${asset.effectivePathOrUri()}|${asset.sizeBytes}|${asset.durationUs}|${asset.rotationDegrees}|720p_v1"
        val hash = storage.sha256Hex(fingerprintInput.toByteArray(Charsets.UTF_8)).take(24)
        return File(storage.proxyCacheDir, "proxy_$hash.mp4")
    }

    fun getExistingProxyPath(asset: MediaAssetRef): String? {
        val file = proxyFileForAsset(asset)
        return if (file.exists() && file.canRead() && file.length() > 1024L) {
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            file.absolutePath
        } else {
            null
        }
    }

    fun requestProxiesForAssets(assets: List<MediaAssetRef>) {
        val candidates = assets.filter { shouldUseProxy(it) }
        if (candidates.isEmpty()) return

        // Register already-cached proxies immediately
        val alreadyCached = mutableMapOf<String, String>()
        val toGenerate = mutableListOf<MediaAssetRef>()
        for (asset in candidates) {
            val existing = getExistingProxyPath(asset)
            if (existing != null) {
                alreadyCached[asset.id] = existing
            } else {
                toGenerate.add(asset)
            }
        }
        if (alreadyCached.isNotEmpty()) {
            _proxiesByAssetId.value = _proxiesByAssetId.value + alreadyCached
        }

        if (toGenerate.isEmpty()) return

        scope.launch {
            generationMutex.withLock {
                for (asset in toGenerate) {
                    val policy = resourcePolicyManager.policy.value
                    if (!policy.allowOptionalProxyGeneration || resourcePolicyManager.exportPending) break
                    if (!storage.hasEnoughStorage(64L * 1024L * 1024L)) break

                    enforceDiskLruBudget(PROXY_DISK_BUDGET_BYTES)
                    val targetFile = proxyFileForAsset(asset)
                    if (targetFile.exists() && targetFile.length() > 1024L) {
                        _proxiesByAssetId.value = _proxiesByAssetId.value + (asset.id to targetFile.absolutePath)
                        continue
                    }

                    val tmpFile = File(storage.proxyCacheDir, "${targetFile.nameWithoutExtension}.tmp")
                    storage.acquireTempLease(tmpFile.absolutePath)
                    try {
                        if (!resourcePolicyManager.mediaStage.tryLock()) break
                        val ok = try {
                            transcode720pProxy(asset, tmpFile)
                        } finally {
                            resourcePolicyManager.mediaStage.unlock()
                        }
                        if (ok && tmpFile.exists() && tmpFile.length() > 1024L) {
                            if (targetFile.exists()) targetFile.delete()
                            val promoted = tmpFile.renameTo(targetFile) || runCatching {
                                tmpFile.copyTo(targetFile, overwrite = true)
                                tmpFile.delete()
                                true
                            }.getOrDefault(false)
                            if (promoted) {
                                _proxiesByAssetId.value = _proxiesByAssetId.value + (asset.id to targetFile.absolutePath)
                            }
                        } else {
                            runCatching { tmpFile.delete() }
                        }
                    } finally {
                        runCatching { tmpFile.delete() }
                        storage.releaseTempLease(tmpFile.absolutePath)
                    }
                }
            }
        }
    }

    fun cancelActiveProxyGeneration() {
        mainHandler.post {
            cancelCurrent?.invoke()
        }
    }

    /**
     * Evicts least-recently-used unleased proxy files until total proxy directory size <= [maxBytes].
     */
    fun enforceDiskLruBudget(maxBytes: Long = PROXY_DISK_BUDGET_BYTES) {
        val files = storage.proxyCacheDir.listFiles()
            ?.filter { it.isFile && !storage.isTempLeased(it) }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) break
            val len = file.length()
            if (file.delete()) {
                total -= len
            }
        }
    }

    private suspend fun transcode720pProxy(asset: MediaAssetRef, tmpOut: File): Boolean =
        suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            fun finish(ok: Boolean) {
                if (settled.compareAndSet(false, true)) {
                    cancelCurrent = null
                    if (cont.isActive) cont.resume(ok)
                }
            }

            val sourceUri = if (!asset.managedCopyPath.isNullOrBlank()) {
                Uri.fromFile(File(asset.managedCopyPath))
            } else {
                Uri.parse(asset.uriString)
            }

            mainHandler.post {
                try {
                    if (!cont.isActive || resourcePolicyManager.exportPending ||
                        !resourcePolicyManager.policy.value.allowOptionalProxyGeneration) {
                        finish(false)
                        return@post
                    }
                    val mediaItem = MediaItem.fromUri(sourceUri)
                    val targetHeight = if (asset.width > 0 && asset.height > asset.width) {
                        (((PROXY_TARGET_SHORT_EDGE.toFloat() * asset.height / asset.width).toInt().coerceAtLeast(PROXY_TARGET_SHORT_EDGE)) / 2) * 2
                    } else {
                        PROXY_TARGET_SHORT_EDGE
                    }
                    val edited = EditedMediaItem.Builder(mediaItem)
                        .setEffects(
                            Effects(
                                emptyList(),
                                listOf(Presentation.createForHeight(targetHeight))
                            )
                        )
                        .build()
                    val comp = Composition.Builder(
                        listOf(EditedMediaItemSequence.Builder(listOf(edited)).build())
                    ).build()

                    val transformer = Transformer.Builder(context)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                finish(true)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException
                            ) {
                                finish(false)
                            }
                        })
                        .build()
                    cancelCurrent = {
                        runCatching { transformer.cancel() }
                        finish(false)
                    }
                    transformer.start(comp, tmpOut.absolutePath)
                } catch (_: Throwable) {
                    cancelCurrent?.invoke()
                    finish(false)
                }
            }

            cont.invokeOnCancellation {
                mainHandler.post { if (!settled.get()) cancelCurrent?.invoke() }
            }
        }
}
