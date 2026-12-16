package com.vyomyn.ai.app.di

import android.content.Context
import android.os.Build
import com.vyomyn.ai.core.performance.CodecCapabilityReport
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.HardwareCapabilityInspector
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.preferences.VyomynPreferencesRepository
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.ghost.api.GhostEngineGateway
import com.vyomyn.ai.ghost.integration.LocalGhostEngineGateway
import com.vyomyn.ai.ghost.v1.CreativeHistoryStore
import com.vyomyn.ai.ghost.v1.V1MediaWorkspace
import java.io.File
import com.vyomyn.ai.media.audio.VoiceOverRecorder
import com.vyomyn.ai.media.export.Media3ExportBackend
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.media.importer.MediaImportManager
import com.vyomyn.ai.media.playback.ExoPlayerPreviewController
import com.vyomyn.ai.media.playback.MediaPreviewController
import com.vyomyn.ai.media.proxy.ProxyMediaManager
import com.vyomyn.ai.processing.jobs.ExportCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Simple constructor-injected application dependency container per Astro Section 4.
 * Performs zero synchronous MediaCodec/disk IPC on the main thread during construction (Audit P5).
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: VyomynDatabase = VyomynDatabase.create(appContext)
    val storageManager: ProjectStorageManager = ProjectStorageManager(appContext)
    val preferencesRepository: VyomynPreferencesRepository = VyomynPreferencesRepository(appContext)
    val resourcePolicyManager: ResourcePolicyManager = ResourcePolicyManager(appContext)
    internal val creativeHistory = CreativeHistoryStore({ File(appContext.noBackupFilesDir, "ghost-v1") })
    internal val ghostV1MediaWorkspace = V1MediaWorkspace(storageManager, resourcePolicyManager)
    val projectRepository: ProjectRepository = ProjectRepository(
        projectDao = database.projectDao(),
        jobDao = database.processingJobDao(),
        storage = storageManager
    )
    internal val montageService = com.vyomyn.ai.ghost.edit.MontageService(appContext, storageManager, resourcePolicyManager)
    val mediaImportManager: MediaImportManager = MediaImportManager(appContext, storageManager)
    val proxyMediaManager: ProxyMediaManager = ProxyMediaManager(appContext, storageManager, resourcePolicyManager)
    val voiceOverRecorder: VoiceOverRecorder = VoiceOverRecorder(appContext, storageManager)
    val exportBackend: MediaExportBackend = Media3ExportBackend(appContext)
    val exportCoordinator: ExportCoordinator = ExportCoordinator(
        context = appContext,
        projectRepository = projectRepository,
        jobDao = database.processingJobDao(),
        storage = storageManager,
        exportBackend = exportBackend,
        resourcePolicyManager = resourcePolicyManager,
        preferencesRepository = preferencesRepository,
        prepareExport = {
            proxyMediaManager.cancelActiveProxyGeneration()
            mediaImportManager.clearMemoryCaches()
        }
    )
    val ghostGateway: GhostEngineGateway = LocalGhostEngineGateway(
        storageManager, policy = resourcePolicyManager, scanner = com.vyomyn.ai.ghost.replayAnalyzer(appContext, storageManager, resourcePolicyManager)
    )

    private val _deviceCapabilities = MutableStateFlow(unprobedCapabilities())
    val deviceCapabilitiesFlow: StateFlow<DeviceMediaCapabilities> = _deviceCapabilities.asStateFlow()
    val deviceCapabilities: DeviceMediaCapabilities get() = _deviceCapabilities.value

    private val _startupReady = MutableStateFlow(false)
    val startupReady: StateFlow<Boolean> = _startupReady.asStateFlow()

    private val _reconciledInterruptedCount = MutableStateFlow(0)
    val reconciledInterruptedCount: StateFlow<Int> = _reconciledInterruptedCount.asStateFlow()

    fun createPreviewController(montage: Boolean = false): MediaPreviewController = ExoPlayerPreviewController(appContext, montage)

    fun initializeStartupAsync() {
        appScope.launch {
            resourcePolicyManager.startMonitoring()

            // Dynamically wire ResourcePolicyManager cache budgets & thermal proxy guard (Audit P1, P2)
            launch {
                resourcePolicyManager.policy
                    .map { it.thumbnailMemoryCacheBytes.toLong() to it.allowOptionalProxyGeneration }
                    .distinctUntilChanged()
                    .collect { (budgetBytes, allowProxy) ->
                        mediaImportManager.updateCacheBudget(budgetBytes)
                        if (!allowProxy) {
                            proxyMediaManager.cancelActiveProxyGeneration()
                        }
                    }
            }

            // Probe hardware codecs strictly off the main thread (Audit P5)
            _deviceCapabilities.value = HardwareCapabilityInspector.inspect()

            val interrupted = runCatching { projectRepository.reconcileInterruptedJobsOnStartup() }.getOrDefault(0)
            _reconciledInterruptedCount.value = interrupted
            ghostGateway.lifecycleManager.initializeIfAvailable()
            _startupReady.value = true
        }
    }

    fun onTrimMemory(level: Int) {
        resourcePolicyManager.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            mediaImportManager.clearMemoryCaches()
            proxyMediaManager.cancelActiveProxyGeneration()
        }
    }

    fun onAppBackgrounded() {
        ghostGateway.operationCoordinator.cancelActiveOperation()
        appScope.launch {
            projectRepository.flushAllPendingSaves()
        }
    }

    private fun unprobedCapabilities(): DeviceMediaCapabilities {
        fun empty(mime: String) = CodecCapabilityReport(
            mimeType = mime,
            hasHardwareEncoder = false,
            hasHardwareDecoder = false,
            hasAnyEncoder = false,
            encoderName = null,
            maxWidth = 0,
            maxHeight = 0,
            maxBitrateBps = 0,
            supports1080p60 = false,
            supports1440p60 = false,
            supports4k30 = false,
            supports4k60 = false,
            probedRuntime = false
        )
        return DeviceMediaCapabilities(
            h264 = empty("video/avc"),
            hevc = empty("video/hevc"),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            sdkInt = Build.VERSION.SDK_INT
        )
    }
}
