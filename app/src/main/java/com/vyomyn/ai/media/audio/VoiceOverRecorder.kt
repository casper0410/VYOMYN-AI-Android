package com.vyomyn.ai.media.audio

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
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
import java.io.File
import java.util.UUID

data class VoiceOverState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val normalizedAmplitude: Float = 0f,
    val error: String? = null
)

/**
 * Records local AAC voice-over tracks directly into app-private project storage.
 * Callers must check/request RECORD_AUDIO runtime permission strictly before calling startRecording().
 */
class VoiceOverRecorder(
    private val context: Context,
    private val storage: ProjectStorageManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtMs: Long = 0L
    private var meteringJob: Job? = null

    private val _state = MutableStateFlow(VoiceOverState())
    val state: StateFlow<VoiceOverState> = _state.asStateFlow()

    fun startRecording(projectId: String): Boolean {
        if (_state.value.isRecording) return false
        return try {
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
            outputFile = file
            startedAtMs = System.currentTimeMillis()
            _state.value = VoiceOverState(isRecording = true, elapsedMs = 0L, normalizedAmplitude = 0f)

            meteringJob?.cancel()
            meteringJob = scope.launch {
                while (isActive && _state.value.isRecording) {
                    val amp = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)
                    _state.value = VoiceOverState(
                        isRecording = true,
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                        normalizedAmplitude = amp.coerceIn(0f, 1f)
                    )
                    delay(60L)
                }
            }
            true
        } catch (t: Throwable) {
            cleanupRecorder()
            _state.value = VoiceOverState(error = t.message ?: "Unable to start microphone recording")
            false
        }
    }

    fun stopRecording(): MediaAssetRef? {
        if (!_state.value.isRecording) return null
        val durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(300L)
        val file = outputFile
        meteringJob?.cancel()
        runCatching { recorder?.stop() }
        cleanupRecorder()
        _state.value = VoiceOverState(isRecording = false)

        if (file == null || !file.exists() || file.length() == 0L) return null
        return MediaAssetRef(
            id = UUID.randomUUID().toString(),
            uriString = Uri.fromFile(file).toString(),
            managedCopyPath = file.absolutePath,
            displayName = "Voice-Over (${durationMs / 1000}s)",
            kind = MediaAssetKind.AUDIO,
            mimeType = "audio/mp4",
            durationUs = durationMs * 1000L,
            sizeBytes = file.length(),
            hasAudio = true,
            isMissing = false
        )
    }

    fun cancelRecording() {
        meteringJob?.cancel()
        runCatching { recorder?.stop() }
        cleanupRecorder()
        outputFile?.delete()
        outputFile = null
        _state.value = VoiceOverState()
    }

    private fun cleanupRecorder() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
    }
}
