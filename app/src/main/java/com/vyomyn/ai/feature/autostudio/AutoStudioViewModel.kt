package com.vyomyn.ai.feature.autostudio

import android.net.Uri
import com.vyomyn.ai.ghost.api.counterField
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.ReplayHudProfile
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.AutoStudioConfig
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.edit.ReviewSegment
import com.vyomyn.ai.ghost.edit.ScanReview
import com.vyomyn.ai.ghost.edit.ScanReviewDecision
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ExportSettings
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectType
import com.vyomyn.ai.processing.jobs.ActiveExportUiState
import com.vyomyn.ai.processing.jobs.GlobalRunningExportInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.SystemClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.UUID

data class AutoScanReview(
    val readyCount: Int,
    val reviewable: List<CounterChange>,
    val conflicts: List<CounterChange>,
    val dismissedReadChanges: Int,
    val confirmed: Set<String> = emptySet()
) {
    val canBuild: Boolean get() = readyCount > 0 || confirmed.isNotEmpty()
}

data class AutoStudioUiState(
    val step: Int = 1, // Import, optional music, planning/preview, export
    val draftProjectId: String = UUID.randomUUID().toString(),
    val selectedVideos: List<MediaAssetRef> = emptyList(),
    val selectedMusic: MediaAssetRef? = null,
    val preview: ProjectDocument? = null,
    val measured: Float? = null,
    val startedMs: Long = 0,
    val restoring: Boolean = true,
    val exportSettings: ExportSettings = ExportSettings(),
    val scanning: Boolean = false,
    val scanMessage: String? = null,
    val isImporting: Boolean = false,
    val importError: String? = null,
    val savedProjectId: String? = null,
    val statusNotice: String? = null,
    val replayProfile: ReplayHudProfile? = null,
    val replayProfiles: List<ReplayHudProfile> = emptyList(),
    val calibrationOpen: Boolean = false,
    val calibrationRequiresPov: Boolean = false,
    val calibrating: Boolean = false,
    val calibrationMessage: String? = null,
    val gemmaInstalled: Boolean = false,
    val mode: AutoMontageMode = AutoMontageMode.NORMAL,
    val scanReview: AutoScanReview? = null,
    val hasSavedMontage: Boolean = false,
    val reviewingScan: Boolean = false,
    val reviewEventId: String? = null,
    val previewAttempt: Int = 0
)

