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
    data class Result(val file:File,val rendered:V1CombinedQualification.Result,val score:V1ScanScore)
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
        names:Map<V1HudPlacement,V1PovSelection>,truth:V1ScanTruth,music:Uri?,
        progress:(String)->Unit):Result {
        var published:File?=null
        var complete=false
        try {
            val output=workspace.run(V1PlanStage.NATIVE_RENDER,0,{}) { job->
                V1HudLayout(source.displayWidth,source.displayHeight)
                progress("Scanning actual CounterNet and selected-player POV")
                val scan=V1NativeHudScanner(context,job.checkpoint).scan(source,pair,names)
                val score=V1ScanAccuracy.evaluate(truth,source.contentSha256,source.asset.durationUs,
                    scan.transitions,scan.owned,scan.unresolved)
                val anchors=V1QualifiedScanHandoff.anchors(truth,source,scan.transitions,scan.owned,scan.unresolved)
                progress("Indexing original presentations")
                val ex=openSource(context,source.asset)
                val pts=try {
                    val track=(0 until ex.trackCount).single{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
                    ex.selectTrack(track)
                    var times=LongArray(8192);var count=0
                    while(ex.sampleTrackIndex>=0) {
                        if(count%4096==0)job.checkpoint()
                        require(count<1_000_000)
                        if(count==times.size)times=times.copyOf(times.size*2)
                        times[count++]=ex.sampleTime;ex.advance()
                    }
                    times.copyOf(count).also{it.sort()}
                } finally {ex.release()}
                val mode=V1MatchMode.valueOf(truth.mode)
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
                    File(job.directory,"source-song.f32").also{file->V1AudioWriter.music(context,it,file,job.checkpoint)}
                }
                val dir=File(context.filesDir,"ghost-v1-qualification")
                check(dir.isDirectory||dir.mkdirs())
                val operationId=UUID.randomUUID().toString()
                val operation=V1CreativeRenderScheduler.Operation(operationId,"qualification",1,"v1-candidate/1",System.currentTimeMillis())
                val destination=File(dir,"$operationId.mp4")
                published=destination
                val history=CreativeHistoryStore({File(dir,"history")})
                val rendered=V1CombinedQualification.render(context,source,pts,anchors,scan.owned,mode,
                    emptyList(),pcm,operation,history,job.directory,destination,job.checkpoint,
                    motionProvider={edit,schedule,protected->
                        progress("Tracking real gameplay motion")
                        V1NativeMotion.collect(context,source,edit,schedule,protected,job.checkpoint)
                    },beforePublish={
                        progress("Rechecking source identity")
                        require(hash(context,source,job.checkpoint)==source.contentSha256) { "Source changed during montage" }
                    }) { done,total -> progress("Rendering native 60 FPS montage · $done/$total") }
                Result(destination,rendered,score)
            }
            complete=true
            return output
        } finally {
            if(!complete)published?.delete()
        }
    }
}
