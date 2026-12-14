package com.vyomyn.ai.feature.prostudio

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.UiWorkloadMode
import com.vyomyn.ai.data.database.ExportRecordEntity
import com.vyomyn.ai.data.repository.SaveState
import com.vyomyn.ai.domain.editing.EditResult
import com.vyomyn.ai.domain.editing.EditorHistoryManager
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.editing.TimelineTimeMap
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.AudioSourceType
import com.vyomyn.ai.domain.model.BitratePreset
import com.vyomyn.ai.domain.model.ClipTransition
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.LayerTransform
import com.vyomyn.ai.domain.model.MaskConfig
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MotionEffectConfig
import com.vyomyn.ai.domain.model.NormalizedCrop
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import com.vyomyn.ai.domain.model.ProjectType
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextAnimationType
import com.vyomyn.ai.domain.model.TextOverlayItem
import com.vyomyn.ai.domain.model.TransformKeyframe
import com.vyomyn.ai.domain.model.VideoClip
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.media.audio.VoiceOverState
import com.vyomyn.ai.media.effects.VyomynLutFactory
import com.vyomyn.ai.media.playback.MediaPreviewController
import com.vyomyn.ai.processing.jobs.ActiveExportUiState
import com.vyomyn.ai.processing.jobs.GlobalRunningExportInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class ProToolCategory(val label: String) {
    EDIT("Edit"),
    AUDIO("Audio"),
    EFFECTS("Effects"),
    TEXT("Text"),
    GHOST("GHOST")
}

enum class ProActivePanel {
    NONE,
    TRIM,
    SPEED,
    CROP_TRANSFORM,
    KEYFRAMES_MASK,
    EFFECTS,
    COLOUR_AUDIO,
    TEXT_EDITOR,
    GHOST_ASSIST
}

sealed interface ActiveSelection {
    data class Video(val clipId: String) : ActiveSelection
    data class Audio(val clipId: String) : ActiveSelection
    data class Text(val overlayId: String) : ActiveSelection
    data class Image(val overlayId: String) : ActiveSelection
}

