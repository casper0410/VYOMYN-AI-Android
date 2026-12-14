package com.vyomyn.ai.ghost.integration

import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.ReplayHudProfile
import com.vyomyn.ai.ghost.api.GhostAssetManager
import com.vyomyn.ai.ghost.api.GhostAvailabilityProvider
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.ghost.api.GhostCapabilityProvider
import com.vyomyn.ai.ghost.api.GhostEngineGateway
import com.vyomyn.ai.ghost.api.GhostLifecycleManager
import com.vyomyn.ai.ghost.api.GhostOperationCoordinator
import com.vyomyn.ai.ghost.api.GhostOperationResult
import com.vyomyn.ai.ghost.api.GhostVerifiedAsset
import com.vyomyn.ai.ghost.api.ReplayAnalyzer
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Production capabilities remain gated separately from the optional review scanner.
 * Inspects app-private files/ghost/ storage honestly. Never fabricates detections, versions,
 * model sizes, or AI progress, and never calls any third-party cloud or substitute AI model.
 */
class LocalGhostEngineGateway(
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scanner: ReplayAnalyzer? = null,
    private val policy: com.vyomyn.ai.core.performance.ResourcePolicyManager? = null
) : GhostEngineGateway {

    private val _availability = MutableStateFlow<GhostAvailabilityState>(GhostAvailabilityState.Checking)
    private val _capabilities = MutableStateFlow<Set<GhostCapability>>(emptySet())
    private val _assets = MutableStateFlow<List<GhostVerifiedAsset>>(emptyList())
    private val _operationActive = MutableStateFlow(false)

    private val active = AtomicReference<Job?>()
    override val replayAnalyzer = scanner?.let { delegate ->
        object : ReplayAnalyzer {
            override val calibration = delegate.calibration

            override suspend fun analyze(projectId: String, asset: MediaAssetRef, singlePlayerImmersive: Boolean,
                                         adaptive: Boolean, progress: (String, Float) -> Unit) =
                runReplayScan { delegate.analyze(projectId, asset, singlePlayerImmersive, adaptive, progress) }

            override suspend fun analyzeCalibrated(projectId: String, asset: MediaAssetRef, profile: ReplayHudProfile,
                                                    adaptive: Boolean, progress: (String, Float) -> Unit) =
                runReplayScan { delegate.analyzeCalibrated(projectId, asset, profile, adaptive, progress) }
        }
    }

    private suspend fun <T> runReplayScan(block: suspend () -> T): T = coroutineScope {
        val job = coroutineContext.job
        check(active.compareAndSet(null, job)) { "GHOST analysis busy" }
        try {
            check(policy?.exportPending != true && policy?.mediaStage?.tryLock() != false) {
                "Wait for media processing to finish before analysis."
            }
            try {
                _operationActive.value = true
                block()
            } finally {
                policy?.mediaStage?.unlock()
            }
        } finally {
            _operationActive.value = false
            active.compareAndSet(job, null)
        }
    }

    override val availabilityProvider: GhostAvailabilityProvider = object : GhostAvailabilityProvider {
        override val availability: StateFlow<GhostAvailabilityState> = _availability.asStateFlow()

        override suspend fun refreshAvailability(): GhostAvailabilityState = withContext(ioDispatcher) {
            val dir = storage.ghostDir
            val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            val state = if (files.isEmpty()) {
                GhostAvailabilityState.Unavailable(
                    reason = "GHOST on-device runtime is not installed in this build. Automated analysis, smart montage assembly, and AI assist await independent GHOST engine delivery.",
                    runtimeDirectoryPath = dir.absolutePath
                )
            } else {
                // Any files found without a verified GHOST runtime adapter contract must be reported honestly as incompatible
                GhostAvailabilityState.Incompatible(
                    reason = "Found ${files.size} local file(s) in GHOST storage, but no verified GHOST runtime adapter is linked into this build.",
                    detectedArtifactCount = files.size
                )
            }
            _availability.value = state
            _capabilities.value = emptySet()
            _assets.value = emptyList()
            state
        }
    }

    override val capabilityProvider: GhostCapabilityProvider = object : GhostCapabilityProvider {
        override val verifiedCapabilities: StateFlow<Set<GhostCapability>> = _capabilities.asStateFlow()

        override fun isCapabilityAvailable(capability: GhostCapability): Boolean {
            return _capabilities.value.contains(capability)
        }
    }

    override val lifecycleManager: GhostLifecycleManager = object : GhostLifecycleManager {
        override suspend fun initializeIfAvailable(): Boolean {
            val state = availabilityProvider.refreshAvailability()
            return state is GhostAvailabilityState.Available
        }

        override suspend fun releaseResources() {
            active.get()?.cancel()
        }
    }

    override val assetManager: GhostAssetManager = object : GhostAssetManager {
        override val inspectedAssets: StateFlow<List<GhostVerifiedAsset>> = _assets.asStateFlow()

        override suspend fun scanLocalAssets(): List<GhostVerifiedAsset> {
            availabilityProvider.refreshAvailability()
            return _assets.value
        }

        override fun getGhostStoragePath(): String = storage.ghostDir.absolutePath
    }

    override val operationCoordinator: GhostOperationCoordinator = object : GhostOperationCoordinator {
        override val isOperationActive: StateFlow<Boolean> = _operationActive.asStateFlow()

        override suspend fun requestCapabilityOperation(
            projectId: String,
            capability: GhostCapability
        ): GhostOperationResult {
            val state = _availability.value
            if (state !is GhostAvailabilityState.Available || !capabilityProvider.isCapabilityAvailable(capability)) {
                return GhostOperationResult.RejectedUnavailable(
                    "${capability.displayName} requires the on-device GHOST Intelligence Engine, which is not installed in this build. Use Pro Studio for manual editing."
                )
            }
            return GhostOperationResult.RejectedUnavailable("No GHOST runtime adapter linked.")
        }

        override fun cancelActiveOperation() {
            active.get()?.cancel()
        }
    }
}
