package com.vyomyn.ai.ghost

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import com.vyomyn.ai.BuildConfig
import com.vyomyn.ai.ghost.v1.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal data class V1LiveDiagnostic(val stage:String,val state:String,val startedMs:Long,
    val stageStartedMs:Long,val lastWorkMs:Long,val done:Long,val total:Long?,val unit:String,
    val frames:Long,val owned:Long,val accepted:Long,val rawCount:Int?,val pssKb:Long,
    val thermalStatus:Int?,val reads:Map<String,Long>,val candidates:Int=0,val lastMargin:Double?=null) {
    val fraction:Float? get()=total?.takeIf { it>0 }?.let { (done.toDouble()/it).toFloat().coerceIn(0f,1f) }
}

/** Atomic operation reports survive failure, cancellation and process death.
 * A running report after process death is incomplete, not a successful scan. */
internal class V1DiagnosticJournal(context:Context) {
    private val ctx=context.applicationContext
    private val dir=File(ctx.filesDir,"ghost-v1-diagnostics").apply { mkdirs() }
    private val state=MutableStateFlow<V1LiveDiagnostic?>(null)
    val live=state.asStateFlow()
    private var file:File?=null
    private var metadata=JSONObject()
    private var evidenceFile:File?=null
    private val recentReads=ArrayDeque<JSONObject>()
    private var events=JSONArray()
    private var current:V1LiveDiagnostic?=null
    private var lastPublish=0L
    private fun now()=SystemClock.elapsedRealtime()
    val active:Boolean get()=state.value?.state=="running"
    @Synchronized fun begin(source:V1Source,pair:V1CalibratedPair,names:Map<V1HudPlacement,V1PovSelection>,operation:String,mode:V1MatchMode?=null) {
        val stamp=now()
        file=File(dir,"${System.currentTimeMillis()}-${UUID.randomUUID()}.report.json")
        metadata=JSONObject().put("schema","ghost.v1.diagnostic/2").put("build",BuildConfig.DIAGNOSTIC_BUILD_SHA)
            .put("device",Build.MODEL).put("sdk",Build.VERSION.SDK_INT).put("operation",operation)
            .put("sourceSha256",source.contentSha256).put("width",source.displayWidth).put("height",source.displayHeight)
            .put("durationUs",source.asset.durationUs).put("matchMode",mode?.name?:JSONObject.NULL)
            .put("immersive",if(pair.singlePlacement)pair.singleSlot==V1HudPlacement.P1 else JSONObject.NULL)
            .put("counterRegions",JSONArray().apply { pair.placements().forEach { (slot,hud) ->
                put(region(hud.counter).put("placement",slot.name).put("samples",hud.references.size))
            } })
            .put("nameRegions",JSONArray().apply { names.values.forEach { name ->
                put(region(name.region).put("samples",name.templates.size.coerceAtLeast(1)))
            } })
        events=JSONArray();evidenceFile=null;recentReads.clear();lastPublish=0
        current=V1LiveDiagnostic("Preparing","running",stamp,stamp,stamp,0,null,"",0,0,0,null,0,null,emptyMap())
        event("begin","Preparing");publish(true)
    }
    private fun region(r:com.vyomyn.ai.ghost.api.HudRegion)=JSONObject().put("left",r.left).put("top",r.top)
        .put("right",r.right).put("bottom",r.bottom)
    private fun event(kind:String,detail:String) {
        val c=current?:return
        events.put(JSONObject().put("elapsedMs",now()-c.startedMs).put("kind",kind).put("detail",detail))
    }
    @Synchronized fun stage(label:String,total:Long?=null,unit:String="") {
        val c=current?:return
        if(c.state!="running")return
        val t=now()
        current=c.copy(stage=label,stageStartedMs=t,lastWorkMs=t,done=0,total=total,unit=unit,
            frames=0,owned=0,accepted=0,rawCount=null,reads=emptyMap(),lastMargin=null)
        event("stage",label);publish(true)
    }
    @Synchronized fun work(done:Long,total:Long?=null,unit:String="") {
        val c=current?:return
        if(c.state!="running")return
        current=c.copy(done=done.coerceAtLeast(0),total=total?:c.total,unit=unit.ifEmpty { c.unit },lastWorkMs=now())
        publish(false)
    }
    @Synchronized fun frame(ptsUs:Long,totalUs:Long,owned:Boolean?,read:V1CounterRead?) {
        val c=current?:return
        if(c.state!="running")return
        if(read!=null) {
            if(recentReads.size>=256)recentReads.removeFirst()
            recentReads.addLast(JSONObject().put("ptsUs",read.ptsUs).put("status",read.status.name)
                .put("count",read.value?:JSONObject.NULL).put("margin",read.confidence?:JSONObject.NULL))
        }
        val reads=if(read==null)c.reads else c.reads+(read.status.name to ((c.reads[read.status.name]?:0)+1))
        current=c.copy(done=ptsUs.coerceIn(0,totalUs),total=totalUs,unit="source µs",
            frames=c.frames+1,owned=c.owned+(if(owned==true)1 else 0),
            accepted=c.accepted+(if(read?.status==V1ReadStatus.ACCEPTED)1 else 0),
            rawCount=read?.value?:c.rawCount,reads=reads,lastWorkMs=now(),lastMargin=read?.confidence?:c.lastMargin)
        publish(false)
    }
    @Synchronized fun scanComplete(scan:V1NativeCounterResult) {
        val c=current?:return
        fun rows(values:List<V1CounterRead>)=JSONArray().apply { values.forEach { r ->
            put(JSONObject().put("ptsUs",r.ptsUs).put("status",r.status.name)
                .put("count",r.value?:JSONObject.NULL).put("margin",r.confidence?:JSONObject.NULL))
        } }
        val evidence=JSONObject().put("coarse",rows(scan.coarse)).put("dense",rows(scan.dense))
            .put("transitions",JSONArray().apply { scan.transitions.forEach { t ->
                put(JSONObject().put("beforeUs",t.before.ptsUs).put("afterUs",t.after.ptsUs)
                    .put("before",t.before.value).put("after",t.after.value).put("supportUs",t.lastSupportUs))
            } })
            .put("owned",JSONArray().apply { scan.owned.forEach { r -> put(JSONObject().put("start",r.start).put("end",r.endExclusive)) } })
            .put("unresolved",JSONArray().apply { scan.unresolved.forEach { r -> put(JSONObject().put("startUs",r.first).put("endUs",r.last)) } })
        val target=File(dir,requireNotNull(file).name.removeSuffix(".report.json")+".scan.json")
        atomicWrite(target,evidence.toString())
        evidenceFile=target
        current=c.copy(candidates=scan.transitions.size)
        event("scanComplete","${scan.transitions.size} supported candidate transitions")
        publish(true)
    }
    @Synchronized fun finish(status:String,detail:String,report:String?=null) {
        val c=current?:return
        if(c.state!="running")return
        event(status,detail)
        if(report!=null) metadata.put("montageReport",runCatching { JSONObject(report) }.getOrElse { JSONObject().put("text",report) })
        current=c.copy(state=status,lastWorkMs=now())
        publish(true)
    }
    private fun publish(force:Boolean) {
        val t=now();val c=current?:return
        if(!force && t-lastPublish<1000)return
        lastPublish=t
        val power=ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val updated=c.copy(pssKb=Debug.getPss(),thermalStatus=power?.currentThermalStatus)
        current=updated;state.value=updated
        val payload=JSONObject(metadata.toString()).put("state",updated.state).put("stage",updated.stage)
            .put("elapsedMs",t-updated.startedMs).put("stageElapsedMs",t-updated.stageStartedMs)
            .put("lastWorkAgoMs",t-updated.lastWorkMs).put("completed",updated.done)
            .put("total",updated.total?:JSONObject.NULL).put("unit",updated.unit)
            .put("decodedFrames",updated.frames).put("ownedFrames",updated.owned)
            .put("acceptedReads",updated.accepted).put("lastRawCount",updated.rawCount?:JSONObject.NULL)
            .put("processPssKb",updated.pssKb).put("thermalStatus",updated.thermalStatus?:JSONObject.NULL)
            .put("lastMargin",updated.lastMargin?:JSONObject.NULL)
            .put("reads",JSONObject(updated.reads)).put("candidateTransitions",updated.candidates)
            .put("events",events).put("recentReads",JSONArray(recentReads.toList()))
            .put("scanEvidenceFile",evidenceFile?.name?:JSONObject.NULL)
        val target=file?:return
        atomicWrite(target,payload.toString())
    }
    private fun atomicWrite(target:File,payload:String) {
        val atomic=AtomicFile(target)
        val stream=atomic.startWrite()
        try { stream.write(payload.encodeToByteArray());atomic.finishWrite(stream) }
        catch(t:Throwable) { atomic.failWrite(stream);throw t }
    }
    @Synchronized fun latestReport():String? {
        val target=file ?: dir.listFiles()?.filter { it.name.endsWith(".report.json") }?.maxByOrNull { it.lastModified() }
        return target?.let {
            runCatching {
                val report=JSONObject(AtomicFile(it).openRead().use { stream -> stream.readBytes().decodeToString() })
                val scan=report.optString("scanEvidenceFile","")
                if(scan.endsWith(".scan.json") && !scan.contains('/') && !scan.contains('\\')) {
                    val evidence=AtomicFile(File(dir,scan)).openRead().use { stream -> stream.readBytes().decodeToString() }
                    report.put("scanEvidence",JSONObject(evidence))
                }
                report.toString(2)
            }.getOrNull()
        }
    }
    fun hasReport():Boolean=dir.listFiles()?.any { it.name.endsWith(".report.json") }==true
}