@OptIn(ExperimentalCoroutinesApi::class)
class AutoStudioViewModel(
    private val container: AppContainer,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    companion object {
        private const val KEY_DRAFT_PROJECT_ID = "auto_draft_project_id"
        private const val KEY_STEP = "auto_step"
        private const val KEY_CALIBRATED_ASSET = "auto_calibrated_asset"
        private const val KEY_CALIBRATION = "auto_replay_calibration"
        private const val KEY_SCAN_SOURCE = "auto_scan_source"
        private const val KEY_SCAN_ASSET = "auto_scan_asset"
        private const val KEY_SCAN_EVENT = "auto_scan_event"
        private const val KEY_SCAN_CONFIRMATIONS = "auto_scan_confirmations"
        private const val KEY_OPEN_SCAN_REVIEW = "auto_open_scan_review"

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                    return AutoStudioViewModel(container, extras.createSavedStateHandle()) as T
                }
            }
    }

    private val initialDraftId: String = savedStateHandle.get<String>(KEY_DRAFT_PROJECT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[KEY_DRAFT_PROJECT_ID] = it }

    private val initialStep: Int = savedStateHandle.get<Int>(KEY_STEP)?.coerceIn(1, 4) ?: 1

    private val _uiState = MutableStateFlow(
        AutoStudioUiState(
            step = initialStep,
            draftProjectId = initialDraftId,
            gemmaInstalled = container.montageService.gemmaInstalled()
        )
    )
    val uiState: StateFlow<AutoStudioUiState> = _uiState.asStateFlow()


    /** Project-scoped export state so Auto Studio only observes its own draft project (Audit C3). */
    val activeExport: StateFlow<ActiveExportUiState> = _uiState
        .map { it.savedProjectId ?: it.draftProjectId }
        .distinctUntilChanged()
        .flatMapLatest { projectId -> container.exportCoordinator.observeExportForProject(projectId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveExportUiState(projectId = initialDraftId))

    val globalActiveExport: StateFlow<GlobalRunningExportInfo?> = container.exportCoordinator.globalActiveJob

    val lowBatteryWarning: StateFlow<Boolean> = container.resourcePolicyManager.policy
        .map { it.lowBatteryWarningRequired }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val calibration = container.ghostGateway.replayAnalyzer?.calibration
    val canCalibrateReplay = calibration != null
    val canAnalyzeReplay = container.ghostGateway.replayAnalyzer != null
    val previewController = container.createPreviewController(montage = true)
    private val policy = container.resourcePolicyManager
    private val repository = container.projectRepository
    private val writes = Mutex()
    private var operation: Job? = null
    private var calibrationJob: Job? = null
    private var previewHeld = false
    private var playhead = 0L
    private var mix: com.vyomyn.ai.ghost.edit.MontageService.Preview? = null
    private var review: ProjectDocument? = null
    private var pendingScan: ReplayEvidence? = null

    private suspend fun cacheScan(assetId: String, scan: ReplayEvidence) {
        val queue = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ScanReview.inspect(scan) }
        val restored = savedStateHandle.get<ArrayList<String>>(KEY_SCAN_CONFIRMATIONS).orEmpty()
            .filter { id -> queue.reviewable.any { it.id == id } }.toSet()
        val event = savedStateHandle.get<String>(KEY_SCAN_EVENT)?.takeIf { id ->
            queue.reviewable.any { it.id == id } || queue.conflicts.any { it.id == id }
        }
        pendingScan = scan
        savedStateHandle[KEY_SCAN_SOURCE] = scan.sourceSha256
        savedStateHandle[KEY_SCAN_ASSET] = assetId
        _uiState.update { it.copy(scanReview = AutoScanReview(queue.ready.size, queue.reviewable,
            queue.conflicts, queue.transientConflicts, restored), reviewEventId = event,
            reviewingScan = savedStateHandle.get<Boolean>(KEY_OPEN_SCAN_REVIEW) == true) }
    }

    private fun clearScan() {
        pendingScan = null
        savedStateHandle.remove<String>(KEY_SCAN_SOURCE)
        savedStateHandle.remove<String>(KEY_SCAN_ASSET)
        savedStateHandle.remove<String>(KEY_SCAN_EVENT)
        savedStateHandle.remove<ArrayList<String>>(KEY_SCAN_CONFIRMATIONS)
        savedStateHandle.remove<Boolean>(KEY_OPEN_SCAN_REVIEW)
        _uiState.update { it.copy(scanReview = null, reviewingScan = false, reviewEventId = null) }
    }

    fun showScanReview(show: Boolean) {
        releasePreview()
        review = null
        savedStateHandle[KEY_OPEN_SCAN_REVIEW] = show
        _uiState.update { it.copy(reviewingScan = show) }
    }

    fun selectScanEvent(id: String?) {
        savedStateHandle[KEY_SCAN_EVENT] = id
        _uiState.update { it.copy(reviewEventId = id) }
    }

    fun retryPlayback() {
        releasePreview()
        _uiState.update { it.copy(previewAttempt = it.previewAttempt + 1, statusNotice = null) }
    }

    private suspend fun buildMix(doc: ProjectDocument) {
        _uiState.update { it.copy(scanMessage = "Preparing montage audio", measured = null) }
        val next = container.montageService.previewMix(doc) { stage, progress ->
            _uiState.update { it.copy(scanMessage = stage, measured = progress) }
        }
        mix?.delete()
        mix = next
    }

    fun reviewSegment(segment: ProjectDocument?) {
        releasePreview()
        review = segment
    }

    init {
        viewModelScope.launch {
            val existing = repository.loadProjectDocument(initialDraftId)
            val defaults = container.preferencesRepository.preferences.first().toDefaultExportSettings()
            val saved = existing?.montagePlan != null
            val exporting = container.exportCoordinator.getExportStateForProject(initialDraftId).state != "IDLE"
            val restoreVideo = existing?.assets?.singleOrNull { it.kind == MediaAssetKind.VIDEO }
            val source = savedStateHandle.get<String>(KEY_SCAN_SOURCE)
            if (restoreVideo != null && source != null && savedStateHandle.get<String>(KEY_SCAN_ASSET) == restoreVideo.id) {
                try {
                    cacheScan(restoreVideo.id, container.montageService.readScan(initialDraftId, source))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    clearScan()
                    _uiState.update { it.copy(statusNotice = "Saved scan could not be restored. Retry analysis.") }
                }
            }
            val step = when {
                saved && exporting && initialStep == 4 -> 4
                saved || (pendingScan != null && initialStep == 3) -> 3
                existing != null -> initialStep.coerceAtMost(2)
                else -> 1
            }
            _uiState.update { it.copy(step = step, restoring = false, savedProjectId = existing?.id, hasSavedMontage = saved,
                selectedVideos = existing?.assets?.filter { a -> a.kind == MediaAssetKind.VIDEO }.orEmpty(),
                selectedMusic = existing?.assets?.firstOrNull { a -> a.id == existing.autoConfig.musicAssetId },
                exportSettings = existing?.exportSettings ?: defaults,
                mode = existing?.autoConfig?.mode ?: AutoMontageMode.NORMAL) }
            if (saved && step == 3) usePlan {}
            else if (!saved) _uiState.value.selectedVideos.singleOrNull()?.let(::verifyPlacement)
        }
        viewModelScope.launch {
            globalActiveExport.collect { if (it != null) releasePreview() }
        }
        viewModelScope.launch {
            policy.policy.collect { if (it.shouldInterruptHeavyBackgroundWork || it.lowMemoryPressure) releasePreview() }
        }
    }

    fun preparePreview(doc: ProjectDocument): Boolean {
        val state = uiState.value
        if (state.scanning || state.step != 3 || state.statusNotice?.startsWith("Preview could not start") == true ||
            (state.preview !== doc && (state.scanReview == null || review !== doc))) return false
        if (previewHeld) return true
        if (policy.exportPending || globalActiveExport.value != null ||
            policy.policy.value.shouldInterruptHeavyBackgroundWork || policy.policy.value.lowMemoryPressure ||
            !policy.mediaStage.tryLock()) return false
        previewHeld = true
        try {
            val source = review
            val prepared = mix.takeIf { source == null }
            previewController.setMontageAudio(prepared?.file,prepared?.effect)
            previewController.prepareForProject(source ?: doc, preservePlayheadUs = if (source == null) playhead else 0L)
        } catch (e: Exception) {
            releasePreview()
            android.util.Log.e("VyomynPreview", "Preview could not start", e)
            _uiState.update { it.copy(statusNotice = "Preview could not start. Retry playback or reopen the saved project. ${e.message.orEmpty()}") }
            return false
        }
        return true
    }

    fun releasePreview() {
        if (!previewHeld) return
        try {
            if (review == null) uiState.value.preview?.let { playhead = previewController.currentTimelinePositionUs(it) }
            previewController.release()
        } finally {
            previewHeld = false
            policy.mediaStage.unlock()
        }
    }

    fun stopForegroundWork() {
        releasePreview()
        operation?.cancel()
        calibrationJob?.cancel()
    }

    override fun onCleared() {
        stopForegroundWork()
        mix?.delete()
        super.onCleared()
    }

    private fun step(value: Int) {
        savedStateHandle[KEY_STEP] = value
        _uiState.update { it.copy(step = value) }
    }

    fun back(onExit: () -> Unit) {
        val state = uiState.value
        when {
            state.scanning -> stopForegroundWork()
            activeExport.value.isRunning -> onExit()
            state.step == 4 -> usePlan {}
            state.step == 3 && state.preview != null -> onExit()
            state.step == 3 -> changeInputs()
            state.step > 1 -> step(state.step - 1)
            else -> onExit()
        }
    }

    fun resumePreview() {
        val doc = uiState.value.preview ?: return
        if (uiState.value.step != 3 || uiState.value.scanning) return
        viewModelScope.launch {
            if (repository.loadProjectDocument(doc.id) != doc) {
                releasePreview()
                _uiState.update { it.copy(preview = null, statusNotice = "Project changed. Continue in Pro Studio.") }
            }
        }
    }

    fun changeInputs() {
        val state = uiState.value
        if (state.scanning || state.hasSavedMontage) return
        releasePreview()
        review = null
        _uiState.update { it.copy(statusNotice = null) }
        step(2)
    }

    fun selectMode(mode: AutoMontageMode) {
        if (uiState.value.mode == mode || uiState.value.isImporting || uiState.value.scanning) return
        _uiState.update { it.copy(mode = mode) }
        persist()
    }

    fun next() {
        if (canCalibrateReplay && uiState.value.replayProfile == null) openCalibration()
        else step(2)
    }

    private fun calibrationTask(block: suspend () -> Unit) {
        if (uiState.value.calibrating || uiState.value.scanning) return
        _uiState.update { it.copy(calibrating = true, calibrationMessage = null) }
        calibrationJob = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(calibrationMessage = e.message ?: "Calibration is unavailable.") }
            } finally {
                _uiState.update { it.copy(calibrating = false) }
            }
        }
    }

    private fun verifyPlacement(asset: MediaAssetRef) {
        val service = calibration ?: return
        calibrationTask {
            val saved = service.profiles()
            _uiState.update { it.copy(replayProfiles = saved) }
            val restore = savedStateHandle.get<String>(KEY_CALIBRATION)
                ?.takeIf { savedStateHandle.get<String>(KEY_CALIBRATED_ASSET) == asset.id }
                ?.let { runCatching { Json.decodeFromString<ReplayHudProfile>(it) }.getOrNull() }
            // An explicitly locked SnD replay must never fall back to unlocked HP.
            val profile = if (restore == null) service.verify(asset) else restore.takeIf { prior ->
                saved.any { it.slot == prior.slot && it.counter.counterField() == prior.counter.counterField() } &&
                    (prior.povTimeUs == null || prior.povTimeUs < asset.durationUs)
            }
            if (uiState.value.selectedVideos.singleOrNull()?.id != asset.id) return@calibrationTask
            _uiState.update {
                it.copy(replayProfile = profile, calibrationOpen = profile == null)
            }
        }
    }

    fun openCalibration() {
        if (!canCalibrateReplay || uiState.value.calibrating || uiState.value.selectedVideos.isEmpty()) return
        _uiState.update { it.copy(calibrationOpen = true, calibrationMessage = null) }
    }

    fun lockReplayPlayer() {
        if (!canCalibrateReplay || uiState.value.calibrating || uiState.value.selectedVideos.isEmpty()) return
        _uiState.update { it.copy(calibrationOpen = true, calibrationRequiresPov = true, calibrationMessage = null) }
    }

    fun closeCalibration() {
        calibrationJob?.cancel()
        _uiState.update { it.copy(calibrationOpen = false, calibrationRequiresPov = false, calibrationMessage = null) }
    }

    suspend fun calibrationPreview(asset: MediaAssetRef, timeUs: Long) = calibration?.preview(asset, timeUs)

    fun confirmCalibration(timeUs: Long, region: HudRegion, slot: Int, povRegion: HudRegion? = null) {
        val service = calibration ?: return
        val asset = uiState.value.selectedVideos.singleOrNull() ?: return
        if (uiState.value.calibrationRequiresPov && povRegion == null) return
        calibrationTask {
            val profile = service.confirm(asset, timeUs, region, slot)
            if (profile != null) {
                val saved = service.profiles()
                clearScan()
                val confirmed = profile.copy(povRegion = povRegion, povTimeUs = timeUs.takeIf { povRegion != null })
                savedStateHandle[KEY_CALIBRATED_ASSET] = asset.id
                savedStateHandle[KEY_CALIBRATION] = Json.encodeToString(ReplayHudProfile.serializer(), confirmed)
                _uiState.update { it.copy(scanReview = null, replayProfile = confirmed,
                    replayProfiles = saved, calibrationOpen = false, calibrationRequiresPov = false) }
                if (uiState.value.step == 1) step(2)
            } else {
                _uiState.update {
                    it.copy(calibrationMessage = "The counter was not consistently readable. Scrub to visible gameplay and draw a tighter box.")
                }
            }
        }
    }

    fun resetCalibration() {
        val service = calibration ?: return
        calibrationTask {
            service.reset()
            clearScan()
            savedStateHandle.remove<String>(KEY_CALIBRATION)
            savedStateHandle.remove<String>(KEY_CALIBRATED_ASSET)
            _uiState.update {
                it.copy(replayProfiles = emptyList(), replayProfile = null, calibrationOpen = true, scanReview = null)
            }
        }
    }

    private fun launchOperation(stage: String, block: suspend () -> Unit) {
        if (uiState.value.scanning || uiState.value.isImporting) return
        releasePreview()
        review = null
        _uiState.update { it.copy(scanning = true, scanMessage = stage, measured = null,
            startedMs = SystemClock.elapsedRealtime(), statusNotice = null) }
        step(3)
        operation = viewModelScope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                _uiState.update { it.copy(statusNotice = "Operation cancelled.") }
                throw cancel
            } catch (e: Exception) {
                _uiState.update { it.copy(statusNotice = e.message ?: "Unable to validate montage.") }
            } finally {
                _uiState.update { it.copy(scanning = false, measured = null, scanMessage = null) }
            }
        }
    }

    fun analyze() {
        val state = uiState.value
        val video = state.selectedVideos.singleOrNull() ?: return
        val analyzer = container.ghostGateway.replayAnalyzer ?: return
        if (state.calibrating) return
        val profile = state.replayProfile
        if (canCalibrateReplay && profile == null) {
            openCalibration()
            return
        }
        if (pendingScan != null && state.scanReview != null) {
            if (state.scanReview.canBuild) buildReviewedMontage() else step(3)
            return
        }
        launchOperation("Preparing gameplay") {
            val draft = writes.withLock { saveInputs() }
            val progress: (String, Float) -> Unit = { name, n ->
                _uiState.update { it.copy(scanMessage = name, measured = n.takeIf { v -> v.isFinite() }) }
            }
            val scan = if (profile != null) analyzer.analyzeCalibrated(draft.id, video, profile, true, progress)
            else analyzer.analyze(draft.id, video, singlePlayerImmersive = true, adaptive = true, progress = progress)
            cacheScan(video.id, scan)
            if (uiState.value.scanReview?.readyCount?.let { it > 0 } == true) {
                finishMontage(draft, scan, ScanReviewDecision())
            }
        }
    }

    fun toggleCandidate(id: String) {
        _uiState.update { state ->
            val queue = state.scanReview ?: return@update state
            if (state.scanning || queue.reviewable.none { it.id == id }) return@update state
            val next = if (id in queue.confirmed) queue.confirmed - id else queue.confirmed + id
            savedStateHandle[KEY_SCAN_CONFIRMATIONS] = ArrayList(next.sorted())
            state.copy(scanReview = queue.copy(confirmed = next))
        }
    }

    fun candidateSource(event: CounterChange): ProjectDocument? {
        val state = uiState.value
        val scan = pendingScan ?: return null
        val asset = state.selectedVideos.singleOrNull() ?: return null
        val queue = state.scanReview ?: return null
        if (event !in queue.reviewable && event !in queue.conflicts) return null
        return ReviewSegment.source(
            ProjectDocument(id = state.draftProjectId, name = asset.displayName, assets = listOf(asset),
                exportSettings = state.exportSettings),
            asset.id, scan.durationUs, event, scan.ownedPovRanges)
    }

    fun buildReviewedMontage() {
        val queue = uiState.value.scanReview?.takeIf { it.canBuild } ?: return
        val scan = pendingScan ?: return
        launchOperation("Planning and validating clips") {
            val draft = writes.withLock {
                if (uiState.value.hasSavedMontage) checkNotNull(repository.loadProjectDocument(uiState.value.draftProjectId))
                else saveInputs()
            }
            finishMontage(draft, scan, ScanReviewDecision(queue.confirmed.sorted()))
        }
    }

    fun recalibrateAndRescan() {
        clearScan()
        _uiState.update { it.copy(statusNotice = null) }
        releasePreview()
        step(1)
        openCalibration()
    }

    private suspend fun finishMontage(draft: ProjectDocument, scan: ReplayEvidence, decision: ScanReviewDecision) {
        _uiState.update { it.copy(scanMessage = "Planning and validating clips", measured = null) }
        val doc = container.montageService.resolve(draft, scan, review = decision) { stage ->
            _uiState.update { it.copy(scanMessage = stage, measured = null) }
        }
        _uiState.update { it.copy(scanMessage = "Saving montage") }
        check(repository.loadProjectDocument(doc.id) == draft) { "Draft changed during analysis." }
        val saved = repository.commitProjectNow(doc).getOrThrow()
        playhead = 0L
        mix?.delete()
        mix = null
        showScanReview(false)
        _uiState.update { it.copy(preview = null, savedProjectId = saved.id, hasSavedMontage = true) }
        buildMix(saved)
        _uiState.update { it.copy(preview = saved,
            statusNotice = if (it.gemmaInstalled && doc.gemmaSelection == null)
                "GHOST used native creative editing." else null) }
    }

    // Reload and check the immutable preview before Pro handoff or export. Never rebuild clips here.
    fun usePlan(ready: (ProjectDocument) -> Unit) {
        val state = uiState.value
        launchOperation("Checking source and saved montage") {
            val doc = checkNotNull(repository.loadProjectDocument(state.draftProjectId))
            require(state.preview == null || state.preview == doc) { "Project changed. Open the latest version in Pro Studio." }
            container.montageService.resolve(doc)
            if (state.preview == null || (com.vyomyn.ai.media.audio.MontageAudio.active(doc) && mix?.exists() != true)) {
                buildMix(doc)
            }
            check(repository.loadProjectDocument(doc.id) == doc) { "Project changed while checking the source." }
            _uiState.update { it.copy(preview = doc) }
            ready(doc)
        }
    }

    fun startDirectMedia3Export() = usePlan { doc ->
        checkNotNull(container.exportCoordinator.startExport(doc, fromPreview = true)) { "Another export is running." }
        _uiState.update { it.copy(startedMs = SystemClock.elapsedRealtime()) }
        step(4)
    }

    fun cancelExport() = container.exportCoordinator.cancelExportForProject(uiState.value.draftProjectId)

    private fun importAsset(uri: Uri, kind: MediaAssetKind) {
        val state = uiState.value
        if (state.isImporting || state.calibrating || state.scanning || state.preview != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, importError = null) }
            try {
                val asset = container.mediaImportManager.importMediaUri(state.draftProjectId, uri, kind).getOrThrow()
                if (kind == MediaAssetKind.VIDEO) clearScan()
                _uiState.update {
                    if (kind == MediaAssetKind.VIDEO) it.copy(selectedVideos = listOf(asset), replayProfile = null,
                        calibrationMessage = null, calibrationOpen = false, scanReview = null)
                    else it.copy(selectedMusic = asset)
                }
                writes.withLock { saveInputs() }
                if (kind == MediaAssetKind.VIDEO) verifyPlacement(asset)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(importError = e.message ?: "Cannot import media.") }
            } finally {
                _uiState.update { it.copy(isImporting = false) }
            }
        }
    }

    fun importGemma(uri: Uri) {
        if (uiState.value.isImporting || uiState.value.scanning || uiState.value.calibrating) return
        _uiState.update { it.copy(isImporting = true, importError = null) }
        viewModelScope.launch {
            try {
                container.montageService.installGemma(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(importError = e.message ?: "Unable to import E4B.") }
            } finally {
                _uiState.update { it.copy(isImporting = false,
                    gemmaInstalled = container.montageService.gemmaInstalled()) }
            }
        }
    }

    fun importVideo(uri: Uri) = importAsset(uri, MediaAssetKind.VIDEO)
    fun importMusicUri(uri: Uri) = importAsset(uri, MediaAssetKind.AUDIO)
    fun clearMusic() {
        _uiState.update { it.copy(selectedMusic = null) }
        persist()
    }

    fun clearAllVideos() {
        if (uiState.value.isImporting || uiState.value.calibrating) return
        clearScan()
        _uiState.update { it.copy(selectedVideos = emptyList(), importError = null, scanReview = null,
            replayProfile = null, calibrationOpen = false, calibrationMessage = null) }
        persist()
    }

    fun setExportOutput(resolution: ExportResolution, fps: Int) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(resolution = resolution, frameRate = fps)) }
        persist()
    }

    fun setExportAspectRatio(aspectRatio: AspectRatio) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(aspectRatio = aspectRatio)) }
        persist()
    }

    private fun persist() {
        viewModelScope.launch {
            runCatching { writes.withLock { saveInputs() } }
                .onFailure { e -> _uiState.update { it.copy(importError = e.message) } }
        }
    }

    private suspend fun saveInputs(): ProjectDocument {
        val s = uiState.value
        val old = repository.loadProjectDocument(s.draftProjectId)
        require(old == null || (old.montagePlan == null && old.videoClips.isEmpty() &&
            old.audioClips.isEmpty() && old.textOverlays.isEmpty() && old.imageOverlays.isEmpty())) {
            "Existing timeline preserved. Open it in Pro Studio or create a new draft."
        }
        val doc = ProjectDocument(
            id = s.draftProjectId, name = (s.selectedVideos.firstOrNull()?.displayName?.substringBeforeLast('.')
                ?: "Gameplay") + " · Montage", type = ProjectType.MONTAGE,
            createdAtMs = old?.createdAtMs ?: System.currentTimeMillis(), revision = (old?.revision ?: 0L) + 1L,
            aspectRatio = s.exportSettings.aspectRatio, assets = s.selectedVideos + listOfNotNull(s.selectedMusic),
            autoConfig = AutoStudioConfig(targetDurationUs = 0, musicAssetId = s.selectedMusic?.id,
                musicLabel = s.selectedMusic?.displayName ?: "No Music", mode = s.mode), exportSettings = s.exportSettings,
            thumbnailPath = old?.thumbnailPath ?: s.selectedVideos.firstOrNull()?.let {
                container.mediaImportManager.saveProjectCoverThumbnail(s.draftProjectId, it)
            }
        )
        return repository.commitProjectNow(doc).getOrThrow()
    }
}
