package com.vyomyn.ai.ghost.v1

import android.content.Context
import com.vyomyn.ai.ghost.api.PovRange
import java.io.File

/** Fail-closed handoff: independent labels qualify the scanner, but the output
 * presentation pins must use detected PTS. No truth-derived substitute kill.
 * This is a qualification adapter, not authority for unlabelled production footage.
 */
internal object V1QualifiedScanHandoff {
    /** Review-only candidate montage for private device acceptance. No inferred or
     * label-supplied kill, no accuracy assertion, no unresolved candidate promotion. */
    fun reviewAnchors(source: V1Source,transitions: List<V1CounterTransition>,
        owned: List<PovRange>,unresolved: List<LongRange>): List<V1KillAnchor> {
        val end=V1OutputClock.usToTicks(source.asset.durationUs)
        val rows=transitions.sortedBy { it.after.ptsUs }
        require(rows.distinctBy { it.after.ptsUs }.size==rows.size)
        return rows.mapNotNull { row ->
            require(row.before.status==V1ReadStatus.ACCEPTED && row.after.status==V1ReadStatus.ACCEPTED &&
                row.after.value==row.before.value!!+1 && row.before.ptsUs<row.after.ptsUs &&
                row.lastSupportUs>=row.after.ptsUs)
            val tick=V1OutputClock.usToTicks(row.after.ptsUs)
            val start=V1OutputClock.usToTicks(row.before.ptsUs)
            val stop=V1OutputClock.usToTicks(row.lastSupportUs)+1
            require(stop<=end && owned.any { start>=it.start && stop<=it.endExclusive })
            if(unresolved.any { row.after.ptsUs in it }) null
            else V1KillAnchor("candidate-${row.after.ptsUs}",tick,start,stop)
        }
    }
    fun anchors(truth: V1ScanTruth, source: V1Source, transitions: List<V1CounterTransition>,
        owned: List<PovRange>, unresolved: List<LongRange>): List<V1KillAnchor> {
        val score=V1ScanAccuracy.evaluate(truth,source.contentSha256,source.asset.durationUs,
            transitions,owned,unresolved)
        require(score.passes) { "Independent scanner accuracy gate did not pass: $score" }
        return truth.kills.zip(transitions.sortedBy { it.after.ptsUs }).map { (label,transition) ->
            val tick=V1OutputClock.usToTicks(transition.after.ptsUs)
            val start=minOf(label.protectStart,V1OutputClock.usToTicks(transition.before.ptsUs))
            val end=maxOf(label.protectEndExclusive,V1OutputClock.usToTicks(transition.lastSupportUs)+1)
            require(owned.any { start>=it.start && end<=it.endExclusive })
            V1KillAnchor(label.id,tick,start,end)
        }
    }
}

/** Shared combined emulator qualification. The work directory belongs to the caller's
 * media lease; the caller must clean up on cancellation. Synthetic probe uses small
 * frames and explicitly supplied motion vectors; no production enablement.
 */