data class ProStudioUiState(
    val isLoading: Boolean = true,
    val document: ProjectDocument? = null,
    val playheadUs: Long = 0L,
    val isPlaying: Boolean = false,
    val isFullscreenPreview: Boolean = false,
    val showBeforeAfterOriginal: Boolean = false,
    val activeCategory: ProToolCategory = ProToolCategory.EDIT,
    val activePanel: ProActivePanel = ProActivePanel.NONE,
    val activeSelection: ActiveSelection? = null,
    val selectedVideoClipId: String? = null,
    val selectedAudioClipId: String? = null,
    val selectedTextOverlayId: String? = null,
    val selectedImageOverlayId: String? = null,
    val timelineZoomPxPerSec: Float = 44f,
    val snapEnabled: Boolean = true,
    val autosaveEnabled: Boolean = true,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val thumbnailsByAssetId: Map<String, Bitmap> = emptyMap(),
    val waveformsByAssetId: Map<String, List<Float>> = emptyMap(),
    val activeProxyAssetIds: Set<String> = emptySet(),
    val statusNotice: String? = null,
    val isBusyMediaOp: Boolean = false
) {
    val selectedVideoClip: VideoClip?
        get() = document?.videoClips?.find { it.id == selectedVideoClipId }
            ?: document?.videoClips?.firstOrNull()

    val selectedAudioClip: AudioClip?
        get() = document?.audioClips?.find { it.id == selectedAudioClipId }
            ?: document?.audioClips?.firstOrNull()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProStudioViewModel(
    private val container: AppContainer,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    companion object {
        private const val KEY_PROJECT_ID = "pro_active_project_id"
        private const val LEASE_PLAYBACK = "pro_preview_playback"
        private const val LEASE_SCRUB = "pro_timeline_scrub"
        private const val MAX_UI_THUMBS = 16

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                    return ProStudioViewModel(container, extras.createSavedStateHandle()) as T
                }
            }
    }

    private val history = EditorHistoryManager(maxHistoryDepth = 50)
    val previewController: MediaPreviewController = container.createPreviewController()

    private val _uiState = MutableStateFlow(ProStudioUiState())
    val uiState: StateFlow<ProStudioUiState> = _uiState.asStateFlow()

    val saveState: StateFlow<SaveState> = container.projectRepository.saveState
    val ghostAvailability: StateFlow<GhostAvailabilityState> = container.ghostGateway.availabilityProvider.availability
    val voiceOverState: StateFlow<VoiceOverState> = container.voiceOverRecorder.state
    val deviceCapabilities: DeviceMediaCapabilities get() = container.deviceCapabilities
    val deviceCapabilitiesFlow: StateFlow<DeviceMediaCapabilities> = container.deviceCapabilitiesFlow

    /** Strictly project-scoped export state so Project B never sees Project A's export (Audit C3). */
    val activeExport: StateFlow<ActiveExportUiState> = _uiState
        .map { it.document?.id ?: savedStateHandle.get<String>(KEY_PROJECT_ID) }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(ActiveExportUiState())
            else container.exportCoordinator.observeExportForProject(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveExportUiState())

    val globalActiveExport: StateFlow<GlobalRunningExportInfo?> = container.exportCoordinator.globalActiveJob

    val exportHistory: StateFlow<List<ExportRecordEntity>> = _uiState
        .map { it.document?.id ?: savedStateHandle.get<String>(KEY_PROJECT_ID) }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList())
            else container.projectRepository.observeExportsForProject(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val lowBatteryWarning: StateFlow<Boolean> = container.resourcePolicyManager.policy
        .map { it.lowBatteryWarningRequired }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private var playbackTickerJob: Job? = null
    private var projectLoadJob: Job? = null
    private var mediaVisualsJob: Job? = null
    private val loadGate = ProjectLoadGate()

    init {
        // Observe live user preferences (snap & autosave toggles — Audit G4)
        viewModelScope.launch {
            container.preferencesRepository.preferences.collect { prefs ->
                _uiState.update {
                    it.copy(
                        snapEnabled = prefs.snapToTimelineEnabled,
                        autosaveEnabled = prefs.autosaveEnabled
                    )
                }
            }
        }

        viewModelScope.launch {
            globalActiveExport.collect { job ->
                val doc = _uiState.value.document ?: return@collect
                val prepared = ghostPreview ?: return@collect
                if (doc.montagePlan?.revision != doc.revision) return@collect
                if (job != null) previewController.release()
                else if (previewController.player == null && prepared.exists()) {
                    previewController.setMontageAudio(prepared.file,prepared.effect)
                    previewController.prepareForProject(doc,preservePlayheadUs = _uiState.value.playheadUs)
                }
            }
        }

        // Observe real ExoPlayer events (EOF, errors — Audit E10)
        viewModelScope.launch {
            previewController.events.collect { ev ->
                if (ev.ended && _uiState.value.isPlaying) {
                    stopPlaybackTicker()
                    container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
                    _uiState.update { it.copy(isPlaying = false) }
                }
                if (ev.errorMessage != null) {
                    stopPlaybackTicker()
                    container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
                    _uiState.update { it.copy(isPlaying = false, statusNotice = ev.errorMessage) }
                }
            }
        }

        // Observe completed preview proxies and seamlessly switch preview to proxy (never export! — Audit P1)
        viewModelScope.launch {
            container.proxyMediaManager.proxiesByAssetId.collect { proxyMap ->
                val doc = _uiState.value.document ?: return@collect
                val relevant = doc.assets.mapNotNull { a -> proxyMap[a.id]?.let { a.id to it } }.toMap()
                if (relevant.keys != _uiState.value.activeProxyAssetIds) {
                    _uiState.update { it.copy(activeProxyAssetIds = relevant.keys) }
                    previewController.prepareForProject(doc, relevant, preservePlayheadUs = _uiState.value.playheadUs)
                }
            }
        }
    }

    private var ghostPreview: com.vyomyn.ai.ghost.edit.MontageService.Preview? = null

    fun openProject(projectId: String) {
        val ticket = loadGate.begin(projectId)
        projectLoadJob?.cancel()
        mediaVisualsJob?.cancel()
        savedStateHandle[KEY_PROJECT_ID] = projectId
        stopPlaybackTicker()
        container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        container.resourcePolicyManager.releaseRefreshLease(LEASE_SCRUB)
        previewController.release()
        previewController.setMontageAudio(null)
        ghostPreview?.delete()
        ghostPreview = null
        history.clear()
        // Clear the old project synchronously, before any suspend point.
        _uiState.update { it.copy(isLoading = true, document = null, statusNotice = null,
            isPlaying = false, playheadUs = 0, activeSelection = null,
            selectedVideoClipId = null, selectedAudioClipId = null,
            selectedTextOverlayId = null, selectedImageOverlayId = null,
            activeProxyAssetIds = emptySet(), thumbnailsByAssetId = emptyMap(),
            waveformsByAssetId = emptyMap(), canUndo = false, canRedo = false) }
        projectLoadJob = viewModelScope.launch {
            var prepared: com.vyomyn.ai.ghost.edit.MontageService.Preview? = null
            try {
                val doc = container.projectRepository.loadProjectDocument(projectId)
                    ?: error("Project could not be loaded.")
                if (!loadGate.accepts(ticket)) return@launch
                check(doc.id == projectId) { "Loaded project identity mismatch." }
                if (doc.montagePlan?.revision == doc.revision) {
                    container.montageService.resolve(doc)
                    if (!loadGate.accepts(ticket)) return@launch
                    prepared = container.montageService.previewMix(doc)
                    if (!loadGate.accepts(ticket)) return@launch
                }
                ghostPreview = prepared
                previewController.setMontageAudio(prepared?.file, prepared?.effect)
                prepared = null
                applyLoadedDocument(doc)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (loadGate.accepts(ticket)) {
                    previewController.release()
                    previewController.setMontageAudio(null)
                    ghostPreview?.delete()
                    ghostPreview = null
                    _uiState.update { it.copy(isLoading = false, document = null,
                        statusNotice = e.message ?: "Project could not be opened.") }
                }
            } finally {
                prepared?.delete()
            }
        }
    }

    fun openProjectIfNeeded(projectId: String) {
        if (_uiState.value.document?.id == projectId && !_uiState.value.isLoading) return
        openProject(projectId)
    }

    fun createNewProject(
        name: String,
        aspectRatio: AspectRatio,
        videoUris: List<Uri>,
        onCreated: (String) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true, statusNotice = null) }
            val projectId = UUID.randomUUID().toString()
            val prefs = container.preferencesRepository.preferences.first()
            val assets = ArrayList<MediaAssetRef>()
            var lastImportError: String? = null
            for (uri in videoUris) {
                container.mediaImportManager.importMediaUri(projectId, uri, MediaAssetKind.VIDEO)
                    .onSuccess { assets.add(it) }
                    .onFailure { lastImportError = it.message }
            }
            var cursor = 0L
            val clips = assets.map { asset ->
                val dur = asset.durationUs.coerceAtLeast(TimelineEditorEngine.MIN_CLIP_DURATION_US)
                val c = VideoClip(
                    assetId = asset.id,
                    trackIndex = 0,
                    timelineStartUs = cursor,
                    sourceStartUs = 0L,
                    sourceEndUs = dur
                )
                cursor += dur
                c
            }
            val cover = assets.firstOrNull()?.let { container.mediaImportManager.saveProjectCoverThumbnail(projectId, it) }
            val doc = ProjectDocument(
                id = projectId,
                name = name.trim().ifBlank { "Untitled Edit" },
                type = ProjectType.EDIT,
                status = ProjectStatus.DRAFT,
                aspectRatio = aspectRatio,
                assets = assets,
                videoClips = clips,
                exportSettings = prefs.toDefaultExportSettings().copy(aspectRatio = aspectRatio),
                thumbnailPath = cover
            )
            container.projectRepository.commitProjectNow(doc)
            _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = lastImportError) }
            onCreated(doc.id)
        }
    }

    private fun applyLoadedDocument(doc: ProjectDocument) {
        val proxyMap = container.proxyMediaManager.proxiesByAssetId.value
        previewController.prepareForProject(doc, proxyMap)
        if (ghostPreview == null) container.proxyMediaManager.requestProxiesForAssets(doc.assets)

        val firstVideoId = doc.videoClips.firstOrNull()?.id
        _uiState.update {
            it.copy(
                isLoading = false,
                document = doc,
                activeSelection = firstVideoId?.let { id -> ActiveSelection.Video(id) },
                selectedVideoClipId = firstVideoId,
                selectedAudioClipId = doc.audioClips.firstOrNull()?.id,
                selectedTextOverlayId = doc.textOverlays.firstOrNull()?.id,
                selectedImageOverlayId = doc.imageOverlays.firstOrNull()?.id,
                playheadUs = 0L,
                isPlaying = false,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }
        if (ghostPreview == null) loadMediaVisualsAsync(doc)
    }

    private fun loadMediaVisualsAsync(doc: ProjectDocument) {
        val policy = container.resourcePolicyManager.policy.value
        if (!policy.allowSpeculativeThumbnails) return
        mediaVisualsJob?.cancel()
        val ticket = loadGate.current ?: return
        mediaVisualsJob = viewModelScope.launch {
            doc.assets.filter { !it.isMissing }.take(MAX_UI_THUMBS).forEach { asset ->
                if (!loadGate.accepts(ticket)) return@launch
                if (asset.kind == MediaAssetKind.VIDEO || asset.kind == MediaAssetKind.IMAGE) {
                    val bmp = container.mediaImportManager.getScaledThumbnail(asset)
                    if (!loadGate.accepts(ticket)) return@launch
                    if (bmp != null) {
                        _uiState.update { s ->
                            val nextMap = (s.thumbnailsByAssetId + (asset.id to bmp))
                                .entries.toList().takeLast(MAX_UI_THUMBS).associate { it.key to it.value }
                            s.copy(thumbnailsByAssetId = nextMap)
                        }
                    }
                }
                if (asset.hasAudio || asset.kind == MediaAssetKind.AUDIO) {
                    val peaks = container.mediaImportManager.extractAudioWaveformPeaks(asset, bucketCount = 48)
                    if (!loadGate.accepts(ticket)) return@launch
                    _uiState.update { s ->
                        s.copy(waveformsByAssetId = s.waveformsByAssetId + (asset.id to peaks))
                    }
                }
            }
        }
    }

    private fun mutateDocument(
        continuous: Boolean = false,
        mutation: (ProjectDocument) -> ProjectDocument
    ) {
        val current = _uiState.value.document ?: return
        val next = mutation(current)
        if (next == current) return

        if (!continuous) {
            history.recordBeforeMutation(current)
        }
        val preservedPlayhead = _uiState.value.playheadUs.coerceIn(0L, next.totalDurationUs.coerceAtLeast(0L))
        previewController.prepareForProject(
            next,
            container.proxyMediaManager.proxiesByAssetId.value,
            preservePlayheadUs = preservedPlayhead
        )
        _uiState.update {
            it.copy(
                document = next,
                playheadUs = preservedPlayhead,
                selectedVideoClipId = it.selectedVideoClipId?.takeIf { id -> next.videoClips.any { c -> c.id == id } }
                    ?: next.videoClips.firstOrNull()?.id,
                selectedAudioClipId = it.selectedAudioClipId?.takeIf { id -> next.audioClips.any { c -> c.id == id } }
                    ?: next.audioClips.firstOrNull()?.id,
                selectedTextOverlayId = it.selectedTextOverlayId?.takeIf { id -> next.textOverlays.any { t -> t.id == id } }
                    ?: next.textOverlays.firstOrNull()?.id,
                selectedImageOverlayId = it.selectedImageOverlayId?.takeIf { id -> next.imageOverlays.any { img -> img.id == id } }
                    ?: next.imageOverlays.firstOrNull()?.id,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }

        if (continuous) {
            if (_uiState.value.autosaveEnabled) {
                container.projectRepository.scheduleAutosave(next)
            }
        } else {
            viewModelScope.launch {
                container.projectRepository.commitProjectNow(next)
            }
        }
    }

    fun recordUndoCheckpoint() {
        val current = _uiState.value.document ?: return
        history.recordBeforeMutation(current)
        _uiState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun commitContinuousAdjustment() {
        val current = _uiState.value.document ?: return
        viewModelScope.launch {
            container.projectRepository.commitProjectNow(current)
        }
    }

    fun saveNow() {
        val current = _uiState.value.document ?: return
        viewModelScope.launch {
            container.projectRepository.commitProjectNow(current)
                .onSuccess { _uiState.update { it.copy(statusNotice = "Project saved") } }
                .onFailure { err -> _uiState.update { it.copy(statusNotice = err.message ?: "Save failed") } }
        }
    }

    fun undo() {
        val current = _uiState.value.document ?: return
        val prev = history.undo(current) ?: return
        val preserved = _uiState.value.playheadUs.coerceIn(0L, prev.totalDurationUs.coerceAtLeast(0L))
        previewController.prepareForProject(prev, container.proxyMediaManager.proxiesByAssetId.value, preserved)
        _uiState.update {
            it.copy(
                document = prev,
                playheadUs = preserved,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                statusNotice = "Undone"
            )
        }
        viewModelScope.launch { container.projectRepository.commitProjectNow(prev) }
    }

    fun redo() {
        val current = _uiState.value.document ?: return
        val next = history.redo(current) ?: return
        val preserved = _uiState.value.playheadUs.coerceIn(0L, next.totalDurationUs.coerceAtLeast(0L))
        previewController.prepareForProject(next, container.proxyMediaManager.proxiesByAssetId.value, preserved)
        _uiState.update {
            it.copy(
                document = next,
                playheadUs = preserved,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                statusNotice = "Redone"
            )
        }
        viewModelScope.launch { container.projectRepository.commitProjectNow(next) }
    }

    // --- Playback & Timeline Controls (Multi-Lease 144 Hz Integrated) ---

    fun togglePlayPause() {
        val doc = _uiState.value.document ?: return
        val playing = previewController.togglePlayPause()
        _uiState.update { it.copy(isPlaying = playing) }
        if (playing) {
            val fps = doc.assets.firstOrNull()?.frameRate ?: 30f
            container.resourcePolicyManager.acquireRefreshLease(LEASE_PLAYBACK, UiWorkloadMode.VIDEO_PLAYBACK, fps)
            startPlaybackTicker()
        } else {
            stopPlaybackTicker()
            container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        }
    }

    fun stepFrame(deltaFrames: Int) {
        val doc = _uiState.value.document ?: return
        stopPlaybackTicker()
        container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        val newPos = previewController.stepFrame(deltaFrames, doc, _uiState.value.playheadUs)
        _uiState.update { it.copy(isPlaying = false, playheadUs = newPos) }
    }

    fun seekToUs(rawUs: Long, isDragging: Boolean = false) {
        val doc = _uiState.value.document ?: return
        val clamped = rawUs.coerceIn(0L, doc.totalDurationUs.coerceAtLeast(0L))
        val effective = if (_uiState.value.snapEnabled && isDragging) {
            TimelineEditorEngine.snapTimeUs(doc, clamped)
        } else {
            clamped
        }
        previewController.seekToTimelineUs(effective, doc)
        _uiState.update { it.copy(playheadUs = effective) }
        if (isDragging) {
            container.resourcePolicyManager.acquireRefreshLease(LEASE_SCRUB, UiWorkloadMode.TIMELINE_DRAG_SCRUB)
        }
    }

    fun onTimelineDragEnded() {
        container.resourcePolicyManager.releaseRefreshLease(LEASE_SCRUB)
    }

    private fun startPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = viewModelScope.launch {
            while (isActive && _uiState.value.isPlaying) {
                val doc = _uiState.value.document ?: break
                val pos = previewController.currentTimelinePositionUs(doc)
                _uiState.update { it.copy(playheadUs = pos) }
                delay(16L)
            }
        }
    }

    private fun stopPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = null
    }

    fun toggleFullscreen() = _uiState.update { it.copy(isFullscreenPreview = !it.isFullscreenPreview) }
    fun setBeforeAfterOriginal(showOriginal: Boolean) = _uiState.update { it.copy(showBeforeAfterOriginal = showOriginal) }

    fun selectCategory(cat: ProToolCategory) {
        container.resourcePolicyManager.acquireTimedRefreshLease("pro_tool_switch", UiWorkloadMode.CONTROL_ANIMATION, 350L)
        _uiState.update { it.copy(activeCategory = cat) }
    }

    fun openPanel(panel: ProActivePanel) {
        container.resourcePolicyManager.acquireTimedRefreshLease("pro_panel_anim", UiWorkloadMode.CONTROL_ANIMATION, 350L)
        _uiState.update { it.copy(activePanel = panel) }
    }

    fun selectVideoClip(id: String) = _uiState.update {
        it.copy(selectedVideoClipId = id, activeSelection = ActiveSelection.Video(id))
    }

    fun selectAudioClip(id: String) = _uiState.update {
        it.copy(selectedAudioClipId = id, activeSelection = ActiveSelection.Audio(id))
    }

    fun selectTextOverlay(id: String) = _uiState.update {
        it.copy(selectedTextOverlayId = id, activeSelection = ActiveSelection.Text(id))
    }

    fun selectImageOverlay(id: String) = _uiState.update {
        it.copy(selectedImageOverlayId = id, activeSelection = ActiveSelection.Image(id))
    }

    fun deleteActiveSelection() {
        when (val sel = _uiState.value.activeSelection) {
            is ActiveSelection.Audio -> {
                mutateDocument { TimelineEditorEngine.deleteAudioClip(it, sel.clipId) }
                _uiState.update { it.copy(statusNotice = "Audio clip removed") }
            }
            is ActiveSelection.Text -> {
                mutateDocument { TimelineEditorEngine.deleteTextOverlay(it, sel.overlayId) }
                _uiState.update { it.copy(statusNotice = "Text overlay removed") }
            }
            is ActiveSelection.Image -> {
                mutateDocument { TimelineEditorEngine.deleteImageOverlay(it, sel.overlayId) }
                _uiState.update { it.copy(statusNotice = "Image overlay removed") }
            }
            is ActiveSelection.Video, null -> deleteSelectedClip()
        }
    }

    fun toggleSnap() = _uiState.update { it.copy(snapEnabled = !it.snapEnabled) }
    fun adjustZoom(factor: Float) = _uiState.update {
        it.copy(timelineZoomPxPerSec = (it.timelineZoomPxPerSec * factor).coerceIn(16f, 180f))
    }
    fun clearNotice() = _uiState.update { it.copy(statusNotice = null) }

    // --- Video Operations ---

    fun importAdditionalVideos(uris: List<Uri>) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true) }
            var lastErr: String? = null
            for (uri in uris) {
                container.mediaImportManager.importMediaUri(doc.id, uri, MediaAssetKind.VIDEO)
                    .onSuccess { asset ->
                        mutateDocument { TimelineEditorEngine.appendVideoClip(it, asset) }
                        container.proxyMediaManager.requestProxiesForAssets(listOf(asset))
                        loadMediaVisualsAsync(_uiState.value.document ?: return@onSuccess)
                    }
                    .onFailure { lastErr = it.message }
            }
            _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = lastErr) }
        }
    }

    fun splitSelectedClip() {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        val playhead = _uiState.value.playheadUs
        when (val res = TimelineEditorEngine.splitClipAtResult(doc, clip.id, playhead)) {
            is EditResult.Applied -> {
                mutateDocument { res.document }
                _uiState.update { it.copy(statusNotice = "Clip split at ${playhead / 1_000_000}.${(playhead % 1_000_000) / 100_000}s") }
            }
            is EditResult.Rejected -> {
                _uiState.update { it.copy(statusNotice = res.reason) }
            }
        }
    }

    fun trimSelectedClip(newStartUs: Long, newEndUs: Long, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { TimelineEditorEngine.trimClip(it, clip.id, newStartUs, newEndUs) }
    }

    fun duplicateSelectedClip() {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.duplicateClip(it, clip.id) }
        _uiState.update { it.copy(statusNotice = "Clip duplicated") }
    }

    fun deleteSelectedClip() {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.deleteClip(it, clip.id) }
        _uiState.update { it.copy(statusNotice = "Clip removed from timeline (original media intact)") }
    }

    fun reorderSelectedClip(moveBy: Int) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.reorderClip(it, clip.id, moveBy) }
    }

    fun mergeSelectedWithNext() {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        when (val res = TimelineEditorEngine.mergeWithNextClipResult(doc, clip.id)) {
            is EditResult.Applied -> {
                mutateDocument { res.document }
                _uiState.update { it.copy(statusNotice = res.notice ?: "Adjacent clips merged") }
            }
            is EditResult.Rejected -> {
                _uiState.update { it.copy(statusNotice = res.reason) }
            }
        }
    }

    fun rotateSelectedClip() {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.rotateClip90(it, clip.id) }
    }

    fun flipSelectedClip(horizontal: Boolean) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.flipClip(it, clip.id, horizontal) }
    }

    fun toggleReverseSelectedClip() {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.toggleReverseClip(it, clip.id) }
        val reversed = _uiState.value.selectedVideoClip?.isReversed == true
        _uiState.update {
            it.copy(
                statusNotice = if (reversed) {
                    "Reverse enabled (bounded GOP reverse pass runs automatically during export)"
                } else {
                    "Reverse cleared"
                }
            )
        }
    }

    fun captureAndInsertFreezeFrame() {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        val asset = doc.assets.find { it.id == clip.assetId } ?: return
        val playhead = _uiState.value.playheadUs
        val offsetInClip = (playhead - clip.timelineStartUs).coerceIn(0L, clip.timelineDurationUs)
        val sourceTime = clip.sourceStartUs + TimelineTimeMap.editOffsetToSourceOffsetUs(clip, offsetInClip)

        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true) }
            container.mediaImportManager.captureFreezeFrame(doc.id, asset, sourceTime)
                .onSuccess { framePath ->
                    mutateDocument {
                        TimelineEditorEngine.insertFreezeFrame(it, clip.id, playhead, framePath, 2_000_000L)
                    }
                    _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = "2.0s Freeze Frame inserted") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = "Freeze frame failed: ${err.message}") }
                }
        }
    }

    fun setClipSpeed(speed: Float, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { TimelineEditorEngine.setClipSpeed(it, clip.id, speed) }
    }

    fun setClipSpeedRamp(points: List<SpeedRampPoint>) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setSpeedRamp(it, clip.id, points) }
    }

    fun setClipCrop(crop: NormalizedCrop, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { TimelineEditorEngine.setCrop(it, clip.id, crop) }
    }

    fun setClipTransform(transform: LayerTransform, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { TimelineEditorEngine.setTransform(it, clip.id, transform) }
    }

    fun addKeyframeAtPlayhead() {
        val clip = _uiState.value.selectedVideoClip ?: return
        val offset = (_uiState.value.playheadUs - clip.timelineStartUs).coerceIn(0L, clip.timelineDurationUs)
        val kf = TransformKeyframe(timeOffsetUs = offset, transform = clip.transform)
        mutateDocument { TimelineEditorEngine.upsertKeyframe(it, clip.id, kf) }
        _uiState.update { it.copy(statusNotice = "Keyframe added at ${offset / 1000} ms") }
    }

    fun deleteKeyframe(keyframeId: String) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.deleteKeyframe(it, clip.id, keyframeId) }
    }

    fun setClipMask(mask: MaskConfig) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setMask(it, clip.id, mask) }
    }

    fun setClipBlendMode(mode: LayerBlendMode) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setBlendMode(it, clip.id, mode) }
    }

    // --- Effects & Colour ---

    fun setClipTransition(incoming: Boolean, transition: ClipTransition) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setTransition(it, clip.id, incoming, transition) }
    }

    fun setClipMotionEffect(effect: MotionEffectConfig) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setMotionEffect(it, clip.id, effect) }
    }

    fun updateClipColorGrade(grade: ColorGradeSettings, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { TimelineEditorEngine.setColorGrade(it, clip.id, grade) }
    }

    fun resetClipColorGrade() {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setColorGrade(it, clip.id, ColorGradeSettings()) }
    }

    /** Copies & validates .cube LUT strictly off the main thread (Audit E23, P5). */
    fun importCustomCubeLut(uri: Uri) {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true) }
            val result = withContext(Dispatchers.IO) {
                val copied = container.storageManager.copyUriToManagedStorage(doc.id, uri, "cube")
                if (copied.isFailure) return@withContext copied
                val file = copied.getOrThrow()
                val validation = VyomynLutFactory.validateCubeFile(file)
                if (validation.isFailure) {
                    runCatching { file.delete() }
                    return@withContext Result.failure<File>(
                        validation.exceptionOrNull() ?: IllegalArgumentException("Invalid .cube 3D LUT file")
                    )
                }
                Result.success(file)
            }
            result.onSuccess { file ->
                mutateDocument {
                    TimelineEditorEngine.setColorGrade(
                        it,
                        clip.id,
                        clip.colorGrade.copy(customLutPath = file.absolutePath, lutPresetId = null)
                    )
                }
                _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = "3D LUT (.cube) validated & applied") }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = "LUT rejected: ${err.message}") }
            }
        }
    }

    // --- Audio Operations ---

    fun importLocalMusic(uri: Uri) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true) }
            container.mediaImportManager.importMediaUri(doc.id, uri, MediaAssetKind.AUDIO)
                .onSuccess { asset ->
                    val clip = AudioClip(
                        assetId = asset.id,
                        label = asset.displayName,
                        sourceType = AudioSourceType.MUSIC,
                        timelineStartUs = _uiState.value.playheadUs,
                        sourceStartUs = 0L,
                        sourceEndUs = asset.durationUs
                    )
                    mutateDocument { TimelineEditorEngine.addAudioClip(it, asset, clip) }
                    loadMediaVisualsAsync(_uiState.value.document ?: return@onSuccess)
                    _uiState.update {
                        it.copy(
                            isBusyMediaOp = false,
                            selectedAudioClipId = clip.id,
                            activeSelection = ActiveSelection.Audio(clip.id),
                            statusNotice = "Audio track imported"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = "Audio import failed: ${err.message}") }
                }
        }
    }

    fun extractAudioFromSelectedVideo() {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        val asset = doc.assets.find { it.id == clip.assetId } ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusyMediaOp = true) }
            container.mediaImportManager.extractAudioFromVideo(doc.id, asset)
                .onSuccess { audioAsset ->
                    val extractedClip = AudioClip(
                        assetId = audioAsset.id,
                        label = audioAsset.displayName,
                        sourceType = AudioSourceType.EXTRACTED,
                        timelineStartUs = clip.timelineStartUs,
                        sourceStartUs = clip.sourceStartUs.coerceAtMost(audioAsset.durationUs),
                        sourceEndUs = clip.sourceEndUs.coerceAtMost(audioAsset.durationUs)
                            .coerceAtLeast((clip.sourceStartUs + TimelineEditorEngine.MIN_CLIP_DURATION_US).coerceAtMost(audioAsset.durationUs))
                    )
                    mutateDocument { d ->
                        val mutedVideo = TimelineEditorEngine.updateClip(d, clip.id) { it.copy(muted = true) }
                        TimelineEditorEngine.addAudioClip(mutedVideo, audioAsset, extractedClip)
                    }
                    loadMediaVisualsAsync(_uiState.value.document ?: return@onSuccess)
                    _uiState.update {
                        it.copy(
                            isBusyMediaOp = false,
                            selectedAudioClipId = extractedClip.id,
                            activeSelection = ActiveSelection.Audio(extractedClip.id),
                            statusNotice = "Audio extracted to dedicated track"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isBusyMediaOp = false, statusNotice = err.message ?: "Audio extraction failed") }
                }
        }
    }

    fun startVoiceOverRecording() {
        val doc = _uiState.value.document ?: return
        val startPlayhead = _uiState.value.playheadUs
        viewModelScope.launch {
            val ok = container.voiceOverRecorder.startRecording(doc.id, startPlayhead)
            if (!ok) {
                _uiState.update { it.copy(statusNotice = container.voiceOverRecorder.state.value.error ?: "Unable to start recording") }
            }
        }
    }

    fun stopVoiceOverRecording() {
        viewModelScope.launch {
            val recorded = container.voiceOverRecorder.stopRecording() ?: return@launch
            val clip = AudioClip(
                assetId = recorded.asset.id,
                label = recorded.asset.displayName,
                sourceType = AudioSourceType.VOICEOVER,
                timelineStartUs = recorded.timelineStartUs,
                sourceStartUs = 0L,
                sourceEndUs = recorded.asset.durationUs
            )
            mutateDocument { TimelineEditorEngine.addAudioClip(it, recorded.asset, clip) }
            loadMediaVisualsAsync(_uiState.value.document ?: return@launch)
            _uiState.update {
                it.copy(
                    selectedAudioClipId = clip.id,
                    activeSelection = ActiveSelection.Audio(clip.id),
                    statusNotice = "Voice-over placed at ${recorded.timelineStartUs / 1_000_000}s"
                )
            }
        }
    }

    fun updateSelectedVideoAudio(volume: Float? = null, muted: Boolean? = null, fadeInUs: Long? = null, fadeOutUs: Long? = null, continuous: Boolean = false) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument(continuous = continuous) { d ->
            TimelineEditorEngine.updateClip(d, clip.id) {
                it.copy(
                    volume = volume ?: it.volume,
                    muted = muted ?: it.muted,
                    fadeInUs = fadeInUs ?: it.fadeInUs,
                    fadeOutUs = fadeOutUs ?: it.fadeOutUs
                )
            }
        }
    }

    fun updateSelectedAudioTrack(volume: Float? = null, muted: Boolean? = null, fadeInUs: Long? = null, fadeOutUs: Long? = null, continuous: Boolean = false) {
        val clip = _uiState.value.selectedAudioClip ?: return
        mutateDocument(continuous = continuous) { d ->
            TimelineEditorEngine.updateAudioClip(d, clip.id) {
                it.copy(
                    volume = volume ?: it.volume,
                    muted = muted ?: it.muted,
                    fadeInUs = fadeInUs ?: it.fadeInUs,
                    fadeOutUs = fadeOutUs ?: it.fadeOutUs
                )
            }
        }
    }

    fun deleteSelectedAudioTrack() {
        val clip = _uiState.value.selectedAudioClip ?: return
        mutateDocument { TimelineEditorEngine.deleteAudioClip(it, clip.id) }
    }

    fun addManualBeatMarkerAtPlayhead() {
        val pos = _uiState.value.playheadUs
        mutateDocument { TimelineEditorEngine.addBeatMarker(it, pos) }
        _uiState.update { it.copy(statusNotice = "Beat marker added") }
    }

    fun removeBeatMarker(id: String) {
        mutateDocument { TimelineEditorEngine.removeBeatMarker(it, id) }
        _uiState.update { it.copy(statusNotice = "Beat marker removed") }
    }

    // --- Text, Captions, Watermark, Custom Font, Image Overlays & PiP ---

    fun addTextOverlay(text: String, isCaption: Boolean = false, isWatermark: Boolean = false) {
        val start = _uiState.value.playheadUs
        val end = start + 3_000_000L
        val item = TextOverlayItem(
            text = text.ifBlank { if (isWatermark) "VYOMYN Studio" else "Title" },
            isCaption = isCaption,
            isWatermark = isWatermark,
            startUs = start,
            endUs = end,
            fontSizeSp = if (isWatermark) 16f else if (isCaption) 22f else 30f,
            transform = if (isWatermark) LayerTransform(positionX = 0.62f, positionY = 0.72f, opacity = 0.55f)
            else if (isCaption) LayerTransform(positionX = 0f, positionY = 0.68f, opacity = 1f)
            else LayerTransform()
        )
        mutateDocument { TimelineEditorEngine.addTextOverlay(it, item) }
        _uiState.update {
            it.copy(
                selectedTextOverlayId = item.id,
                activeSelection = ActiveSelection.Text(item.id),
                statusNotice = "Text layer added"
            )
        }
    }

    fun updateTextOverlay(
        overlayId: String,
        text: String? = null,
        fontFamilyId: String? = null,
        animation: TextAnimationType? = null,
        opacity: Float? = null,
        fontSizeSp: Float? = null,
        startUs: Long? = null,
        endUs: Long? = null
    ) {
        mutateDocument { d ->
            TimelineEditorEngine.updateTextOverlay(d, overlayId) { item ->
                item.copy(
                    text = text ?: item.text,
                    fontFamilyId = fontFamilyId ?: item.fontFamilyId,
                    animation = animation ?: item.animation,
                    fontSizeSp = fontSizeSp ?: item.fontSizeSp,
                    startUs = startUs ?: item.startUs,
                    endUs = endUs ?: item.endUs,
                    transform = item.transform.copy(opacity = opacity ?: item.transform.opacity)
                )
            }
        }
    }

    /** Copies custom TTF/OTF font strictly off the main thread (Audit P5). */
    fun importCustomFont(overlayId: String, uri: Uri) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.storageManager.copyUriToManagedStorage(doc.id, uri, "ttf")
            }
            res.onSuccess { file ->
                mutateDocument { d ->
                    TimelineEditorEngine.updateTextOverlay(d, overlayId) {
                        it.copy(fontFamilyId = "custom", customFontPath = file.absolutePath)
                    }
                }
                _uiState.update { it.copy(statusNotice = "Custom font loaded") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusNotice = "Font import failed: ${err.message}") }
            }
        }
    }

    fun deleteTextOverlay(overlayId: String) {
        mutateDocument { TimelineEditorEngine.deleteTextOverlay(it, overlayId) }
    }

    fun importImageOverlay(uri: Uri, isPiP: Boolean) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            container.mediaImportManager.importMediaUri(doc.id, uri, MediaAssetKind.IMAGE, forceManagedCopy = true)
                .onSuccess { asset ->
                    val start = _uiState.value.playheadUs
                    val item = ImageOverlayItem(
                        assetId = asset.id,
                        label = asset.displayName,
                        startUs = start,
                        endUs = start + 4_000_000L,
                        isPiP = isPiP
                    )
                    mutateDocument { TimelineEditorEngine.addImageOverlay(it, asset, item) }
                    loadMediaVisualsAsync(_uiState.value.document ?: return@onSuccess)
                    _uiState.update {
                        it.copy(
                            selectedImageOverlayId = item.id,
                            activeSelection = ActiveSelection.Image(item.id),
                            statusNotice = if (isPiP) "PiP overlay added" else "Image overlay added"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusNotice = "Image import failed: ${err.message}") }
                }
        }
    }

    fun deleteImageOverlay(overlayId: String) {
        mutateDocument { TimelineEditorEngine.deleteImageOverlay(it, overlayId) }
    }

    // --- Missing Asset Relink ---

    fun relinkMissingAsset(assetId: String, uri: Uri) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            container.mediaImportManager.importMediaUri(doc.id, uri, forceManagedCopy = true)
                .onSuccess { imported ->
                    mutateDocument {
                        TimelineEditorEngine.relinkAsset(
                            doc = it,
                            assetId = assetId,
                            newUriString = imported.uriString,
                            managedPath = imported.managedCopyPath,
                            newDurationUs = imported.durationUs
                        )
                    }
                    _uiState.update { it.copy(statusNotice = "Missing source media relinked") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusNotice = "Relink failed: ${err.message}") }
                }
        }
    }

    // --- GHOST Capability Request (strictly truthful) ---

    fun requestGhostCapability(capability: GhostCapability) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            val result = container.ghostGateway.operationCoordinator.requestCapabilityOperation(doc.id, capability)
            val msg = when (result) {
                is com.vyomyn.ai.ghost.api.GhostOperationResult.RejectedUnavailable -> result.reason
                com.vyomyn.ai.ghost.api.GhostOperationResult.Cancelled -> "GHOST operation cancelled."
                is com.vyomyn.ai.ghost.api.GhostOperationResult.Failed -> result.reason
            }
            _uiState.update { it.copy(statusNotice = msg) }
        }
    }

    // --- Export Settings & Project-Scoped Trigger ---

    fun updateExportSettings(
        aspectRatio: AspectRatio? = null,
        resolution: ExportResolution? = null,
        frameRate: Int? = null,
        bitratePreset: BitratePreset? = null,
        customBitrateMbps: Float? = null,
        clearCustomBitrate: Boolean = false,
        codec: ExportCodec? = null
    ) {
        mutateDocument { d ->
            val updatedSettings = d.exportSettings.copy(
                aspectRatio = aspectRatio ?: d.exportSettings.aspectRatio,
                resolution = resolution ?: d.exportSettings.resolution,
                frameRate = frameRate ?: d.exportSettings.frameRate,
                bitratePreset = bitratePreset ?: d.exportSettings.bitratePreset,
                customBitrateMbps = when {
                    clearCustomBitrate -> null
                    customBitrateMbps != null -> customBitrateMbps.coerceIn(2f, 120f)
                    else -> d.exportSettings.customBitrateMbps
                },
                codec = codec ?: d.exportSettings.codec
            )
            d.copy(
                aspectRatio = aspectRatio ?: d.aspectRatio,
                exportSettings = updatedSettings,
                revision = d.revision + 1L,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun startExport() {
        if (_uiState.value.isLoading) return
        val doc = _uiState.value.document ?: return
        if (loadGate.current?.projectId != doc.id) return
        stopPlaybackTicker()
        previewController.setPlaying(false)
        container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        _uiState.update { it.copy(isPlaying = false, statusNotice = null) }
        val pinned = doc.montagePlan?.revision == doc.revision
        if (pinned) previewController.release()
        val admittedJobId = container.exportCoordinator.startExport(doc,fromPreview = pinned)
        if (admittedJobId == null) {
            if (pinned && globalActiveExport.value == null) ghostPreview?.let {
                previewController.setMontageAudio(it.file,it.effect)
                previewController.prepareForProject(doc,preservePlayheadUs = _uiState.value.playheadUs)
            }
            _uiState.update {
                it.copy(statusNotice = "Another project export is currently running. Wait for it to finish.")
            }
        }
    }

    fun cancelExport() {
        val projectId = _uiState.value.document?.id ?: savedStateHandle.get<String>(KEY_PROJECT_ID) ?: return
        container.exportCoordinator.cancelExportForProject(projectId)
    }

    fun flushOnExit() {
        stopPlaybackTicker()
        previewController.setPlaying(false)
        container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        container.resourcePolicyManager.releaseRefreshLease(LEASE_SCRUB)
        val id = _uiState.value.document?.id ?: return
        viewModelScope.launch {
            runCatching { container.projectRepository.flushPendingSave(id) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadGate.invalidate()
        projectLoadJob?.cancel()
        mediaVisualsJob?.cancel()
        stopPlaybackTicker()
        container.resourcePolicyManager.releaseRefreshLease(LEASE_PLAYBACK)
        container.resourcePolicyManager.releaseRefreshLease(LEASE_SCRUB)
        previewController.release()
        ghostPreview?.delete()
        container.voiceOverRecorder.cancelRecording()
    }
}
