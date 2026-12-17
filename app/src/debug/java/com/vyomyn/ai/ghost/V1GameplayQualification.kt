package com.vyomyn.ai.ghost

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.v1.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Actual calibrated gameplay qualification path. One media lease covers scanning,
 * native motion, music, rendering and cleanup. The independent labels remain a
 * qualification gate, not a substitute for detected kill PTS.
 */
internal object V1GameplayQualification {
    data class Result(val file:File,val rendered:V1CombinedQualification.Result,val score:V1ScanScore?,val report:String)
    private fun hash(context:Context,source:V1Source,check:()->Unit):String {
        val digest=MessageDigest.getInstance("SHA-256")
        val stream=source.asset.managedCopyPath?.let{File(it).inputStream()}
            ?:context.contentResolver.openInputStream(Uri.parse(source.asset.uriString))
        requireNotNull(stream).use{input->
            val buf=ByteArray(256*1024)
            while(true){check();val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
        }
        return digest.digest().hex()
    }
    suspend fun run(context:Context,workspace:V1MediaWorkspace,source:V1Source,pair:V1CalibratedPair,
        names:Map<V1HudPlacement,V1PovSelection>,truth:V1ScanTruth?,music:Uri?,mode:V1MatchMode,
        diagnostics:V1DiagnosticJournal?=null,
        onScan:(V1NativeCounterResult)->Unit={},progress:(String)->Unit):Result {
        val started=android.os.SystemClock.elapsedRealtime()
        require(truth==null || truth.mode==mode.name)
        var published:File?=null
        var complete=false
        try {
            val output=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { job->
                V1HudLayout(source.displayWidth,source.displayHeight)
                progress("Scanning actual CounterNet and selected-player POV")
                val cache=V1CompletedScanCache(context)
                // The persisted cache independently binds all calibration inputs;
                // session results are reused only after this exact key check.
                val prior=cache.read(source,pair,names)
                val scan=if(prior!=null) {
                    diagnostics?.stage("Reusing completed scan")
                    require(hash(context,source,job.checkpoint)==source.contentSha256) { "Source changed since scan" }
                    diagnostics?.scanComplete(prior)
                    prior
                } else {
                    val fresh=V1NativeHudScanner(context,job.checkpoint,diagnostics).scan(source,pair,names)
                    cache.write(source,pair,names,fresh)
                    fresh
                }
                onScan(scan)
                val score=truth?.let{V1ScanAccuracy.evaluate(it,source.contentSha256,source.asset.durationUs,
                    scan.transitions,scan.owned,scan.unresolved)}
                val anchors=if(truth!=null) V1QualifiedScanHandoff.anchors(truth,source,scan.transitions,scan.owned,scan.unresolved)
                    else V1QualifiedScanHandoff.reviewAnchors(source,scan.transitions,scan.owned,scan.unresolved)
                require(anchors.isNotEmpty()) { "No supported candidate events outside unresolved intervals. Use Scan and verify to inspect evidence." }
                progress("Indexing original presentations")
                diagnostics?.stage("Indexing video presentations",source.asset.durationUs,"source µs")
                val ex=openSource(context,source.asset)
                val pts=try {
                    val track=(0 until ex.trackCount).single{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
                    ex.selectTrack(track)
                    var times=LongArray(8192);var count=0
                    while(ex.sampleTrackIndex>=0) {
                        if(count%4096==0)job.checkpoint()
                        require(count<1_000_000)
                        if(count==times.size)times=times.copyOf(times.size*2)
                        times[count++]=ex.sampleTime
                        if(count%128==0)diagnostics?.work(ex.sampleTime,source.asset.durationUs,"source µs")
                        ex.advance()
                    }
                    times.copyOf(count).also{it.sort()}
                } finally {ex.release()}
                val plan=V1EditPlanner.native(anchors,pts,source.asset.durationUs,mode,scan.owned,job.checkpoint)
                val song=music?.let{uri->
                    val asset=MediaAssetRef(uriString=uri.toString(),displayName="Local music",kind=MediaAssetKind.AUDIO)
                    val media=openSource(context,asset)
                    val duration=try {
                        (0 until media.trackCount).map(media::getTrackFormat).single{
                            it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
                        }.getLong(MediaFormat.KEY_DURATION)
                    } finally {media.release()}
                    require(duration>0)
                    asset.copy(durationUs=duration)
                }
                val seconds=plan.frames/60.0
                val songBytes=((song?.durationUs?:0L)/1_000_000.0*48000*8).toLong()
                val required=(seconds*(2*19_000_000/8+48000*8*4)).toLong()+songBytes+128L*1024*1024
                check(job.directory.usableSpace>=required) { "Insufficient temporary storage for native montage" }
                val pcm=song?.let{
                    progress("Decoding selected music")
                    diagnostics?.stage("Decoding selected music")
                    File(job.directory,"source-song.f32").also{file->V1AudioWriter.music(context,it,file,job.checkpoint)}
                }
                val dir=File(context.filesDir,if(truth==null)"ghost-v1-device-review" else "ghost-v1-qualification")
                check(dir.isDirectory||dir.mkdirs())
                val operationId=UUID.randomUUID().toString()
                val operation=V1CreativeRenderScheduler.Operation(operationId,"device-review",1,"v1-candidate/1",System.currentTimeMillis())
                val destination=File(dir,"$operationId.mp4")
                published=destination
                val history=CreativeHistoryStore({File(dir,"history")})
                val rendered=V1CombinedQualification.render(context,source,pts,anchors,scan.owned,mode,
                    emptyList(),pcm,operation,history,job.directory,destination,job.checkpoint,
                    motionProvider={edit,schedule,protected->
                        progress("Tracking real gameplay motion")
                        diagnostics?.stage("Tracking real gameplay motion")
                        V1NativeMotion.collect(context,source,edit,schedule,protected,job.checkpoint) { done,total ->
                            diagnostics?.work(done,total,"motion frames")
                        }
                    },beforePublish={
                        progress("Rechecking source identity")
                        diagnostics?.stage("Rechecking source identity")
                        require(hash(context,source,job.checkpoint)==source.contentSha256) { "Source changed during montage" }
                    },stageProgress={ label -> diagnostics?.stage(label) }) { done,total ->
                        progress("Rendering native 60 FPS montage · $done/$total")
                        diagnostics?.work(done,total,"output frames")
                    }
                val report=org.json.JSONObject().apply {
                    put("schema","ghost.v1.device-report/1");put("sourceSha256",source.contentSha256)
                    put("build",com.vyomyn.ai.BuildConfig.DIAGNOSTIC_BUILD_SHA)
                    put("device",android.os.Build.MODEL);put("sdk",android.os.Build.VERSION.SDK_INT)
                    put("mode",mode.name);put("width",source.displayWidth);put("height",source.displayHeight)
                    put("durationUs",source.asset.durationUs);put("independentTruth",truth!=null)
                    put("authority",if(score?.passes==true)"labelled_fixture_pass" else "review_only")
                    put("elapsedMs",android.os.SystemClock.elapsedRealtime()-started)
                    put("frames",rendered.frames);put("audioSamples",rendered.audioFrames)
                    put("musicStatus",rendered.musicStatus.name);put("truePeak",rendered.truePeak)
                    put("fadeApplied",rendered.fadeApplied);put("lane",rendered.outcome.entry.lane.name)
                    put("changedFrames",rendered.outcome.changedFrames?:0L)
                    put("operationId",operationId)
                    put("transitions",org.json.JSONArray().apply { scan.transitions.forEach { t ->
                        put(org.json.JSONObject().put("beforeUs",t.before.ptsUs).put("afterUs",t.after.ptsUs)
                            .put("supportUs",t.lastSupportUs).put("before",t.before.value).put("after",t.after.value))
                    } })
                    put("renderedAnchors",org.json.JSONArray().apply { anchors.forEach { a ->
                        put(org.json.JSONObject().put("id",a.id).put("tick",a.tick)
                            .put("protectStart",a.protectStart).put("protectEndExclusive",a.protectEndExclusive))
                    } })
                    put("owned",org.json.JSONArray().apply { scan.owned.forEach { r ->
                        put(org.json.JSONObject().put("startTick",r.start).put("endExclusiveTick",r.endExclusive))
                    } })
                    put("unresolved",org.json.JSONArray().apply { scan.unresolved.forEach { r ->
                        put(org.json.JSONObject().put("startUs",r.first).put("endUs",r.last))
                    } })
                    score?.let { put("score",org.json.JSONObject().put("expected",it.expected)
                        .put("matched",it.matched).put("falsePositives",it.falsePositives).put("missed",it.missed)
                        .put("foreignCoverageTicks",it.foreignCoverageTicks).put("missingKillCoverage",it.missingKillCoverage)
                        .put("unresolved",it.unresolved).put("passes",it.passes)) }
                }.toString(2)
                Result(destination,rendered,score,report)
            }
            complete=true
            return output
        } finally {
            if(!complete)published?.delete()
        }
    }
}
