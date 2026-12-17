package com.vyomyn.ai.feature.diagnostics

import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
internal fun V1ScanPanel(workspace: V1MediaWorkspace,onBusy:(Boolean)->Unit) {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var immersive by remember { mutableStateOf<Boolean?>(null) }
    val selectedSlot=if(immersive==true)V1HudPlacement.P1 else V1HudPlacement.P2
    val bank=remember(selectedSlot) { V1FixedHudStore(context,selectedSlot) }
    val journal=remember { V1DiagnosticJournal(context) }
    val live by journal.live.collectAsState()
    var clock by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(live?.state) {
        while(live?.state=="running") {
            clock=android.os.SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    var source by remember { mutableStateOf<V1Source?>(null) }
    var pair by remember { mutableStateOf<V1CalibratedPair?>(null) }
    var counterSamples by remember { mutableStateOf<List<Pair<Long,V1CalibratedHud>>>(emptyList()) }
    var nameSamples by remember { mutableStateOf<List<Pair<Long,V1PovSelection>>>(emptyList()) }
    var pendingCounter by remember { mutableStateOf<V1CalibratedHud?>(null) }
    var pendingName by remember { mutableStateOf<V1PovSelection?>(null) }
    var expectedCount by remember { mutableStateOf("") }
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
    var chosenMode by remember { mutableStateOf<V1MatchMode?>(null) }
    val mode=chosenMode?:V1MatchMode.HP
    var result by remember { mutableStateOf<V1NativeCounterResult?>(null) }
    var score by remember { mutableStateOf<V1ScanScore?>(null) }
    var music by remember { mutableStateOf<Uri?>(null) }
    var montage by remember { mutableStateOf<V1GameplayQualification.Result?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun run(action:suspend ()->Unit) {
        if(busy) return
        busy=true
        job=scope.launch {
            onBusy(true)
            try { action() }
            catch(e:CancellationException) {
                message=e.message?:"Canceled."
                runCatching { journal.finish("cancelled",message) };throw e
            }
            catch(e:Exception) {
                message=e.message?:e.javaClass.simpleName
                runCatching { journal.finish("failed",e.stackTraceToString()) }
            }
            finally { busy=false;onBusy(false) }
        }
    }
    fun clearSelection() { selection=null; pendingCounter=null; pendingName=null; expectedCount=""; viewport=calibrationViewport(.5,.5,1.0); navigating=true }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) run {
            source=null; pair=null; counterSamples=emptyList();nameSamples=emptyList(); names=emptyMap(); truth=null; result=null; score=null; montage=null
            preview=null; loaded=-1; clearSelection()
            require(immersive!=null && chosenMode!=null) { "Select match mode and Immersive ON/OFF before choosing a replay." }
            val slot=selectedSlot
            message="Loading the selected Immersive profile…"
            val prepared=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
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
                src to bank.selected(layout)
            }
            source=prepared.first
            pair=prepared.second.counter?.pair(slot)
            names=prepared.second.name?.let { mapOf(slot to it.selection()) } ?: emptyMap()
            step=if(pair==null) 0 else if(names.isEmpty()) 3 else 6
            time=0; scrub=0f; scrubbing=false
            message=when(step) {
                0 -> "First use of this Immersive setting or aspect ratio: confirm three distinct kill counts."
                3 -> "Counter profile loaded. Confirm your player name at three different moments."
                else -> "Selected Immersive profile loaded. Ready to generate."
            }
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
                    require(it.mode==mode.name) { "Labels do not match the selected match mode." }
                    // Validate format and tolerance now, before any predictions.
                    V1ScanAccuracy.evaluate(it,src.contentSha256,src.asset.durationUs,emptyList(),emptyList(),emptyList())
                }
            }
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
        if(uri!=null)scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val report=requireNotNull(journal.latestReport()?:montage?.report) { "No diagnostic report yet" }
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{it.write(report.encodeToByteArray())}
                }
                if(!busy)message="Diagnostic report saved."
            } catch(e:Exception) { if(!busy)message=e.message?:"Report export failed" }
        }
    }
    LaunchedEffect(source,time,step) {
        val src=source
        loaded=-1; preview=null
        if(src!=null && step<6) {
            try {
                val frame=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) {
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
        Text("Auto Edit",style=MaterialTheme.typography.titleMedium)
        Text("Select match mode")
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            V1MatchMode.entries.forEach { m ->
                val label=when(m) { V1MatchMode.HP->"HP"; V1MatchMode.SND->"SnD"; else->"Control" }
                FilterChip(selected=chosenMode==m,onClick={
                    chosenMode=m;truth=null;score=null;montage=null
                },enabled=!busy,label={Text(label)})
            }
        }
        Text("Immersive mode")
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            listOf(true,false).forEach { option ->
                FilterChip(selected=immersive==option,onClick={
                    if(immersive!=option) {
                        immersive=option;source=null;pair=null;names=emptyMap()
                        counterSamples=emptyList();nameSamples=emptyList()
                        truth=null;result=null;score=null;montage=null
                        step=0;preview=null;loaded=-1;clearSelection()
                        message="Immersive ${if(option)"ON" else "OFF"} selected. Choose gameplay."
                    }
                },enabled=!busy,label={Text(if(option)"ON" else "OFF")})
            }
        }
        Text("Offline · landscape 1080p+ · selected-player evidence only")
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            Button(enabled=!busy,onClick={chooseMusic.launch(arrayOf("audio/*"))}) { Text(if(music==null)"Choose music (optional)" else "Change music") }
            if(music!=null)TextButton(enabled=!busy,onClick={music=null}){Text("Clear")}
        }
        Button(onClick={picker.launch(arrayOf("video/*"))},enabled=!busy && immersive!=null && chosenMode!=null) { Text("Choose gameplay") }
        if(live!=null) {
            val snapshot=requireNotNull(live)
            val end=if(snapshot.state=="running")maxOf(clock,snapshot.lastWorkMs) else snapshot.lastWorkMs
            val elapsed=(end-snapshot.startedMs).coerceAtLeast(0)/1000
            val stageSec=(snapshot.lastWorkMs-snapshot.stageStartedMs).coerceAtLeast(1)/1000.0
            val rate=snapshot.frames/stageSec
            Text("${snapshot.stage} · ${snapshot.state}",style=MaterialTheme.typography.titleMedium)
            val fraction=snapshot.fraction
            if(fraction!=null) {
                LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
                Text("Stage progress: ${(fraction*100).toInt()}%")
            } else if(snapshot.state=="running") LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Elapsed ${elapsed/60}m ${elapsed%60}s · Last activity ${((end-snapshot.lastWorkMs).coerceAtLeast(0)/1000)}s ago")
            if(snapshot.frames>0) {
                Text("Decoded ${snapshot.frames} frames · ${"%.1f".format(java.util.Locale.ROOT,rate)} FPS")
                Text("Name matched ${snapshot.owned} · Accepted reads ${snapshot.accepted} · Latest raw count ${snapshot.rawCount?:"—"}")
                Text("Latest accepted margin ${snapshot.lastMargin?.let { "%.2f".format(java.util.Locale.ROOT,it) }?:"—"}")
                Text(snapshot.reads.entries.joinToString(" · ") { "${it.key}: ${it.value}" })
            }
            if(snapshot.unit=="output frames" || snapshot.unit=="motion frames") Text("${snapshot.unit}: ${snapshot.done} / ${snapshot.total}")
            if(snapshot.unit=="source µs") Text("Source position ${snapshot.done/1_000_000}s / ${(snapshot.total?:0)/1_000_000}s")
            if(snapshot.state=="running" && fraction!=null && fraction>.02f && fraction<1f) {
                val remaining=(stageSec*(1.0/fraction-1)).toLong().coerceAtLeast(0)
                Text("Estimated remaining in this stage: ${remaining/60}m ${remaining%60}s")
            }
            Text("Candidate transitions ${snapshot.candidates} · RAM PSS ${snapshot.pssKb/1024} MB · Thermal status ${snapshot.thermalStatus?:"unavailable"}")
            if(snapshot.state=="running" && end-snapshot.lastWorkMs>15000)
                Text("No measured work update for 15+ seconds. This stage may be slow; export a diagnostic snapshot before cancelling.",color=MaterialTheme.colorScheme.error)
        } else if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(live!=null || journal.hasReport()) OutlinedButton(onClick={saveReport.launch("GHOST-V1-diagnostic.json")}) { Text("Save diagnostic report") }
        if(busy) TextButton(onClick={job?.cancel(CancellationException("Cancelled by user"))}) { Text("Cancel") }
        val src=source
        if(src!=null) {
            Text("${src.displayWidth} × ${src.displayHeight} · ${src.contentSha256.take(12)}")
            if(step<6) {
                val title=if(step<3) "Kill counter · sample ${step+1} of 3" else "Player name · sample ${step-2} of 3"
                Text(title,style=MaterialTheme.typography.titleSmall)
                Text(if(step<3) "Choose a different kill count at a different moment. Tap the number; GHOST aligns the crop."
                    else "Choose a different moment showing your full player name. Tap the name or use the suggested region.")
                val nameSlot=selectedSlot
                val nameCounter=if(step>=3) pair?.placements()?.get(nameSlot)?.counter else null
                val layout=V1HudLayout(src.displayWidth,src.displayHeight)
                val suggested=if(step<3) counterSamples.firstOrNull()?.second?.counter
                    else nameSamples.firstOrNull()?.second?.region ?: nameCounter?.let { V1NameAlignment.zone(layout,it) }
                val activeSelection=selection ?: suggested
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected=navigating,onClick={navigating=true},label={Text("Zoom / pan")},enabled=!busy)
                    FilterChip(selected=!navigating,onClick={navigating=false},label={Text(if(step<3) "Tap counter" else "Tap name")},enabled=!busy)
                    TextButton(onClick={clearSelection()},enabled=!busy){Text("Fit / clear")}
                }
                val bitmap=preview
                val ready=bitmap!=null && loaded==time && !scrubbing
                if(ready && bitmap!=null) RegionPreview(bitmap,viewport,activeSelection,!busy,navigating,
                    Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat()/bitmap.height),
                    onViewport={viewport=it},onMagnify={viewport=it;navigating=false},
                    onTapPoint={ x:Double,y:Double ->
                        selection=if(step<3) V1HudAlignment.hint(layout,x,y)
                            else nameCounter?.let { V1NameAlignment.hint(layout,it,x,y) }
                        pendingCounter=null;pendingName=null
                    },
                    onSelect={selection=it;pendingCounter=null;pendingName=null})
                else Text("Choose a clear preview frame.")
                Slider(value=scrub,enabled=!busy,onValueChange={scrub=it;scrubbing=true;selection=null;pendingCounter=null;pendingName=null;expectedCount=""},
                    onValueChangeFinished={time=(scrub*(src.asset.durationUs-1).toDouble()).toLong();scrubbing=false})
                Text("%.3f s".format(java.util.Locale.ROOT,time/1_000_000.0))
                if(step<3) OutlinedTextField(value=expectedCount,
                    onValueChange={ value -> if(value.length<=2 && value.all { it in '0'..'9' }) expectedCount=value },
                    label={Text("Visible count (optional)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                    singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
                Button(enabled=ready && activeSelection!=null && !busy && pendingCounter==null && pendingName==null,onClick={
                    val region=requireNotNull(activeSelection)
                    run {
                        if(step<3) {
                            require(V1CalibrationRules.newMoment(counterSamples.map { it.first },time)) { "Choose a different moment at least one second away." }
                            message="Automatically aligning the counter and checking nearby frames…"
                            val calibrated=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                                V1NativeHudScanner(context,work.checkpoint).calibrate(src,region,time,
                                    expectedCount.toIntOrNull(),fixedRegion=counterSamples.firstOrNull()?.second?.counter)
                            }
                            require(V1CalibrationRules.newCount(counterSamples.map { requireNotNull(it.second.detectedCount) },
                                requireNotNull(calibrated.detectedCount))) { "This kill count is already saved. Choose a different number." }
                            selection=calibrated.counter
                            val c=calibrated.counter
                            viewport=calibrationViewport((c.left+c.right)/2,(c.top+c.bottom)/2,10.0)
                            navigating=false
                            pendingCounter=calibrated
                            message="Found count ${calibrated.detectedCount}. Confirm the number before saving."
                        } else {
                            require(V1CalibrationRules.newMoment(nameSamples.map { it.first },time)) { "Choose a different moment at least one second away." }
                            message="Finding the full player name and checking nearby native frames…"
                            val aligned=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                                V1NativeHudScanner(context,work.checkpoint).calibrateName(src,requireNotNull(pair),nameSlot,region,time,nameSamples.firstOrNull()?.second?.region)
                            }
                            selection=aligned.region
                            pendingName=aligned
                            message="Check the enlarged player name before confirming."
                        }
                    }
                }) { Text(if(step<3) "Find counter automatically" else "Find player name automatically") }
            } else {
                var inspect by remember { mutableStateOf(false) }
                TextButton(enabled=!busy,onClick={inspect=!inspect}) { Text(if(inspect)"Hide calibration samples" else "Inspect calibration samples") }
                if(inspect) {
                    val activePair=pair
                    if(activePair!=null) {
                        Text("Saved counter samples",style=MaterialTheme.typography.titleSmall)
                        activePair.placements().getValue(selectedSlot).strips().forEachIndexed { index,strip ->
                            val image=remember(activePair,index) {
                                val rgb=V1DualHudProbe.field(strip,390)
                                Bitmap.createBitmap(IntArray(100*43) { i ->
                                    (255 shl 24) or ((rgb[i*3].toInt() and 255) shl 16) or
                                    ((rgb[i*3+1].toInt() and 255) shl 8) or (rgb[i*3+2].toInt() and 255)
                                },100,43,Bitmap.Config.ARGB_8888).asImageBitmap()
                            }
                            Image(image,contentDescription="Counter sample ${index+1}",modifier=Modifier.fillMaxWidth().height(48.dp))
                        }
                    }
                    Text("Saved player-name samples",style=MaterialTheme.typography.titleSmall)
                    val currentNames=names[selectedSlot]?.templates.orEmpty()
                    currentNames.forEachIndexed { index,rgb ->
                        val image=remember(currentNames,index) {
                            Bitmap.createBitmap(IntArray(PovGuard.W*PovGuard.H) { i ->
                                (255 shl 24) or ((rgb[i*3].toInt() and 255) shl 16) or
                                ((rgb[i*3+1].toInt() and 255) shl 8) or (rgb[i*3+2].toInt() and 255)
                            },PovGuard.W,PovGuard.H,Bitmap.Config.ARGB_8888).asImageBitmap()
                        }
                        Image(image,contentDescription="Name sample ${index+1}",modifier=Modifier.fillMaxWidth().height(48.dp))
                    }
                }
                Button(enabled=!busy,onClick={labels.launch(arrayOf("application/json","text/plain","application/octet-stream"))}) { Text(if(truth==null) "Select independent labels (optional)" else "Change independent labels") }
                if(truth!=null)TextButton(enabled=!busy,onClick={truth=null;score=null;montage=null}){Text("Clear labels")}
                Button(enabled=!busy,onClick={run {
                    result=null;score=null;message="Scanning native frames and checking selected-player coverage…"
                    withContext(Dispatchers.IO) { journal.begin(src,requireNotNull(pair),names,"scan",mode) }
                    val scanned=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { work ->
                        val selected=requireNotNull(pair)
                        V1NativeHudScanner(context,work.checkpoint,journal).scan(src,selected,names).also {
                            V1CompletedScanCache(context).write(src,selected,names,it)
                        }
                    }
                    result=scanned
                    val expected=truth
                    if(expected!=null) score=V1ScanAccuracy.evaluate(expected,src.contentSha256,src.asset.durationUs,
                        scanned.transitions,scanned.owned,scanned.unresolved)
                    message=if(scanned.coarse.none { it.status==V1ReadStatus.ACCEPTED }) "No verified HUD reads. Check your selections or recalibrate."
                        else "Scan complete. Evidence is review-only."
                    withContext(Dispatchers.IO) { journal.finish("completed",message) }
                }}) { Text("Scan and verify") }
                Button(enabled=!busy,onClick={run {
                    montage=null
                    withContext(Dispatchers.IO) { journal.begin(src,requireNotNull(pair),names,"montage",mode) }
                    val rendered=V1GameplayQualification.run(context,workspace,src,
                        requireNotNull(pair),names,truth,music,mode,diagnostics=journal,
                        onScan={ result=it }){message=it}
                    montage=rendered
                    score=rendered.score
                    withContext(Dispatchers.IO) { journal.finish("completed","Montage generated",rendered.report) }
                    message=if(rendered.score?.passes==true) "Labelled gameplay fixture passed; montage created." else "Review-only montage created. Accuracy not independently verified."
                }}) { Text(if(truth==null)"Generate review montage" else "Verify + generate GHOST V1 montage") }
                Text("Without labels, unresolved events are excluded and accuracy is not certified. Release stays gated.",style=MaterialTheme.typography.bodySmall)
            }
            if(step==6) {
                TextButton(enabled=!busy,onClick={
                    pair=null;counterSamples=emptyList();result=null;score=null;montage=null;step=0;clearSelection()
                    message="Calibrate the new counter position. Existing saved profiles are preserved."
                }) { Text("Recalibrate selected counter") }
                TextButton(enabled=!busy,onClick={
                    names=emptyMap();nameSamples=emptyList();result=null;score=null;montage=null;step=3;clearSelection()
                    message="Calibrate the new player name. Existing saved profiles are preserved."
                }) { Text("Recalibrate selected player name") }
            }
        }
        pendingName?.let { calibrated ->
            val image=remember(calibrated) {
                val rgb=requireNotNull(calibrated.confirmedRgb)
                Bitmap.createBitmap(IntArray(PovGuard.W*PovGuard.H) { i ->
                    (255 shl 24) or ((rgb[i*3].toInt() and 255) shl 16) or
                        ((rgb[i*3+1].toInt() and 255) shl 8) or (rgb[i*3+2].toInt() and 255)
                },PovGuard.W,PovGuard.H,Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            AlertDialog(onDismissRequest={if(!busy) pendingName=null},
                title={Text("Is this your full player name?")},
                text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Image(image,contentDescription="Aligned native player name",modifier=Modifier.fillMaxWidth().height(100.dp))
                    Text("Confirm only if the full name is readable, belongs to you and contains no kill icon or count.")
                }},
                confirmButton={TextButton(enabled=!busy,onClick={run {
                    val rgb=requireNotNull(calibrated.confirmedRgb)
                    require(V1CalibrationRules.newMoment(nameSamples.map { it.first },time)) { "Choose a different moment." }
                    require(nameSamples.all { (_,prior) ->
                        val other=requireNotNull(prior.confirmedRgb)
                        PovGuard(other).matches(rgb) && PovGuard(rgb).matches(other)
                    }) { "This name does not match your earlier sample. Choose your own name again." }
                    val updated=nameSamples+(time to calibrated)
                    if(updated.size==3) {
                        val profile=V1NameProfile(layout=V1HudLayout(requireNotNull(source).displayWidth,requireNotNull(source).displayHeight),
                            region=calibrated.region,
                            references=updated.map { java.util.Base64.getEncoder().encodeToString(requireNotNull(it.second.confirmedRgb)) },
                            times=updated.map { it.first })
                        withContext(Dispatchers.IO) { bank.add(profile) }
                        names=mapOf(selectedSlot to profile.selection())
                    }
                    nameSamples=updated;step++;clearSelection()
                    message=if(step==6) "Calibration saved. Ready to generate a review montage." else "Name sample saved. Choose a different gameplay moment."
                }}){Text("Yes, continue")}},
                dismissButton={TextButton(enabled=!busy,onClick={
                    pendingName=null;selection=null
                    message="Tap your name again on a clear frame."
                }){Text("Wrong or incomplete name")}})
        }
        pendingCounter?.let { calibrated ->
            val counterImage=remember(calibrated) {
                val rgb=V1DualHudProbe.field(calibrated.strips().first(),390)
                Bitmap.createBitmap(IntArray(100*43) { i ->
                    (255 shl 24) or ((rgb[i*3].toInt() and 255) shl 16) or
                        ((rgb[i*3+1].toInt() and 255) shl 8) or (rgb[i*3+2].toInt() and 255)
                },100,43,Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            AlertDialog(onDismissRequest={ if(!busy) pendingCounter=null },
                title={Text("Detected count: ${calibrated.detectedCount}")},
                text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Image(counterImage,contentDescription="Aligned native counter crop",modifier=Modifier.fillMaxWidth().height(100.dp))
                    Text("Confirm only if the detected number matches this image and your player's kill count.")
                }},
                confirmButton={TextButton(enabled=!busy,onClick={run {
                    val count=requireNotNull(calibrated.detectedCount)
                    require(V1CalibrationRules.newMoment(counterSamples.map { it.first },time)) { "Choose a different moment." }
                    require(V1CalibrationRules.newCount(counterSamples.map { requireNotNull(it.second.detectedCount) },count)) {
                        "You already confirmed this count. Choose another kill count."
                    }
                    val updated=counterSamples+(time to calibrated)
                    if(updated.size==3) {
                        val hud=updated.first().second.copy(references=updated.map { it.second.references.first() },detectedCount=null)
                        val profile=V1CounterProfile(hud=hud,counts=updated.map { requireNotNull(it.second.detectedCount) },
                            times=updated.map { it.first })
                        withContext(Dispatchers.IO) { bank.add(profile) }
                        pair=profile.pair(selectedSlot)
                    }
                    counterSamples=updated;step++;if(step==3 && names.isNotEmpty()) step=6
                    clearSelection()
                    message=when(step) {
                        3 -> "Counter calibration saved. Select three moments showing your player name."
                        6 -> "Calibration saved. Ready to generate."
                        else -> "Counter sample saved. Choose a different kill count."
                    }
                }}){Text("Correct, continue")}},
                dismissButton={TextButton(enabled=!busy,onClick={
                    pendingCounter=null
                    message="Enter the visible count if needed, then find counter again."
                }){Text("Wrong count")}})
        }
        result?.let { r -> Text("${r.transitions.size} supported transitions · ${r.unresolved.size} unresolved intervals · ${r.owned.size} owned ranges") }
        score?.let { s -> Text("Matched ${s.matched}/${s.expected} · false positives ${s.falsePositives} · missed ${s.missed} · foreign ticks ${s.foreignCoverageTicks} · missing protection ${s.missingKillCoverage} · unresolved labelled kills ${s.unresolved}")
            Text(if(s.passes) "This labelled fixture passed. Other modes remain separate gates." else "Accuracy gate not passed.") }
        montage?.let { result ->
            Text("${result.rendered.frames} frames · ${result.rendered.musicStatus} · ${result.rendered.outcome.entry.lane}")
            Button(enabled=!busy,onClick={saveMontage.launch("GHOST-V1-gameplay.mp4")}) { Text("Save generated montage") }

        }
        Text(message)
    }
}
