package com.vyomyn.ai.feature.diagnostics

import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.feature.autostudio.RegionPreview
import com.vyomyn.ai.feature.autostudio.calibrationViewport
import com.vyomyn.ai.ghost.*
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.v1.*
import java.security.MessageDigest
import java.io.File
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@Composable
internal fun V1ScanPanel(container: AppContainer,onBusy:(Boolean)->Unit) {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val bank=remember { V1HudBankStore(context) }
    var source by remember { mutableStateOf<V1Source?>(null) }
    var pair by remember { mutableStateOf<V1CalibratedPair?>(null) }
    var p1 by remember { mutableStateOf<V1CalibratedHud?>(null) }
    var names by remember { mutableStateOf<Map<V1HudPlacement,V1PovSelection>>(emptyMap()) }
    var step by remember { mutableIntStateOf(0) }
    var time by remember { mutableLongStateOf(0) }
    var scrub by remember { mutableFloatStateOf(0f) }
    var scrubbing by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var loaded by remember { mutableLongStateOf(-1L) }
    var selection by remember { mutableStateOf<HudRegion?>(null) }
    var viewport by remember { mutableStateOf(calibrationViewport(.5,.5,1.0)) }
    var navigating by remember { mutableStateOf(true) }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("Choose a local replay to begin.") }
    var truth by remember { mutableStateOf<V1ScanTruth?>(null) }
    var mode by remember { mutableStateOf(V1MatchMode.HP) }
    var result by remember { mutableStateOf<V1NativeCounterResult?>(null) }
    var score by remember { mutableStateOf<V1ScanScore?>(null) }
    var music by remember { mutableStateOf<Uri?>(null) }
    var montage by remember { mutableStateOf<V1GameplayQualification.Result?>(null) }
    val busy=job?.isActive==true
    fun run(action:suspend ()->Unit) {
        if(job?.isActive==true) return
        job=scope.launch {
            onBusy(true)
            try { action() }
            catch(e:CancellationException) { message="Canceled."; throw e }
            catch(e:Exception) { message=e.message?:e.javaClass.simpleName }
            finally { onBusy(false) }
        }
    }
    fun clearSelection() { selection=null; viewport=calibrationViewport(.5,.5,1.0); navigating=true }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) run {
            source=null; pair=null; p1=null; names=emptyMap(); truth=null; result=null; score=null; montage=null
            preview=null; loaded=-1; clearSelection()
            message="Checking local video and compatible HUD calibration…"
            val prepared=container.ghostV1MediaWorkspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                val asset=MediaAssetRef(uriString=uri.toString(),displayName="V1 scanner replay",kind=MediaAssetKind.VIDEO)
                val ex=openSource(context,asset)
                val formats=try { (0 until ex.trackCount).map(ex::getTrackFormat) } finally { ex.release() }
                val format=formats.single { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true }
                val hasAudio=formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true }
                val w=format.getInteger(MediaFormat.KEY_WIDTH); val h=format.getInteger(MediaFormat.KEY_HEIGHT)
                val rot=format.getInteger(MediaFormat.KEY_ROTATION,0)
                require(rot in listOf(0,90,180,270))
                val layout=if(rot%180==0) V1HudLayout(w,h) else V1HudLayout(h,w)
                val duration=format.getLong(MediaFormat.KEY_DURATION)
                require(duration>0)
                val digest=MessageDigest.getInstance("SHA-256")
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    val buf=ByteArray(256*1024)
                    while(true) { work.checkpoint(); val n=input.read(buf); if(n<0) break; digest.update(buf,0,n) }
                }
                val src=V1Source(asset.copy(durationUs=duration,hasAudio=hasAudio),digest.digest().hex(),layout.width,layout.height)
                src to bank.read(layout)
            }
            source=prepared.first; pair=prepared.second; step=if(pair!=null) 2 else 0
            time=0; scrub=0f; scrubbing=false
            message=if(pair!=null) "Compatible counter calibration loaded. Select your player name for this replay." else "Select P1 and P2 on clear frames."
        }
    }
    val labels=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) run {
            val src=requireNotNull(source)
            truth=withContext(Dispatchers.IO) {
                val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readNBytes(2_000_001) }
                require(bytes.size<=2_000_000)
                Json.decodeFromString<V1ScanTruth>(bytes.decodeToString()).also {
                    require(it.sourceSha256==src.contentSha256) { "Labels belong to another recording." }
                    // Validate format and tolerance now, before any predictions.
                    V1ScanAccuracy.evaluate(it,src.contentSha256,src.asset.durationUs,emptyList(),emptyList(),emptyList())
                }
            }
            mode=V1MatchMode.valueOf(requireNotNull(truth).mode)
            score=null; result=null; montage=null
            message="Independent labels loaded. Tolerance: ${truth!!.toleranceUs} µs."
        }
    }
    val chooseMusic=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)music=uri
    }
    val saveMontage=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")){uri->
        val file=montage?.file
        if(uri!=null && file!=null)run {
            withContext(Dispatchers.IO) {
                try {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { out ->
                        file.inputStream().use{input->
                            val buf=ByteArray(256*1024)
                            while(true){ensureActive();val n=input.read(buf);if(n<0)break;out.write(buf,0,n)}
                        }
                    }
                } catch(e:Exception){runCatching{DocumentsContract.deleteDocument(context.contentResolver,uri)};throw e}
            }
            message="Montage saved."
        }
    }
    val saveReport=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        val report=montage?.report
        if(uri!=null && report!=null)run {
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{it.write(report.encodeToByteArray())}
            }
            message="Device report saved."
        }
    }
    LaunchedEffect(source,time,step) {
        val src=source
        loaded=-1; preview=null
        if(src!=null && step<4) {
            try {
                val frame=container.ghostV1MediaWorkspace.run(V1PlanStage.NATIVE_RENDER,0,{}) {
                    MediaMetadataRetriever().use { reader ->
                        reader.setDataSource(context,Uri.parse(src.asset.uriString))
                        val scale=minOf(1.0,1920.0/src.displayWidth)
                        reader.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST,
                            (src.displayWidth*scale).roundToInt(),(src.displayHeight*scale).roundToInt())
                    }
                }
                if(frame!=null) { preview=frame; loaded=time }
                else message="No frame available. Choose another moment."
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { message=e.message?:"Preview unavailable" }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("GHOST V1 · device acceptance",style=MaterialTheme.typography.titleMedium)
        Text("Offline · landscape 1080p+ · selected-player evidence only. Unlabelled exports are review candidates, not confirmed kills.")
        Button(onClick={picker.launch(arrayOf("video/*"))},enabled=!busy) { Text("Choose replay") }
        val src=source
        if(src!=null) {
            Text("${src.displayWidth} × ${src.displayHeight} · ${src.contentSha256.take(12)}")
            if(step<4) {
                val title=listOf("1 / 4 · P1 counter","2 / 4 · P2 counter","3 / 4 · P1 player name","4 / 4 · P2 player name")[step]
                Text(title,style=MaterialTheme.typography.titleSmall)
                Text(if(step<2) "Find this HUD placement in your own POV. Box the entire kill-counter field, including its surrounding background (100:43 shape)."
                    else "Find the matching placement showing YOUR player name. Box the full name, excluding the kill icon and count.")
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected=navigating,onClick={navigating=true},label={Text("Zoom / pan")},enabled=!busy)
                    FilterChip(selected=!navigating,onClick={navigating=false},label={Text("Draw box")},enabled=!busy)
                    TextButton(onClick={clearSelection()},enabled=!busy){Text("Fit / clear")}
                }
                val bitmap=preview
                val ready=bitmap!=null && loaded==time && !scrubbing
                if(ready && bitmap!=null) RegionPreview(bitmap,viewport,selection,!busy,navigating,
                    Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat()/bitmap.height),
                    {viewport=it},{viewport=it;navigating=false},{selection=it})
                else Text("Choose a clear preview frame.")
                Slider(value=scrub,enabled=!busy,onValueChange={scrub=it;scrubbing=true;selection=null},
                    onValueChangeFinished={time=(scrub*(src.asset.durationUs-1).toDouble()).toLong();scrubbing=false})
                Text("%.3f s".format(java.util.Locale.ROOT,time/1_000_000.0))
                Button(enabled=ready && selection!=null && !busy,onClick={
                    val region=requireNotNull(selection)
                    run {
                        if(step<2) {
                            message="Validating native counter reads…"
                            val calibrated=container.ghostV1MediaWorkspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                                V1NativeHudScanner(context,work.checkpoint).calibrate(src,region,time)
                            }
                            if(step==0) p1=calibrated else {
                                val candidate=V1CalibratedPair(p1=requireNotNull(p1),p2=calibrated)
                                withContext(Dispatchers.IO) { bank.save(candidate) }
                                pair=candidate
                            }
                        } else {
                            names=names+((if(step==2) V1HudPlacement.P1 else V1HudPlacement.P2) to V1PovSelection(region,time))
                        }
                        step++; clearSelection()
                        message=if(step==4) "Ready to scan; independent truth is required for an accuracy score." else "Selection saved. Find the next placement."
                    }
                }) { Text(if(step<2) "Validate counter" else "Confirm player name") }
            } else {
                Text("Match mode")
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    V1MatchMode.entries.forEach { m ->
                        FilterChip(selected=mode==m,onClick={mode=m;montage=null},enabled=!busy && truth==null,label={Text(m.name)})
                    }
                }
                Button(enabled=!busy,onClick={labels.launch(arrayOf("application/json","text/plain","application/octet-stream"))}) { Text(if(truth==null) "Select independent labels (optional)" else "Change independent labels") }
                if(truth!=null)TextButton(enabled=!busy,onClick={truth=null;score=null;montage=null}){Text("Clear labels")}
                Button(enabled=!busy,onClick={run {
                    result=null;score=null;message="Scanning native frames and checking selected-player coverage…"
                    val scanned=container.ghostV1MediaWorkspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                        V1NativeHudScanner(context,work.checkpoint).scan(src,requireNotNull(pair),names)
                    }
                    result=scanned
                    val expected=truth
                    if(expected!=null) score=V1ScanAccuracy.evaluate(expected,src.contentSha256,src.asset.durationUs,
                        scanned.transitions,scanned.owned,scanned.unresolved)
                    message=if(scanned.coarse.none { it.status==V1ReadStatus.ACCEPTED }) "No verified HUD reads. Check your selections or recalibrate."
                        else "Scan complete. Evidence is review-only."
                }}) { Text("Scan and verify") }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    Button(enabled=!busy,onClick={chooseMusic.launch(arrayOf("audio/*"))}) { Text(if(music==null)"Choose music (optional)" else "Change music") }
                    if(music!=null)TextButton(enabled=!busy,onClick={music=null}){Text("Clear")}
                }
                Button(enabled=!busy,onClick={run {
                    montage=null
                    val rendered=V1GameplayQualification.run(context,container.ghostV1MediaWorkspace,src,
                        requireNotNull(pair),names,truth,music,mode){message=it}
                    montage=rendered
                    score=rendered.score
                    message=if(rendered.score?.passes==true) "Labelled gameplay fixture passed; montage created." else "Review-only montage created. Accuracy not independently verified."
                }}) { Text(if(truth==null)"Generate review montage" else "Verify + generate GHOST V1 montage") }
                Text("Without labels, unresolved events are excluded and accuracy is not certified. Release stays gated.",style=MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled=!busy,onClick={run { withContext(Dispatchers.IO) { bank.clear() }
                pair=null;p1=null;names=emptyMap();result=null;score=null;step=0;clearSelection();message="Calibration reset." }}) { Text("Reset both HUD placements") }
        }
        result?.let { r -> Text("${r.transitions.size} supported transitions · ${r.unresolved.size} unresolved intervals · ${r.owned.size} owned ranges") }
        score?.let { s -> Text("Matched ${s.matched}/${s.expected} · false positives ${s.falsePositives} · missed ${s.missed} · foreign ticks ${s.foreignCoverageTicks} · missing protection ${s.missingKillCoverage} · unresolved labelled kills ${s.unresolved}")
            Text(if(s.passes) "This labelled fixture passed. Other modes remain separate gates." else "Accuracy gate not passed.") }
        montage?.let { result ->
            Text("${result.rendered.frames} frames · ${result.rendered.musicStatus} · ${result.rendered.outcome.entry.lane}")
            Button(enabled=!busy,onClick={saveMontage.launch("GHOST-V1-gameplay.mp4")}) { Text("Save generated montage") }
            OutlinedButton(enabled=!busy,onClick={saveReport.launch("GHOST-V1-device-report.json")}) { Text("Save device report") }
        }
        if(busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onClick={job?.cancel()}) { Text("Cancel") } }
        Text(message)
    }
}
