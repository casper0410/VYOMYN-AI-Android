package com.vyomyn.ai.ghost.api

import kotlinx.coroutines.flow.StateFlow

/**
 * Planned application-side GHOST capability categories.
 * Capabilities are ONLY reported as supported when verified by an actual installed GHOST runtime.
 */
enum class GhostCapability(
    val displayName: String,
    val category: GhostModuleCategory,
    val description: String
) {
    HIGHLIGHT_DETECTION(
        displayName = "Highlight Identification",
        category = GhostModuleCategory.VISION,
        description = "Detects key gameplay moments from on-device recordings."
    ),
    GAMEPLAY_EVENTS(
        displayName = "Gameplay Event Detection",
        category = GhostModuleCategory.VISION,
        description = "Identifies eliminations, rounds, and objective events."
    ),
    SMART_CUTS(
        displayName = "Smart Cuts & Montage Assembly",
        category = GhostModuleCategory.EDIT,
        description = "Assembles non-destructive cuts and pacing onto the shared timeline."
    ),
    BEAT_SYNCHRONIZATION(
        displayName = "Automatic Beat Synchronization",
        category = GhostModuleCategory.EDIT,
        description = "Aligns timeline cuts with detected musical beats."
    ),
    EDIT_SUGGESTIONS(
        displayName = "Editing Suggestions & Enhancement",
        category = GhostModuleCategory.ENHANCE,
        description = "Proposes transitions, pacing, and clarity improvements."
    ),
    NATURAL_LANGUAGE_COMMANDS(
        displayName = "Natural-Language Editing Commands",
        category = GhostModuleCategory.EDIT,
        description = "Translates user editing commands into validated project operations."
    )
}

enum class GhostModuleCategory(val label: String) {
    VISION("Vision"),
    EDIT("Edit"),
    ENHANCE("Enhance")
}

sealed interface GhostAvailabilityState {
    data object Checking : GhostAvailabilityState
    data class Unavailable(
        val reason: String,
        val runtimeDirectoryPath: String
    ) : GhostAvailabilityState
    data class Incompatible(
        val reason: String,
        val detectedArtifactCount: Int
    ) : GhostAvailabilityState
    data class Available(
        val runtimeVersion: String,
        val verifiedCapabilities: Set<GhostCapability>
    ) : GhostAvailabilityState
}

/**
 * Verified local artifact entry discovered on device — never fabricated with placeholder versions/sizes.
 */
data class GhostVerifiedAsset(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val verifiedSha256: String,
    val category: GhostModuleCategory,
    val isActive: Boolean
)

sealed interface GhostOperationResult {
    data class RejectedUnavailable(val reason: String) : GhostOperationResult
    data object Cancelled : GhostOperationResult
    data class Failed(val reason: String) : GhostOperationResult
}

/** 1. Verified availability provider */
interface GhostAvailabilityProvider {
    val availability: StateFlow<GhostAvailabilityState>
    suspend fun refreshAvailability(): GhostAvailabilityState
}

/** 2. Verified capability publisher */
interface GhostCapabilityProvider {
    val verifiedCapabilities: StateFlow<Set<GhostCapability>>
    fun isCapabilityAvailable(capability: GhostCapability): Boolean
}

/** 3. Runtime lifecycle coordinator */
interface GhostLifecycleManager {
    suspend fun initializeIfAvailable(): Boolean
    suspend fun releaseResources()
}

/** 4. App-private GHOST asset inspection & storage manager */
interface GhostAssetManager {
    val inspectedAssets: StateFlow<List<GhostVerifiedAsset>>
    suspend fun scanLocalAssets(): List<GhostVerifiedAsset>
    fun getGhostStoragePath(): String
}

/** 5. Operation execution & cancellation coordinator */
interface GhostOperationCoordinator {
    val isOperationActive: StateFlow<Boolean>
    suspend fun requestCapabilityOperation(
        projectId: String,
        capability: GhostCapability
    ): GhostOperationResult
    fun cancelActiveOperation()
}

/** 6. Top-level application gateway */
interface GhostEngineGateway {
    /** Debug-only evidence collection, independent of approved editing capabilities. */
    val replayAnalyzer: ReplayAnalyzer? get() = null
    val availabilityProvider: GhostAvailabilityProvider
    val capabilityProvider: GhostCapabilityProvider
    val lifecycleManager: GhostLifecycleManager
    val assetManager: GhostAssetManager
    val operationCoordinator: GhostOperationCoordinator
}
