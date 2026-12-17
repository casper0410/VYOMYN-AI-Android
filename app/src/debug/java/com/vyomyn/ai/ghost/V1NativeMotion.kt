package com.vyomyn.ai.ghost

import android.content.Context
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.v1.*
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.abs

/** Actual LK on selected scheduled source presentations. No tracks cross a cut,
 * repeat a source frame, or use a foreign-player frame. Motion is not inferred from kills.
 */
internal object V1NativeMotion {
    fun collect(context:Context,source:V1Source,plan:V1EditPlan,schedule:V1FrameSchedule,
        protected:List<LongRange>,check:()->Unit,progress:(Long,Long)->Unit={_,_->}):List<V1MotionEvidence> {
        check(OpenCVLoader.initLocal()) { "Native OpenCV unavailable" }
        val w=480;val h=216
        val mask=Mat.zeros(h,w,CvType.CV_8UC1)
        val roi=mask.submat(25,145,45,435)
        val rgb=Mat(h,w,CvType.CV_8UC3)
        var prev=Mat(h,w,CvType.CV_8UC1)
        var next=Mat(h,w,CvType.CV_8UC1)
        val corners=MatOfPoint();val before=MatOfPoint2f();val after=MatOfPoint2f()
        val status=MatOfByte();val errors=MatOfFloat()
        try {
            roi.setTo(Scalar(255.0))
            val frames=schedule.frames().iterator()
            var pending=if(frames.hasNext())frames.next() else null
            var last:V1ScheduledFrame?=null
            val cuts=plan.groups.dropLast(1).map{it.endFrame}
            val result=mutableListOf<V1MotionEvidence>()
            var crop:ReplayCrop?=null
            ReplayDecoder(context,source.asset,check).decodeV1Hud(plan.spans.first().start/6,
                (plan.spans.last().endExclusive-1)/6) { pts,image,rotation ->
                val scheduled=pending
                if(scheduled!=null && pts>=scheduled.sourcePtsUs) {
                    check(pts==scheduled.sourcePtsUs) { "Native motion source presentation mismatch" }
                    val rect=image.cropRect
                    val sampler=crop?:ReplayCrop(rect.width(),rect.height(),rotation,HudRegion(0.0,0.0,1.0,1.0),w,h).also{crop=it}
                    rgb.put(0,0,sampler.extract(image))
                    Imgproc.cvtColor(rgb,next,Imgproc.COLOR_RGB2GRAY)
                    val previous=last
                    if(previous!=null && scheduled.clipIndex==previous.clipIndex && scheduled.index==previous.index+1 &&
                        pts>previous.sourcePtsUs && protected.none{scheduled.index in it} &&
                        cuts.none{abs(it-scheduled.index)<=24}) {
                        Imgproc.goodFeaturesToTrack(prev,corners,150,.02,7.0,mask)
                        val points=corners.toArray()
                        if(points.size>=15) {
                            before.fromArray(*points)
                            Video.calcOpticalFlowPyrLK(prev,next,before,after,status,errors,Size(21.0,21.0),3)
                            val moved=after.toArray();val valid=status.toArray()
                            val kept=points.indices.filter{valid[it].toInt()==1 &&
                                moved[it].x.isFinite() && moved[it].y.isFinite()}
                            V1Motion.evidence(scheduled.index,plan.groups[scheduled.clipIndex].id,
                                kept.map{moved[it].x-points[it].x}.toDoubleArray(),
                                kept.map{moved[it].y-points[it].y}.toDoubleArray())?.let(result::add)
                        }
                    }
                    var tail=scheduled
                    pending=if(frames.hasNext())frames.next() else null
                    while(pending?.sourcePtsUs==pts) {
                        tail=requireNotNull(pending)
                        pending=if(frames.hasNext())frames.next() else null
                    }
                    last=tail
                    progress(tail.index+1,plan.frames)
                    val swap=prev;prev=next;next=swap
                    check()
                }
            }
            check(pending==null) { "Native motion decoder ended before all selected presentations" }
            return result
        } finally {
            roi.release();mask.release();rgb.release();prev.release();next.release()
            corners.release();before.release();after.release();status.release();errors.release()
        }
    }
}
