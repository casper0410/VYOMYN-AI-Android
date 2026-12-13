package com.vyomyn.ai.feature.prostudio

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.UiWorkloadMode
import com.vyomyn.ai.data.repository.SaveState
import com.vyomyn.ai.domain.editing.EditorHistoryManager
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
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
import com.vyomyn.ai.media.playback.MediaPreviewController
import com.vyomyn.ai.processing.jobs.ActiveExportUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

data class ProStudioUiState(
    val isLoading: Boolean = true,
    val document: ProjectDocument? = null,
    val playheadUs: Long = 0L,
    val isPlaying: Boolean = false,
    val isFullscreenPreview: Boolean = false,
    val showBeforeAfterOriginal: Boolean = false,
    val activeCategory: ProToolCategory = ProToolCategory.EDIT,
    val activePanel: ProActivePanel = ProActivePanel.NONE,
    val selectedVideoClipId: String? = null,
    val selectedAudioClipId: String? = null,
    val selectedTextOverlayId: String? = null,
    val selectedImageOverlayId: String? = null,
    val timelineZoomPxPerSec: Float = 44f,
    val snapEnabled: Boolean = true,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val thumbnailsByAssetId: Map<String, Bitmap> = emptyMap(),
    val waveformsByAssetId: Map<String, List<Float>> = emptyMap(),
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

class ProStudioViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val history = EditorHistoryManager(maxHistoryDepth = 50)
    val previewController: MediaPreviewController = container.createPreviewController()

    private val _uiState = MutableStateFlow(ProStudioUiState())
    val uiState: StateFlow<ProStudioUiState> = _uiState.asStateFlow()

    val saveState: StateFlow<SaveState> = container.projectRepository.saveState
    val ghostAvailability: StateFlow<GhostAvailabilityState> = container.ghostGateway.availabilityProvider.availability
    val voiceOverState: StateFlow<VoiceOverState> = container.voiceOverRecorder.state
    val activeExport: StateFlow<ActiveExportUiState> = container.exportCoordinator.activeExport
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveExportUiState())
    val deviceCapabilities: DeviceMediaCapabilities get() = container.deviceCapabilities

    private var playbackTickerJob: Job? = null

    init {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            _uiState.update { it.copy(snapEnabled = prefs.snapToTimelineEnabled) }
        }
    }

    fun openProject(projectId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, statusNotice = null) }
            history.clear()
            val doc = container.projectRepository.loadProjectDocument(projectId)
            if (doc == null) {
                _uiState.update { it.copy(isLoading = false, statusNotice = "Project could not be loaded.") }
                return@launch
            }
            applyLoadedDocument(doc)
        }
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
            for (uri in videoUris) {
                container.mediaImportManager.importMediaUri(projectId, uri, MediaAssetKind.VIDEO)
                    .onSuccess { assets.add(it) }
            }
            var cursor = 0L
            val clips = assets.map { asset ->
                val dur = asset.durationUs.coerceAtLeast(1_000_000L)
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
            _uiState.update { it.copy(isBusyMediaOp = false) }
            onCreated(doc.id)
        }
    }

    private fun applyLoadedDocument(doc: ProjectDocument) {
        previewController.prepareForProject(doc)
        _uiState.update {
            it.copy(
                isLoading = false,
                document = doc,
                selectedVideoClipId = doc.videoClips.firstOrNull()?.id,
                selectedAudioClipId = doc.audioClips.firstOrNull()?.id,
                playheadUs = 0L,
                isPlaying = false,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }
        loadMediaVisualsAsync(doc)
    }

    private fun loadMediaVisualsAsync(doc: ProjectDocument) {
        val policy = container.resourcePolicyManager.policy.value
        if (!policy.allowSpeculativeThumbnails) return
        viewModelScope.launch {
            doc.assets.filter { !it.isMissing }.forEach { asset ->
                if (asset.kind == MediaAssetKind.VIDEO || asset.kind == MediaAssetKind.IMAGE) {
                    val bmp = container.mediaImportManager.getScaledThumbnail(asset)
                    if (bmp != null) {
                        _uiState.update { s ->
                            s.copy(thumbnailsByAssetId = s.thumbnailsByAssetId + (asset.id to bmp))
                        }
                    }
                }
                if (asset.hasAudio || asset.kind == MediaAssetKind.AUDIO) {
                    val peaks = container.mediaImportManager.extractAudioWaveformPeaks(asset, bucketCount = 48)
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
        previewController.prepareForProject(next)
        _uiState.update {
            it.copy(
                document = next,
                playheadUs = it.playheadUs.coerceIn(0L, next.totalDurationUs.coerceAtLeast(0L)),
                selectedVideoClipId = it.selectedVideoClipId?.takeIf { id -> next.videoClips.any { c -> c.id == id } }
                    ?: next.videoClips.firstOrNull()?.id,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }

        if (continuous) {
            container.projectRepository.scheduleAutosave(next)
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

    fun undo() {
        val current = _uiState.value.document ?: return
        val prev = history.undo(current) ?: return
        previewController.prepareForProject(prev)
        _uiState.update {
            it.copy(
                document = prev,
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
        previewController.prepareForProject(next)
        _uiState.update {
            it.copy(
                document = next,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                statusNotice = "Redone"
            )
        }
        viewModelScope.launch { container.projectRepository.commitProjectNow(next) }
    }

    // --- Playback & Timeline Controls (Adaptive Refresh Rate Integrated) ---

    fun togglePlayPause() {
        val doc = _uiState.value.document ?: return
        val playing = previewController.togglePlayPause()
        _uiState.update { it.copy(isPlaying = playing) }
        if (playing) {
            val fps = doc.assets.firstOrNull()?.frameRate ?: 30f
            container.resourcePolicyManager.setUiWorkload(UiWorkloadMode.VIDEO_PLAYBACK, fps)
            startPlaybackTicker()
        } else {
            stopPlaybackTicker()
            container.resourcePolicyManager.setUiWorkload(UiWorkloadMode.IDLE_STATIC)
        }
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
            container.resourcePolicyManager.setUiWorkload(UiWorkloadMode.TIMELINE_DRAG_SCRUB)
        }
    }

    fun onTimelineDragEnded() {
        val mode = if (_uiState.value.isPlaying) UiWorkloadMode.VIDEO_PLAYBACK else UiWorkloadMode.IDLE_STATIC
        container.resourcePolicyManager.setUiWorkload(mode)
    }

    private fun startPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = viewModelScope.launch {
            while (isActive && _uiState.value.isPlaying) {
                val doc = _uiState.value.document ?: break
                val pos = previewController.currentTimelinePositionUs(doc)
                _uiState.update { it.copy(playheadUs = pos) }
                delay(32L)
            }
        }
    }

    private fun stopPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = null
    }

    fun toggleFullscreen() = _uiState.update { it.copy(isFullscreenPreview = !it.isFullscreenPreview) }
    fun setBeforeAfterOriginal(showOriginal: Boolean) = _uiState.update { it.copy(showBeforeAfterOriginal = showOriginal) }
    fun selectCategory(cat: ProToolCategory) = _uiState.update { it.copy(activeCategory = cat) }
    fun openPanel(panel: ProActivePanel) = _uiState.update { it.copy(activePanel = panel) }
    fun selectVideoClip(id: String) = _uiState.update { it.copy(selectedVideoClipId = id) }
    fun selectAudioClip(id: String) = _uiState.update { it.copy(selectedAudioClipId = id) }
    fun selectTextOverlay(id: String) = _uiState.update { it.copy(selectedTextOverlayId = id) }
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
            for (uri in uris) {
                container.mediaImportManager.importMediaUri(doc.id, uri, MediaAssetKind.VIDEO)
                    .onSuccess { asset ->
                        mutateDocument { TimelineEditorEngine.appendVideoClip(it, asset) }
                        loadMediaVisualsAsync(_uiState.value.document ?: return@onSuccess)
                    }
            }
            _uiState.update { it.copy(isBusyMediaOp = false) }
        }
    }

    fun splitSelectedClip() {
        val clip = _uiState.value.selectedVideoClip ?: return
        val playhead = _uiState.value.playheadUs
        mutateDocument { TimelineEditorEngine.splitClipAt(it, clip.id, playhead) }
        _uiState.update { it.copy(statusNotice = "Clip split at ${playhead / 1_000_000}s") }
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
        val clip = _uiState.value.selectedVideoClip ?: return
        val before = _uiState.value.document?.videoClips?.size ?: 0
        mutateDocument { TimelineEditorEngine.mergeWithNextClip(it, clip.id) }
        val after = _uiState.value.document?.videoClips?.size ?: 0
        _uiState.update {
            it.copy(
                statusNotice = if (after < before) "Adjacent clips merged"
                else "Merge requires an adjacent clip from the same source video"
            )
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
                    "Reverse flag saved on clip. Note: full hardware GOP reversal requires native backend beyond Media3."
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
        val sourceTime = clip.sourceStartUs + (offsetInClip * clip.effectiveSpeed).toLong()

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

    fun setClipSpeed(speed: Float) {
        val clip = _uiState.value.selectedVideoClip ?: return
        mutateDocument { TimelineEditorEngine.setClipSpeed(it, clip.id, speed) }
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

    fun importCustomCubeLut(uri: Uri) {
        val doc = _uiState.value.document ?: return
        val clip = _uiState.value.selectedVideoClip ?: return
        viewModelScope.launch {
            container.storageManager.copyUriToManagedStorage(doc.id, uri, "cube")
                .onSuccess { file ->
                    mutateDocument {
                        TimelineEditorEngine.setColorGrade(
                            it,
                            clip.id,
                            clip.colorGrade.copy(customLutPath = file.absolutePath, lutPresetId = null)
                        )
                    }
                    _uiState.update { it.copy(statusNotice = "3D LUT (.cube) imported and applied") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusNotice = "LUT import failed: ${err.message}") }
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
                    _uiState.update { it.copy(isBusyMediaOp = false, selectedAudioClipId = clip.id, statusNotice = "Audio track imported") }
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
                        sourceStartUs = clip.sourceStartUs,
                        sourceEndUs = clip.sourceEndUs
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
        container.voiceOverRecorder.startRecording(doc.id)
    }

    fun stopVoiceOverRecording() {
        val asset = container.voiceOverRecorder.stopRecording() ?: return
        val clip = AudioClip(
            assetId = asset.id,
            label = asset.displayName,
            sourceType = AudioSourceType.VOICEOVER,
            timelineStartUs = _uiState.value.playheadUs,
            sourceStartUs = 0L,
            sourceEndUs = asset.durationUs
        )
        mutateDocument { TimelineEditorEngine.addAudioClip(it, asset, clip) }
        _uiState.update { it.copy(selectedAudioClipId = clip.id, statusNotice = "Voice-over added to timeline") }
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
    }

    // --- Text, Captions, Watermark, Custom Font, Image Overlays & PiP ---

    fun addTextOverlay(text: String, isCaption: Boolean = false, isWatermark: Boolean = false) {
        val start = _uiState.value.playheadUs
        val end = start + 3_000_000L
        val item = TextOverlayItem(
            text = text.ifBlank { if (isWatermark) "VYOMYN AI" else "Title" },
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
        _uiState.update { it.copy(selectedTextOverlayId = item.id, statusNotice = "Text layer added") }
    }

    fun updateTextOverlay(
        overlayId: String,
        text: String? = null,
        fontFamilyId: String? = null,
        animation: TextAnimationType? = null,
        opacity: Float? = null,
        fontSizeSp: Float? = null
    ) {
        mutateDocument { d ->
            TimelineEditorEngine.updateTextOverlay(d, overlayId) { item ->
                item.copy(
                    text = text ?: item.text,
                    fontFamilyId = fontFamilyId ?: item.fontFamilyId,
                    animation = animation ?: item.animation,
                    fontSizeSp = fontSizeSp ?: item.fontSizeSp,
                    transform = item.transform.copy(opacity = opacity ?: item.transform.opacity)
                )
            }
        }
    }

    fun importCustomFont(overlayId: String, uri: Uri) {
        val doc = _uiState.value.document ?: return
        viewModelScope.launch {
            container.storageManager.copyUriToManagedStorage(doc.id, uri, "ttf")
                .onSuccess { file ->
                    mutateDocument { d ->
                        TimelineEditorEngine.updateTextOverlay(d, overlayId) {
                            it.copy(fontFamilyId = "custom", customFontPath = file.absolutePath)
                        }
                    }
                    _uiState.update { it.copy(statusNotice = "Custom font loaded") }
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
                    _uiState.update { it.copy(selectedImageOverlayId = item.id, statusNotice = if (isPiP) "PiP overlay added" else "Image overlay added") }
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
                    mutateDocument { TimelineEditorEngine.relinkAsset(it, assetId, imported.uriString, imported.managedCopyPath) }
                    _uiState.update { it.copy(statusNotice = "Missing source media relinked") }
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

    // --- Export Settings & Trigger ---

    fun updateExportSettings(
        aspectRatio: AspectRatio? = null,
        resolution: ExportResolution? = null,
        frameRate: Int? = null,
        bitratePreset: BitratePreset? = null,
        codec: ExportCodec? = null
    ) {
        mutateDocument { d ->
            val updatedSettings = d.exportSettings.copy(
                aspectRatio = aspectRatio ?: d.exportSettings.aspectRatio,
                resolution = resolution ?: d.exportSettings.resolution,
                frameRate = frameRate ?: d.exportSettings.frameRate,
                bitratePreset = bitratePreset ?: d.exportSettings.bitratePreset,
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
        val doc = _uiState.value.document ?: return
        previewController.setPlaying(false)
        _uiState.update { it.copy(isPlaying = false) }
        container.exportCoordinator.startExport(doc)
    }

    fun cancelExport() {
        container.exportCoordinator.cancelActiveExport()
    }

    fun flushOnExit() {
        stopPlaybackTicker()
        previewController.setPlaying(false)
        container.resourcePolicyManager.setUiWorkload(UiWorkloadMode.IDLE_STATIC)
        val id = _uiState.value.document?.id ?: return
        viewModelScope.launch {
            runCatching { container.projectRepository.flushPendingSave(id) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopPlaybackTicker()
        previewController.release()
        container.voiceOverRecorder.cancelRecording()
    }
}
