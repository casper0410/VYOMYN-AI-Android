package com.vyomyn.ai.feature.diagnostics

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.ghost.v1.V1QualificationResult
import com.vyomyn.ai.ghost.v1.V1RenderQualification
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun V1QualificationPanel(
    container: AppContainer,
    hp: String?,
    snd: String?,
    music: String?,
    onBusy: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var evidence by rememberSaveable { mutableStateOf<Uri?>(null) }
    var candidateMusic by rememberSaveable { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var stage by remember { mutableStateOf<String?>(null) }
    var fraction by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<V1QualificationResult?>(null) }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) evidence = it
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        val file = result?.file
        if (uri != null && file != null) {
            job = scope.launch {
                onBusy(true)
                stage = "Saving validated MP4"
                fraction = null
                try {
                    withContext(Dispatchers.IO) {
                        try {
                            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                                file.inputStream().use { input ->
                                    val buffer = ByteArray(128 * 1024)
                                    while (true) {
                                        ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        output.write(buffer, 0, n)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                            throw e
                        }
                    }
                    message = "MP4 saved."
                } catch (e: CancellationException) {
                    message = "Save canceled."
                    throw e
                } catch (e: Exception) {
                    message = "Save failed: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    stage = null
                    onBusy(false)
                }
            }
        }
    }
    fun start(source: String) {
        val input = evidence ?: return
        message = null
        job = scope.launch {
            onBusy(true)
            stage = "Preparing source-bound qualification"
            fraction = null
            try {
                result = V1RenderQualification(context.applicationContext, container.ghostV1MediaWorkspace)
                    .render(Uri.parse(source), input, music?.let(Uri::parse), candidateMusic) { name, progress ->
                        stage = name
                        fraction = progress
                    }
            } catch (e: CancellationException) {
                message = "Qualification canceled."
                throw e
            } catch (e: Exception) {
                message = "Qualification stopped: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                stage = null
                onBusy(false)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("GHOST V1 render qualification", style = MaterialTheme.typography.titleMedium)
        Text("Use independently verified anchors and player coverage. This check exercises native pacing, video and AudioNet fallback. Automatic detection and creative effects require separate qualification.",
            style = MaterialTheme.typography.bodySmall)
        val running = job?.isActive == true
        Row {
            Checkbox(checked = candidateMusic, onCheckedChange = { candidateMusic = it }, enabled = !running && music != null)
            Text("Test offline candidate music analysis (short songs). Original V5 parity pending.", style = MaterialTheme.typography.bodySmall)
        }
        ObsidianSecondaryButton(
            if (evidence == null) "Select V1 qualification JSON" else "Qualification JSON selected · change",
            { select.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            Modifier.fillMaxWidth(), enabled = !running
        )
        hp?.let { source -> ObsidianSecondaryButton("Render selected Hardpoint source", { start(source) },
            Modifier.fillMaxWidth(), enabled = evidence != null && !running) }
        snd?.let { source -> ObsidianSecondaryButton("Render selected SnD source", { start(source) },
            Modifier.fillMaxWidth(), enabled = evidence != null && !running) }
        stage?.let { label ->
            Text(label)
            fraction?.let { value ->
                LinearProgressIndicator(progress = { value }, modifier = Modifier.fillMaxWidth())
            } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            ObsidianSecondaryButton("Cancel V1 check", { job?.cancel() }, Modifier.fillMaxWidth())
        }
        result?.let { rendered ->
            Text("${rendered.clips} clips · ${rendered.plannedKills} protected inputs · ${rendered.frames} frames")
            Text("${rendered.video.decoder} → ${rendered.video.encoder}", style = MaterialTheme.typography.bodySmall)
            Text("${rendered.audioFrames} planned audio frames · ${rendered.musicStatus.name.lowercase(Locale.ROOT).replace('_', ' ')} · ${String.format(Locale.ROOT, "%.2f", 20 * kotlin.math.log10(rendered.truePeak))} dBTP")
            // Drop the current preview while another codec is active. Keep the last successful file for retry.
            DisposableEffect(rendered.file) {
                onDispose { rendered.file.delete() }
            }
            if (!running) {
                V1QualificationPreview(rendered) { message = it }
                ObsidianSecondaryButton("Save V1 comparison MP4", { save.launch("GHOST-V1-qualification.mp4") }, Modifier.fillMaxWidth())
            }
        }
        message?.let { Text(it, color = ObsidianColors.StatusWarning) }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun V1QualificationPreview(result: V1QualificationResult, onError: (String) -> Unit) {
    val context = LocalContext.current
    val player = remember(result.file) { ExoPlayer.Builder(context).build() }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                onError("Playback failed (${error.errorCodeName}). You can save the validated file and retry in another player.")
            }
        }
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(result.file)))
        player.prepare()
        onDispose { player.release() }
    }
    AndroidView(
        factory = { PlayerView(it) }, update = { it.player = player }, onRelease = { it.player = null },
        modifier = Modifier.fillMaxWidth().aspectRatio(result.width.toFloat() / result.height)
    )
}
