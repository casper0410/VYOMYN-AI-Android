package com.vyomyn.ai.media.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class VoiceOverState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val normalizedAmplitude: Float = 0f,
    val startTimelineUs: Long = 0L,
    val error: String? = null
)

data class RecordedVoiceOverResult(
    val asset: MediaAssetRef,
    val timelineStartUs: Long
)

/**
 * Records local AAC voice-over tracks off the main thread into app-private project storage (Audit E16, P5).
 * Captures the timeline start playhead when recording starts and transfers ownership of accepted
 * files before clearing internal state so cancelRecording() never deletes an accepted voice-over.
 */
class VoiceOverRecorder(
    private val context: Context,
    private val storage: ProjectStorageManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    @Volatile
    private var recorder: MediaRecorder? = null
    @Volatile
    private var activeRecordingFile: File? = null
    @Volatile
    private var startedAtMs: Long = 0L
    @Volatile
    private var capturedStartTimelineUs: Long = 0L
    private var meteringJob: Job? = null

    private val _state = MutableStateFlow(VoiceOverState())
    val state: StateFlow<VoiceOverState> = _state.asStateFlow()

    suspend fun startRecording(projectId: String, timelineStartUs: Long): Boolean = withContext(ioDispatcher) {
        if (_state.value.isRecording) return@withContext false
        try {
            val file = storage.createVoiceOverFile(projectId)
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(44_100)
            mr.setAudioEncodingBitRate(128_000)
            mr.setOutputFile(file.absolutePath)
            mr.prepare()
            mr.start()

            recorder = mr
            activeRecordingFile = file
            startedAtMs = System.currentTimeMillis()
            capturedStartTimelineUs = timelineStartUs.coerceAtLeast(0L)
            _state.value = VoiceOverState(
                isRecording = true,
                elapsedMs = 0L,
                normalizedAmplitude = 0f,
                startTimelineUs = capturedStartTimelineUs
            )

            meteringJob?.cancel()
            meteringJob = scope.launch {
                while (isActive && _state.value.isRecording) {
                    val amp = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)
                    _state.value = VoiceOverState(
                        isRecording = true,
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                        normalizedAmplitude = amp.coerceIn(0f, 1f),
                        startTimelineUs = capturedStartTimelineUs
                    )
                    delay(60L)
                }
            }
            true
        } catch (t: Throwable) {
            cleanupRecorder()
            activeRecordingFile?.delete()
            activeRecordingFile = null
            _state.value = VoiceOverState(error = t.message ?: "Unable to start microphone recording")
            false
        }
    }

    suspend fun stopRecording(): RecordedVoiceOverResult? = withContext(ioDispatcher) {
        if (!_state.value.isRecording) return@withContext null
        val fallbackDurationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(300L)
        val startUs = capturedStartTimelineUs
        // Transfer ownership of the file before clearing activeRecordingFile (Audit E16)
        val file = activeRecordingFile
        activeRecordingFile = null

        meteringJob?.cancel()
        val stoppedCleanly = runCatching { recorder?.stop() }.isSuccess
        cleanupRecorder()
        _state.value = VoiceOverState(isRecording = false)

        if (!stoppedCleanly || file == null || !file.exists() || file.length() == 0L) {
            runCatching { file?.delete() }
            _state.value = VoiceOverState(error = "Voice-over recording was too short or failed to save.")
            return@withContext null
        }

        val realDurationUs = inspectDurationUs(file) ?: (fallbackDurationMs * 1000L)
        val asset = MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = Uri.fromFile(file).toString(),
            managedCopyPath = file.absolutePath,
            displayName = "Voice-Over (${(realDurationUs / 1_000_000L).coerceAtLeast(1L)}s)",
            kind = MediaAssetKind.AUDIO,
            mimeType = "audio/mp4",
            durationUs = realDurationUs.coerceAtLeast(300_000L),
            sizeBytes = file.length(),
            hasAudio = true,
            isMissing = false
        )
        RecordedVoiceOverResult(asset = asset, timelineStartUs = startUs)
    }

    fun cancelRecording() {
        meteringJob?.cancel()
        val fileToDiscard = activeRecordingFile
        activeRecordingFile = null
        val mr = recorder
        recorder = null
        scope.launch {
            runCatching { mr?.stop() }
            runCatching { mr?.reset() }
            runCatching { mr?.release() }
            runCatching { fileToDiscard?.delete() }
        }
        _state.value = VoiceOverState()
    }

    private fun inspectDurationUs(file: File): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.times(1000L)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun cleanupRecorder() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
    }
}
