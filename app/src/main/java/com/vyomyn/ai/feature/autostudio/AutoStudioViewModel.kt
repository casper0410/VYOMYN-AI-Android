package com.vyomyn.ai.feature.autostudio

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.AudioSourceType
import com.vyomyn.ai.domain.model.AutoStudioConfig
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ExportSettings
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MontageStyle
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import com.vyomyn.ai.domain.model.ProjectType
import com.vyomyn.ai.domain.model.VideoClip
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.processing.jobs.ActiveExportUiState
import com.vyomyn.ai.processing.jobs.GlobalRunningExportInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
import java.util.UUID

data class AutoStudioUiState(
    val step: Int = 1, // 1=Import, 2=Configure, 3=Process/Review, 4=Export
    val draftProjectId: String = UUID.randomUUID().toString(),
    val selectedVideos: List<MediaAssetRef> = emptyList(),
    val selectedMusic: MediaAssetRef? = null,
    val style: MontageStyle = MontageStyle.HIGHLIGHT,
    val targetDurationSec: Int = 60,
    val exportSettings: ExportSettings = ExportSettings(),
    val scanning: Boolean = false,
    val scanMessage: String? = null,
    val isImporting: Boolean = false,
    val importError: String? = null,
    val savedProjectId: String? = null,
    val gallerySaveMessage: String? = null,
    val statusNotice: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class AutoStudioViewModel(
    private val container: AppContainer,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    companion object {
        private const val KEY_DRAFT_PROJECT_ID = "auto_draft_project_id"
        private const val KEY_STEP = "auto_step"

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
            draftProjectId = initialDraftId
        )
    )
    val uiState: StateFlow<AutoStudioUiState> = _uiState.asStateFlow()

    val ghostAvailability: StateFlow<GhostAvailabilityState> =
        container.ghostGateway.availabilityProvider.availability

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

    init {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            // Restore persisted Auto Studio draft if process death occurred mid-flow (Audit G3, H2)
            val existing = container.projectRepository.loadProjectDocument(initialDraftId)
            if (existing != null) {
                val videos = existing.assets.filter { it.kind == MediaAssetKind.VIDEO }
                val music = existing.assets.firstOrNull { it.id == existing.autoConfig.musicAssetId }
                    ?: existing.assets.firstOrNull { it.kind == MediaAssetKind.AUDIO }
                _uiState.update {
                    it.copy(
                        selectedVideos = videos,
                        selectedMusic = music,
                        style = existing.autoConfig.style,
                        targetDurationSec = (existing.autoConfig.targetDurationUs / 1_000_000L).toInt().coerceIn(15, 600),
                        exportSettings = existing.exportSettings,
                        savedProjectId = existing.id
                    )
                }
            } else {
                _uiState.update { it.copy(exportSettings = prefs.toDefaultExportSettings()) }
            }
        }
    }

    val canAnalyzeReplay = container.ghostGateway.replayAnalyzer != null
    private var scan: Job? = null

    fun toggleReplayScan(adaptive: Boolean) {
        scan?.takeUnless { it.isCompleted }?.let { it.cancel(); return }
        val analyzer = container.ghostGateway.replayAnalyzer ?: return
        val state = uiState.value
        val video = state.selectedVideos.singleOrNull() ?: return
        if (globalActiveExport.value != null || state.isImporting) {
            _uiState.update { it.copy(scanMessage = "Wait for import or export to finish.") }
            return
        }
        scan = viewModelScope.launch {
            fun report(message: String) = _uiState.update {
                if (it.draftProjectId == state.draftProjectId && it.selectedVideos == state.selectedVideos &&
                    it.step == 3) it.copy(scanMessage = message) else it
            }
            _uiState.update { it.copy(scanning = true) }
            try {
                val result = analyzer.analyze(state.draftProjectId, video, singlePlayerImmersive = true, adaptive = adaptive) { stage, fraction ->
                    report("$stage · ${(100 * fraction).toInt()}%")
                }
                val review = result.candidates.count { it.reviewRequired } + result.issues.size
                report("${result.baseline.size} baseline + ${result.dense.size} dense · " +
                    "${result.candidates.size} candidates · $review flagged · ${result.diagnostics.elapsedMs} ms. " +
                    "Evidence saved in draft folder.")
            } catch (cancel: CancellationException) {
                report("Analysis cancelled.")
                throw cancel
            } catch (error: Exception) {
                report(error.message ?: "Cannot analyze this recording.")
            } finally {
                _uiState.update { it.copy(scanning = false) }
            }
        }
    }

    fun importVideoUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val projectId = _uiState.value.draftProjectId
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, importError = null) }
            val imported = ArrayList<MediaAssetRef>()
            var lastErr: String? = null
            for (uri in uris) {
                val res = container.mediaImportManager.importMediaUri(
                    projectId = projectId,
                    uri = uri,
                    expectedKind = MediaAssetKind.VIDEO
                )
                res.onSuccess { imported.add(it) }
                    .onFailure { lastErr = it.message }
            }
            _uiState.update { state ->
                state.copy(
                    selectedVideos = state.selectedVideos + imported,
                    isImporting = false,
                    importError = lastErr
                )
            }
            persistIncrementalDraftIfNonEmpty()
        }
    }

    fun importMusicUri(uri: Uri) {
        val projectId = _uiState.value.draftProjectId
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, importError = null) }
            container.mediaImportManager.importMediaUri(projectId, uri, MediaAssetKind.AUDIO)
                .onSuccess { asset ->
                    _uiState.update { it.copy(selectedMusic = asset, isImporting = false) }
                    persistIncrementalDraftIfNonEmpty()
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isImporting = false, importError = err.message) }
                }
        }
    }

    fun clearMusic() {
        _uiState.update { it.copy(selectedMusic = null) }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun removeVideo(assetId: String) {
        scan?.cancel()
        _uiState.update { it.copy(scanMessage = null) }
        _uiState.update { state ->
            state.copy(selectedVideos = state.selectedVideos.filterNot { it.id == assetId })
        }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun moveVideo(index: Int, delta: Int) {
        _uiState.update { state ->
            val list = state.selectedVideos.toMutableList()
            val target = (index + delta).coerceIn(0, list.lastIndex)
            if (index !in list.indices || target == index) return@update state
            val item = list.removeAt(index)
            list.add(target, item)
            state.copy(selectedVideos = list)
        }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun clearAllVideos() {
        _uiState.update { it.copy(selectedVideos = emptyList()) }
    }

    fun setStyle(style: MontageStyle) {
        _uiState.update { it.copy(style = style) }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun setTargetDurationSec(seconds: Int) {
        _uiState.update { it.copy(targetDurationSec = seconds) }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun setExportOutput(resolution: ExportResolution, fps: Int) {
        _uiState.update { state ->
            state.copy(
                exportSettings = state.exportSettings.copy(
                    resolution = resolution,
                    frameRate = fps
                )
            )
        }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    fun goToStep(step: Int) {
        val clamped = step.coerceIn(1, 4)
        savedStateHandle[KEY_STEP] = clamped
        if (clamped != 3) scan?.cancel()
        _uiState.update { it.copy(step = clamped, scanMessage = null) }
        viewModelScope.launch { persistIncrementalDraftIfNonEmpty() }
    }

    /**
     * Builds or updates a real shared ProjectDocument without overwriting manual Pro Studio
     * timeline edits if the draft was already opened and customized in Pro Studio (Audit G3).
     */
    fun saveDraftAndOpenInPro(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val doc = buildOrMergeSharedProjectDocument()
            container.projectRepository.commitProjectNow(doc)
                .onSuccess { saved ->
                    _uiState.update { it.copy(savedProjectId = saved.id) }
                    onReady(saved.id)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusNotice = err.message ?: "Unable to save project draft.") }
                }
        }
    }

    /**
     * Exports the selected clips & optional local music directly using Media3 Transformer (no fake AI).
     */
    fun startDirectMedia3Export() {
        viewModelScope.launch {
            val doc = buildOrMergeSharedProjectDocument()
            val commitRes = container.projectRepository.commitProjectNow(doc)
            if (commitRes.isFailure) {
                _uiState.update { it.copy(statusNotice = commitRes.exceptionOrNull()?.message ?: "Save failed before export") }
                return@launch
            }
            val saved = commitRes.getOrThrow()
            savedStateHandle[KEY_STEP] = 4
            _uiState.update { it.copy(savedProjectId = saved.id, step = 4, statusNotice = null) }
            val jobId = container.exportCoordinator.startExport(saved)
            if (jobId == null) {
                _uiState.update { it.copy(statusNotice = "Another project export is already running. Wait for it to finish.") }
            }
        }
    }

    fun cancelExport() {
        val projectId = _uiState.value.savedProjectId ?: _uiState.value.draftProjectId
        container.exportCoordinator.cancelExportForProject(projectId)
    }

    fun resetFlow() {
        scan?.cancel()
        val oldId = _uiState.value.savedProjectId ?: _uiState.value.draftProjectId
        container.exportCoordinator.resetExportUiStateForProject(oldId)
        val freshId = UUID.randomUUID().toString()
        savedStateHandle[KEY_DRAFT_PROJECT_ID] = freshId
        savedStateHandle[KEY_STEP] = 1
        _uiState.value = AutoStudioUiState(draftProjectId = freshId, step = 1)
    }

    private suspend fun persistIncrementalDraftIfNonEmpty() {
        if (_uiState.value.selectedVideos.isEmpty()) return
        val doc = buildOrMergeSharedProjectDocument()
        container.projectRepository.commitProjectNow(doc).onSuccess { saved ->
            _uiState.update { it.copy(savedProjectId = saved.id) }
        }
    }

    private suspend fun buildOrMergeSharedProjectDocument(): ProjectDocument {
        val s = _uiState.value
        val existing = container.projectRepository.loadProjectDocument(s.draftProjectId)
        val hasProManualCustomizations = existing != null && (
            existing.textOverlays.isNotEmpty() ||
                existing.imageOverlays.isNotEmpty() ||
                existing.beatMarkers.isNotEmpty() ||
                existing.videoClips.any {
                    !it.colorGrade.isNeutral || it.keyframes.isNotEmpty() ||
                        it.speed != 1f || it.speedRampPoints.isNotEmpty() ||
                        it.transitionIn.type != com.vyomyn.ai.domain.model.TransitionType.NONE
                }
            )

        val autoConfig = AutoStudioConfig(
            style = s.style,
            targetDurationUs = s.targetDurationSec * 1_000_000L,
            musicAssetId = s.selectedMusic?.id,
            musicLabel = s.selectedMusic?.displayName ?: "No Music"
        )

        // If user already edited this project in Pro Studio, preserve their Pro timeline layers! (Audit G3)
        if (hasProManualCustomizations && existing != null) {
            return existing.copy(
                autoConfig = autoConfig,
                exportSettings = s.exportSettings,
                aspectRatio = s.exportSettings.aspectRatio,
                revision = existing.revision + 1L,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        val allAssets = buildList {
            addAll(s.selectedVideos)
            s.selectedMusic?.let { add(it) }
        }
        var cursor = 0L
        val clips = s.selectedVideos.map { asset ->
            val dur = asset.durationUs.coerceAtLeast(1_000_000L)
            val clip = VideoClip(
                assetId = asset.id,
                trackIndex = 0,
                timelineStartUs = cursor,
                sourceStartUs = 0L,
                sourceEndUs = dur
            )
            cursor += dur
            clip
        }
        val audioClips = s.selectedMusic?.let { music ->
            listOf(
                AudioClip(
                    assetId = music.id,
                    label = music.displayName,
                    sourceType = AudioSourceType.MUSIC,
                    trackIndex = 0,
                    timelineStartUs = 0L,
                    sourceStartUs = 0L,
                    sourceEndUs = minOf(music.durationUs.coerceAtLeast(1_000_000L), cursor.coerceAtLeast(1_000_000L))
                )
            )
        }.orEmpty()

        val coverThumb = existing?.thumbnailPath ?: s.selectedVideos.firstOrNull()?.let { first ->
            container.mediaImportManager.saveProjectCoverThumbnail(s.draftProjectId, first)
        }

        val nameBase = s.selectedVideos.firstOrNull()?.displayName?.substringBeforeLast('.')
            ?: "Montage"
        return ProjectDocument(
            id = s.draftProjectId,
            name = existing?.name ?: "$nameBase ${s.style.label}",
            type = ProjectType.MONTAGE,
            status = ProjectStatus.DRAFT,
            folderName = existing?.folderName,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            revision = (existing?.revision ?: 0L) + 1L,
            commitSeq = existing?.commitSeq ?: 1L,
            aspectRatio = s.exportSettings.aspectRatio,
            assets = allAssets,
            videoClips = clips,
            audioClips = audioClips,
            autoConfig = autoConfig,
            exportSettings = s.exportSettings,
            thumbnailPath = coverThumb
        )
    }
}
