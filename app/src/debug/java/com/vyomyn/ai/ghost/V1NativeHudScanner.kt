package com.vyomyn.ai.ghost

import android.content.Context
import android.media.Image
import android.net.Uri
import android.util.AtomicFile
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.v1.*
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Debug-only calibration bank; does not persist a player's name or identity.
 * Banks are stored for one explicit layout at a time and never silently stretched.
 */
@Serializable
internal data class V1CalibratedHud(val layout: V1HudLayout, val counter: HudRegion,
    val references: List<String>) {
    fun strips(): List<ByteArray> {
        require(references.size in 3..8)
        return references.map {
            require(it.length==86_000)
            Base64.getDecoder().decode(it).also { rgb ->
                require(rgb.size==V1DualHudProbe.WIDTH*V1DualHudProbe.HEIGHT*3)
            }
        }
    }
    fun region()=layout.strip(counter)
}
@Serializable
internal data class V1CalibratedPair(val version: Int=1,
    val p1: V1CalibratedHud, val p2: V1CalibratedHud) {
    init { require(version==1 && p1.layout.compatible(p2.layout) && p1.counter!=p2.counter) }
    fun placements()=mapOf(V1HudPlacement.P1 to p1,V1HudPlacement.P2 to p2)
    fun validate(): V1DualHudProbe {
        val banks=placements().mapValues { (_,slot) -> slot.region(); slot.strips() }
        val probe=V1DualHudProbe(banks)
        for((slot,rows) in banks) {
            // At least three corroborating context/counter references in each placement.
            require(rows.count { probe.probe(slot,it)!=null }>=3)
        }
        return probe
    }
}

internal class V1HudBankStore(context: Context) {
    private val atomic=AtomicFile(File(context.filesDir,"ghost-v1-hud-pair.json"))
    fun read(layout: V1HudLayout): V1CalibratedPair? {
        if(!atomic.baseFile.exists() && !File(atomic.baseFile.path+".bak").exists()) return null
        val bytes=atomic.openRead().use { it.readNBytes(2_000_001) }
        require(bytes.size<=2_000_000) { "Invalid calibration size" }
        val pair=Json.decodeFromString<V1CalibratedPair>(bytes.decodeToString())
        if(!pair.p1.layout.compatible(layout)) return null
        pair.validate()
        return pair
    }
    fun save(pair: V1CalibratedPair) {
        pair.validate()
        val bytes=Json.encodeToString(V1CalibratedPair.serializer(),pair).encodeToByteArray()
        require(bytes.size<=2_000_000)
        val stream=atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch(failure: Throwable) { atomic.failWrite(stream); throw failure }
    }
    fun clear()=atomic.delete()
}

/** Explicit name sample for this source and HUD placement, never learned from the counter.
 * The user must select the actual player name, not an arbitrary HUD graphic.
 */
internal data class V1PovSelection(val region: HudRegion,val timeUs: Long) {
    init { require(timeUs>=0) }
}

internal data class V1NativeCounterResult(val sourceSha256: String,
    val coarse: List<V1CounterRead>, val dense: List<V1CounterRead>,
    val owned: List<PovRange>, val transitions: List<V1CounterTransition>,
    val unresolved: List<LongRange>) {
    // This remains review evidence, never automatic kill authority.
    val authority="review_only"
}

internal class V1NativeHudScanner(private val context: Context,private val checkpoint: () -> Unit) {
    private fun layout(source: V1Source)=V1HudLayout(source.displayWidth,source.displayHeight)
    private fun requireSource(source: V1Source) {
        layout(source)
        val sha=MessageDigest.getInstance("SHA-256")
        val input=source.asset.managedCopyPath?.let { File(it).inputStream() }
            ?:context.contentResolver.openInputStream(Uri.parse(source.asset.uriString))
        checkNotNull(input).use {
            val buf=ByteArray(256*1024)
            while(true) { checkpoint(); val n=it.read(buf); if(n<0) break; sha.update(buf,0,n) }
        }
        require(sha.digest().hex()==source.contentSha256) { "Source changed" }
    }
    private fun crop(source: V1Source,image: Image,rotation: Int,region: HudRegion,w: Int,h: Int): ReplayCrop {
        val rect=image.cropRect
        val actual=if(rotation==90||rotation==270) V1HudLayout(rect.height(),rect.width())
            else V1HudLayout(rect.width(),rect.height())
        require(actual==layout(source)) { "Decoded upright layout changed" }
        return ReplayCrop(rect.width(),rect.height(),rotation,region,w,h)
    }

    /** Capture one placement from a user-selected clear moment. Two slots must both
     * pass before saving the bank. Independent gameplay samples still gate acceptance.
     */
    fun calibrate(source: V1Source, counter: HudRegion, timeUs: Long): V1CalibratedHud {
        requireSource(source)
        val layout=layout(source)
        val strip=layout.strip(counter)
        require(timeUs in 0 until source.asset.durationUs)
        val start=(timeUs-450_000).coerceAtLeast(0)
        val end=minOf(source.asset.durationUs-1,start+900_000)
        val rows=mutableListOf<ByteArray>()
        val reads=mutableListOf<Int?>()
        val decoder=ReplayDecoder(context,source.asset,checkpoint)
        val pixels=CounterPixels()
        CounterNet(context.assets).use { model ->
            var next=start
            var sampler: ReplayCrop?=null
            decoder.decodeV1Hud(start,end) { pts,image,rotation ->
                if(pts>=next && reads.size<8) {
                    next+=150_000
                    val c=sampler?:crop(source,image,rotation,strip,500,43).also { sampler=it }
                    val rgb=c.extract(image)
                    val field=V1DualHudProbe.field(rgb,390)
                    val value=if(pixels.ratio(field)>HUD_THRESHOLD) model.read(field).takeIf { it.reliable }?.value else null
                    reads+=value
                    if(value!=null) rows+=rgb.copyOf()
                }
            }
        }
        require(support(reads)>=3 && rows.size>=3) { "Select a clear, stable kill counter and try again" }
        val guard=V1DualHudProbe(V1HudPlacement.entries.associateWith { rows })
        require(rows.count { guard.probe(V1HudPlacement.P1,it)!=null }>=3) { "Counter is not centered or lacks context" }
        requireSource(source)
        return V1CalibratedHud(layout,counter,rows.map { Base64.getEncoder().encodeToString(it) })
    }

