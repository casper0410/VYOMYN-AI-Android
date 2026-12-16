package com.vyomyn.ai.feature.diagnostics

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun DeviceBenchmarkScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val runner = remember(container) { DeviceBenchmarkRunner(context.applicationContext, container) }
    val state by runner.ui.collectAsStateWithLifecycle()
    val player by runner.player.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var hp by rememberSaveable { mutableStateOf<String?>(null) }
    var snd by rememberSaveable { mutableStateOf<String?>(null) }
    var music by rememberSaveable { mutableStateOf<String?>(null) }
    var truth by rememberSaveable { mutableStateOf<String?>(null) }
    var gemma by rememberSaveable { mutableStateOf<String?>(null) }
    var includeVideos by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var qualifying by remember { mutableStateOf(false) }
    var v1Open by rememberSaveable { mutableStateOf(false) }
    var v1ScanOpen by rememberSaveable { mutableStateOf(false) }
    fun persisted(uri: Uri?): String? {
        if (uri == null) return null
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return uri.toString()
    }
    val hpPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { hp = persisted(it) ?: hp }
    val sndPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { snd = persisted(it) ?: snd }
    val musicPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { music = persisted(it) ?: music }
    val truthPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { truth = persisted(it) ?: truth }
    val gemmaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { gemma = persisted(it) ?: gemma }
    val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try { runner.saveReport(uri, includeVideos); message = "Report saved." }
            catch (e: Exception) { message = e.message ?: "Report save failed." }
            finally { saving = false }
        }
    }
    val busy = state.running || job?.isActive == true || saving || qualifying
    if (v1ScanOpen) {
        BackHandler { if (!qualifying) v1ScanOpen=false }
        ObsidianScreenBackground {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal=16.dp)) {
                ObsidianTopBar(title="GHOST V1 scanner",onBack={if(!qualifying) v1ScanOpen=false})
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=12.dp)) {
                    V1ScanPanel(container) { qualifying=it }
                }
            }
        }
        return
    }
    if (v1Open) {
        BackHandler { if (!qualifying) v1Open = false }
        ObsidianScreenBackground {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
                ObsidianTopBar(title = "GHOST V1 qualification", onBack = { if (!qualifying) v1Open = false })
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                    V1QualificationPanel(container, hp, snd, music) { qualifying = it }
                }
            }
        }
        return
    }
    BackHandler(enabled = busy) { message = "Cancel the current device check before leaving." }
    ObsidianScreenBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
            ObsidianTopBar(title = "Device benchmarks", onBack = { if (!busy) onBack() else message = "Cancel the current device check before leaving." })
            player?.let { activePlayer ->
                AndroidView(factory = { PlayerView(it).apply { useController = false } },
                    update = { it.player = activePlayer }, onRelease = { it.player = null },
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    Text("Runs real Android models, playback and exports in isolated test projects. Your normal editor is separate.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Keep this screen open during playback checks. Select the original reference HP and SnD replays; other HUD placements are not qualified by this preset.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!state.running) {
                    item { ObsidianSecondaryButton(if (hp == null) "Select original Hardpoint replay" else "Hardpoint selected · change",
                        { hpPicker.launch(arrayOf("video/*")) }, Modifier.fillMaxWidth(), enabled = !busy) }
                    item { ObsidianSecondaryButton(if (snd == null) "Select original SnD replay" else "SnD selected · change",
                        { sndPicker.launch(arrayOf("video/*")) }, Modifier.fillMaxWidth(), enabled = !busy) }
                    item { ObsidianSecondaryButton(if (music == null) "Select music (recommended)" else "Music selected · change",
                        { musicPicker.launch(arrayOf("audio/*")) }, Modifier.fillMaxWidth(), enabled = !busy) }
                    item { ObsidianSecondaryButton(if (gemma == null) "Select E4B model (optional)" else "E4B model selected · change",
                        { gemmaPicker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !busy) }
                    item { ObsidianSecondaryButton(if (truth == null) "Import labelled reference JSON (optional)" else "Reference labels selected · change",
                        { truthPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, Modifier.fillMaxWidth(), enabled = !busy) }
                    item {
                        Text("For the sniper recovery check, select the original Hardpoint replay, a soundtrack, and optionally the supported E4B model. Save the report with videos for decoded comparison.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    item { ObsidianPrimaryButton("Run targeted Sniper check", {
                        message = null
                        job = scope.launch { runner.run(BenchInputs(hp?.let(Uri::parse), null, music?.let(Uri::parse),
                            truth?.let(Uri::parse), gemma?.let(Uri::parse), targeted = true)) }
                    }, Modifier.fillMaxWidth(), enabled = !busy && hp != null && music != null) }
                    item { ObsidianSecondaryButton("Run full device benchmarks", {
                        message = null
                        job = scope.launch { runner.run(BenchInputs(hp?.let(Uri::parse), snd?.let(Uri::parse), music?.let(Uri::parse),
                            truth?.let(Uri::parse), gemma?.let(Uri::parse))) }
                    }, Modifier.fillMaxWidth(), enabled = !busy && (hp != null || snd != null)) }
                }
                if (state.running) item {
                    Text(state.stage, style = MaterialTheme.typography.titleMedium)
                    val progress = state.progress
                    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text((progress * 100).toInt().toString() + "% of current stage")
                    }
                    Text(state.rows.size.toString() + " checks recorded")
                    ObsidianSecondaryButton("Cancel safely", { runner.cancel(); job?.cancel() }, Modifier.fillMaxWidth())
                }
                items(state.rows) { row ->
                    ObsidianCard(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(row.name, style = MaterialTheme.typography.titleMedium)
                            Text(row.status, color = if (row.status == "FAIL" || row.status == "BLOCKED")
                                ObsidianColors.StatusWarning else ObsidianColors.TextSecondary)
                            Text(row.detail, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (state.folder != null && !busy) item {
                    Row {
                        Checkbox(checked = includeVideos, onCheckedChange = { includeVideos = it })
                        Text("Include exported test videos (larger ZIP)", Modifier.padding(top = 12.dp))
                    }
                    ObsidianPrimaryButton("Save benchmark report ZIP", { savePicker.launch("VYOMYN-device-benchmark.zip") },
                        Modifier.fillMaxWidth())
                }
                message?.let { text -> item { Text(text, color = ObsidianColors.StatusWarning) } }
                if (!busy) item {
                    if(com.vyomyn.ai.BuildConfig.DEBUG) ObsidianSecondaryButton("Open GHOST V1 scanner qualification",
                        { v1ScanOpen=true },Modifier.fillMaxWidth(),enabled=!busy)
                    ObsidianSecondaryButton("Open GHOST V1 render qualification", { v1Open = true },
                        Modifier.fillMaxWidth(), enabled = hp != null || snd != null)
                }
            }
        }
    }
}