internal object V1CombinedQualification {
    data class Result(val frames:Long,val audioFrames:Long,val musicStatus:V1MusicStatus,
        val truePeak:Double,val fadeApplied:Boolean,val outcome:V1CreativeRenderScheduler.Outcome)
    suspend fun render(context:Context,source:V1Source,pts:LongArray,anchors:List<V1KillAnchor>,
        owned:List<PovRange>,mode:V1MatchMode,motion:List<V1MotionEvidence>,musicPcm:File?,
        operation:V1CreativeRenderScheduler.Operation,history:CreativeHistoryStore,work:File,
        destination:File,check:()->Unit,
        motionProvider:((V1EditPlan,V1FrameSchedule,List<LongRange>)->List<V1MotionEvidence>)?=null,
        beforePublish:()->Unit={},emulatorEncoderProbe:Boolean=false,stageProgress:(String)->Unit={},
        progress:(Long,Long)->Unit):Result {
        require(work.isDirectory && destination.parentFile?.isDirectory==true && !destination.exists())
        val synthetic=source.displayWidth<=640 && source.displayHeight<=360
        if(!synthetic) {
            V1HudLayout(source.displayWidth,source.displayHeight)
            require(motionProvider!=null && motion.isEmpty()) { "Gameplay requires native motion evidence" }
        }
        val plan=V1EditPlanner.native(anchors,pts,source.asset.durationUs,mode,owned,check)
        val byId=anchors.associateBy{it.id}
        val pins=plan.groups.flatMapIndexed{clip,g->
            g.span.eventIds.zip(g.killFrames){id,index->V1FramePin(index,byId.getValue(id).tick/6,clip)}
        }
        val schedule=V1FrameSchedule(pts,plan.spans,source.asset.durationUs,check,pins)
        // Protect every scheduled presentation from the labelled/evidence bracket as
        // well as the ±27-frame kill guard. Do not rely on guessed clip durations.
        val protected=mutableListOf<LongRange>()
        var active:Long?=null
        var last=-1L
        val killFrames=plan.groups.flatMap{it.killFrames}
        for(frame in schedule.frames()) {
            if(frame.index%64==0L)check()
            val tick=frame.sourcePtsUs*6
            val safe=anchors.any{tick in it.protectStart until it.protectEndExclusive} ||
                killFrames.any{kotlin.math.abs(it-frame.index)<=27}
            if(safe && active==null)active=frame.index
            if(!safe && active!=null){protected+=active..last;active=null}
            last=frame.index
        }
        active?.let{protected+=it..last}
        val fade=V1T13.eligible(plan.frames,killFrames,protected)
        val observed=motionProvider?.invoke(plan,schedule,protected)?:motion
        val eligibleMotion=observed.filter{row->protected.none{row.frame in it} && (fade==null||row.frame<fade.startFrame)}
        val bitrate=if(synthetic)2_000_000 else 19_000_000
        val game=File(work,"combined-game.f32")
        val mix=File(work,"combined-mix.f32")
        val audio=File(work,"combined-audio.m4a")
        val fitted=musicPcm?.let{File(work,"combined-fitted.f32")}
        var status=V1MusicStatus.GAMEPLAY_ONLY
        var peak=0.0
        var complete=false
        try {
            stageProgress("Extracting gameplay audio")
            V1AudioWriter.gameplay(context,source.asset,plan,game,check)
            if(musicPcm!=null && fitted!=null) {
                stageProgress("Analyzing and fitting music")
                val features=V1MusicFrontend.analyze(musicPcm,check)?.features
                status=V1AudioNet.fit(musicPcm,plan.audioFrames,fitted,features,check)
            }
            stageProgress("Mixing audio")
            V1AudioNet.mix(game,fitted,plan.audioFrames,mix,check)
            stageProgress("Encoding audio")
            V1AudioWriter.encodeQualified(context,mix,audio,check)
            val scheduler=V1CreativeRenderScheduler(history)
            val outcome=scheduler.execute(operation,source.contentSha256,plan,eligibleMotion,true,
                render={base,selected->
                    val a=base.blur.associateBy{it.frame};val b=selected.blur.associateBy{it.frame}
                    val differences=(a.keys+b.keys).filter{a[it]!=b[it]}.toSet()
                    val verifier=V1RenderedVariationVerifier(operation.operationId,source.contentSha256,
                        plan,schedule,protected,differences,false)
                    val video=File(work,"combined-video.mp4")
                    check(!video.exists())
                    try {
                        stageProgress("Rendering native 60 FPS montage")
                        val result=V1CfrVideoWriter.writeCombinedProbe(context,source,schedule,video,"video/avc",
                            bitrate,base.blur,selected.blur,fade,verifier,check,emulatorEncoderProbe,progress)
                        check(result.frames==plan.frames)
                        val proof=verifier.finish()
                        val muxed=File(work,"combined-staging.mp4")
                        stageProgress("Muxing and verifying audio/video")
                        V1AudioWriter.mux(video,audio,muxed,plan,check)
                        peak=V1AudioWriter.measure(context,muxed,check)
                        check(peak<=V1TruePeak.LIMIT)
                        V1CreativeRenderScheduler.Rendered(muxed,proof)
                    } finally {video.delete()}
                },commit={file,entry->
                    check(entry.operationId==operation.operationId)
                    check()
                    beforePublish()
                    java.nio.file.Files.move(file.toPath(),destination.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                })
            check(!outcome.replayed && destination.isFile && destination.length()>0)
            complete=true
            return Result(plan.frames,plan.audioFrames,status,peak,fade!=null,outcome)
        } finally {
            listOfNotNull(game,mix,audio,fitted,File(work,"combined-video.mp4"),File(work,"combined-staging.mp4")).forEach{it.delete()}
            if(!complete)destination.delete()
        }
    }
}