    fun scan(source: V1Source, pair: V1CalibratedPair,
        selections: Map<V1HudPlacement,V1PovSelection>): V1NativeCounterResult {
        requireSource(source)
        val layout=layout(source)
        require(pair.p1.layout.compatible(layout) && pair.p2.layout.compatible(layout))
        require(selections.keys==V1HudPlacement.entries.toSet())
        val probe=pair.validate()
        val decoder=ReplayDecoder(context,source.asset,checkpoint)
        val guards=selections.mapValues { (_,selection) ->
            require(selection.timeUs<source.asset.durationUs)
            var guard: PovGuard?=null
            decoder.decodeV1Hud(selection.timeUs,minOf(selection.timeUs+250_000,source.asset.durationUs-1)) { _,image,rotation ->
                if(guard==null) guard=PovGuard(crop(source,image,rotation,selection.region,PovGuard.W,PovGuard.H).extract(image))
            }
            requireNotNull(guard) { "Select a readable player name for both placements" }
        }
        val stripCrops=mutableMapOf<V1HudPlacement,ReplayCrop>()
        val nameCrops=mutableMapOf<V1HudPlacement,ReplayCrop>()
        val placements=pair.placements()
        fun ownership(image: Image,rotation: Int): Set<V1HudPlacement> =
            guards.keys.filter { slot ->
                val c=nameCrops.getOrPut(slot) { crop(source,image,rotation,selections.getValue(slot).region,PovGuard.W,PovGuard.H) }
                guards.getValue(slot).matches(c.extract(image))
            }.toSet()
        fun read(pts: Long,image: Image,rotation: Int,owned: Set<V1HudPlacement>,model: CounterNet): V1CounterRead {
            if(owned.isEmpty()) return V1CounterRead(pts,V1ReadStatus.POV_REJECTED)
            val strips=placements.mapValues { (slot,calibration) ->
                stripCrops.getOrPut(slot) { crop(source,image,rotation,calibration.region(),500,43) }.extract(image)
            }
            val decision=probe.classify(strips.getValue(V1HudPlacement.P1),strips.getValue(V1HudPlacement.P2))
            if(decision.ambiguous) return V1CounterRead(pts,V1ReadStatus.HUD_AMBIGUOUS)
            val slot=decision.placement?:return V1CounterRead(pts,V1ReadStatus.HUD_ABSENT)
            if(slot !in owned) return V1CounterRead(pts,V1ReadStatus.POV_REJECTED)
            val (value,length)=model.infer(V1DualHudProbe.field(strips.getValue(slot),390))
            val margin=model.margin(length)
            return if(margin>=1.0) V1CounterRead(pts,V1ReadStatus.ACCEPTED,slot,value,margin)
                else V1CounterRead(pts,V1ReadStatus.LOW_MARGIN,slot)
        }
        val coarse=mutableListOf<V1CounterRead>()
        val dense=mutableListOf<V1CounterRead>()
        val barriers=mutableListOf<V1CounterRead>()
        val coverage=V1OwnedCoverage()
        CounterNet(context.assets).use { model ->
            var next=0L
            decoder.decodeV1Hud(0,null) { pts,image,rotation ->
                val owned=ownership(image,rotation)
                coverage.observe(pts,owned.isNotEmpty())
                if(owned.isEmpty()) barriers+=V1CounterRead(pts,V1ReadStatus.POV_REJECTED)
                if(pts>=next) {
                    while(next<=pts) next+=500_000
                    coarse+=read(pts,image,rotation,owned,model)
                }
            }
            val windows=V1CounterEvidence.adaptiveWindows(coarse,decoder.durationUs)
            // One sequential dense pass; avoids repeating decoder startup for each window.
            if(windows.isNotEmpty()) {
                var index=0
                decoder.decodeV1Hud(windows.first().first,windows.last().last) { pts,image,rotation ->
                    while(index<windows.size && pts>windows[index].last) index++
                    if(index<windows.size && pts in windows[index]) dense+=read(pts,image,rotation,ownership(image,rotation),model)
                }
            }
        }
        val accepted=V1CounterEvidence.reconcile(dense,coarse+barriers)
        val owned=coverage.finish()
        val transitions=accepted.filter { row ->
            owned.any { range -> row.before.ptsUs*6>=range.start && row.lastSupportUs*6<range.endExclusive }
        }
        // Any coarse disagreement without one-to-one dense support stays visible for review.
        val unresolved=coarse.zipWithNext().mapNotNull { (a,b) ->
            if(a.status!=V1ReadStatus.ACCEPTED || b.status!=V1ReadStatus.ACCEPTED ||
                (a.value!=b.value && transitions.count { it.after.ptsUs in a.ptsUs..b.ptsUs }!=b.value!!-a.value!!))
                a.ptsUs..b.ptsUs else null
        }
        requireSource(source)
        return V1NativeCounterResult(source.contentSha256,coarse,dense,owned,transitions,unresolved)
    }
}
