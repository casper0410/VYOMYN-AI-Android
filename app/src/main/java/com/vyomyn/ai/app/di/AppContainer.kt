package com.vyomyn.ai.app.di

import android.content.Context
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.HardwareCapabilityInspector
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.preferences.VyomynPreferencesRepository
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.ghost.api.GhostEngineGateway
import com.vyomyn.ai.ghost.integration.LocalGhostEngineGateway
import com.vyomyn.ai.media.audio.VoiceOverRecorder
import com.vyomyn.ai.media.export.Media3ExportBackend
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.media.importer.MediaImportManager
import com.vyomyn.ai.media.playback.ExoPlayerPreviewController
import com.vyomyn.ai.media.playback.MediaPreviewController
import com.vyomyn.ai.processing.jobs.ExportCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Simple constructor-injected application dependency container per Astro Section 4.
 * Avoids heavy DI frameworks while maintaining strict package-level modular boundaries.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: VyomynDatabase = VyomynDatabase.create(appContext)
    val storageManager: ProjectStorageManager = ProjectStorageManager(appContext)
    val preferencesRepository: VyomynPreferencesRepository = VyomynPreferencesRepository(appContext)
    val resourcePolicyManager: ResourcePolicyManager = ResourcePolicyManager(appContext)
    val projectRepository: ProjectRepository = ProjectRepository(
        projectDao = database.projectDao(),
        jobDao = database.processingJobDao(),
        storage = storageManager
    )
    val mediaImportManager: MediaImportManager = MediaImportManager(appContext, storageManager)
    val voiceOverRecorder: VoiceOverRecorder = VoiceOverRecorder(appContext, storageManager)
    val exportBackend: MediaExportBackend = Media3ExportBackend(appContext)
    val exportCoordinator: ExportCoordinator = ExportCoordinator(
        context = appContext,
        projectRepository = projectRepository,
        jobDao = database.processingJobDao(),
        storage = storageManager,
        exportBackend = exportBackend,
        resourcePolicyManager = resourcePolicyManager
    )
    val ghostGateway: GhostEngineGateway = LocalGhostEngineGateway(storageManager)

    @Volatile
    var deviceCapabilities: DeviceMediaCapabilities = HardwareCapabilityInspector.inspect()
        private set

    private val _startupReady = MutableStateFlow(false)
    val startupReady: StateFlow<Boolean> = _startupReady.asStateFlow()

    private val _reconciledInterruptedCount = MutableStateFlow(0)
    val reconciledInterruptedCount: StateFlow<Int> = _reconciledInterruptedCount.asStateFlow()

    fun createPreviewController(): MediaPreviewController = ExoPlayerPreviewController(appContext)

    fun initializeStartupAsync() {
        appScope.launch {
            resourcePolicyManager.startMonitoring()
            deviceCapabilities = HardwareCapabilityInspector.inspect()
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
        }
    }

    fun onAppBackgrounded() {
        appScope.launch {
            projectRepository.flushAllPendingSaves()
        }
    }
}
