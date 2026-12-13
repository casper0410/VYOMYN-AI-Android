package com.vyomyn.ai.feature.autostudio

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.domain.model.AspectRatio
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
    val isImporting: Boolean = false,
    val importError: String? = null,
    val savedProjectId: String? = null,
    val gallerySaveMessage: String? = null
)

class AutoStudioViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(AutoStudioUiState())
    val uiState: StateFlow<AutoStudioUiState> = _uiState.asStateFlow()

    val ghostAvailability: StateFlow<GhostAvailabilityState> =
        container.ghostGateway.availabilityProvider.availability

    val activeExport: StateFlow<ActiveExportUiState> =
        container.exportCoordinator.activeExport
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveExportUiState())

    init {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            _uiState.update { it.copy(exportSettings = prefs.toDefaultExportSettings()) }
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
        }
    }

    fun importMusicUri(uri: Uri) {
        val projectId = _uiState.value.draftProjectId
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true, importError = null) }
            container.mediaImportManager.importMediaUri(projectId, uri, MediaAssetKind.AUDIO)
                .onSuccess { asset ->
                    _uiState.update { it.copy(selectedMusic = asset, isImporting = false) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isImporting = false, importError = err.message) }
                }
        }
    }

    fun clearMusic() {
        _uiState.update { it.copy(selectedMusic = null) }
    }

    fun removeVideo(assetId: String) {
        _uiState.update { state ->
            state.copy(selectedVideos = state.selectedVideos.filterNot { it.id == assetId })
        }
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
    }

    fun clearAllVideos() {
        _uiState.update { it.copy(selectedVideos = emptyList()) }
    }

    fun setStyle(style: MontageStyle) {
        _uiState.update { it.copy(style = style) }
    }

    fun setTargetDurationSec(seconds: Int) {
        _uiState.update { it.copy(targetDurationSec = seconds) }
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
    }

    fun goToStep(step: Int) {
        _uiState.update { it.copy(step = step.coerceIn(1, 4)) }
    }

    /**
     * Builds a real shared ProjectDocument from imported clips and Auto Studio config,
     * saves it durably to Room + snapshot storage, and returns the projectId so it opens seamlessly in Pro Studio.
     */
    fun saveDraftAndOpenInPro(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val doc = buildSharedProjectDocument()
            container.projectRepository.commitProjectNow(doc)
                .onSuccess { saved ->
                    _uiState.update { it.copy(savedProjectId = saved.id) }
                    onReady(saved.id)
                }
        }
    }

    /**
     * Exports the selected clips & optional local music directly using Media3 Transformer (no fake AI).
     */
    fun startDirectMedia3Export() {
        viewModelScope.launch {
            val doc = buildSharedProjectDocument()
            container.projectRepository.commitProjectNow(doc)
            _uiState.update { it.copy(savedProjectId = doc.id, step = 4) }
            container.exportCoordinator.startExport(doc)
        }
    }

    fun cancelExport() {
        container.exportCoordinator.cancelActiveExport()
    }

    fun resetFlow() {
        container.exportCoordinator.resetExportUiState()
        _uiState.value = AutoStudioUiState()
    }

    private suspend fun buildSharedProjectDocument(): ProjectDocument {
        val s = _uiState.value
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

        val coverThumb = s.selectedVideos.firstOrNull()?.let { first ->
            container.mediaImportManager.saveProjectCoverThumbnail(s.draftProjectId, first)
        }

        val nameBase = s.selectedVideos.firstOrNull()?.displayName?.substringBeforeLast('.')
            ?: "Montage"
        return ProjectDocument(
            id = s.draftProjectId,
            name = "$nameBase ${s.style.label}",
            type = ProjectType.MONTAGE,
            status = ProjectStatus.DRAFT,
            aspectRatio = s.exportSettings.aspectRatio,
            assets = allAssets,
            videoClips = clips,
            audioClips = audioClips,
            autoConfig = AutoStudioConfig(
                style = s.style,
                targetDurationUs = s.targetDurationSec * 1_000_000L,
                musicAssetId = s.selectedMusic?.id,
                musicLabel = s.selectedMusic?.displayName ?: "No Music"
            ),
            exportSettings = s.exportSettings,
            thumbnailPath = coverThumb
        )
    }
}
