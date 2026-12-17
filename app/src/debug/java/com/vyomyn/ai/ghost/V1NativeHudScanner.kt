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

/** Debug-only calibration bank. Saves geometry, never a player's identity.
 * Each aspect ratio has its own profile; compatible resolution changes may reuse it.
 */
@Serializable
internal data class V1CalibratedHud(val layout: V1HudLayout, val counter: HudRegion,
    val references: List<String>, val detectedCount: Int? = null) {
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
    val p1: V1CalibratedHud, val p2: V1CalibratedHud,
    val nameP1: HudRegion?=null, val nameP2: HudRegion?=null,
    val singlePlacement:Boolean=false,
    val singleSlot:V1HudPlacement=V1HudPlacement.P1) {
    fun nameRegion(slot:V1HudPlacement)=if(slot==V1HudPlacement.P1) nameP1 else nameP2
    init { require(version==1 && p1.layout.compatible(p2.layout) && (singlePlacement || p1.counter!=p2.counter)) }
    fun placements()=if(singlePlacement) mapOf(singleSlot to if(singleSlot==V1HudPlacement.P1)p1 else p2)
        else mapOf(V1HudPlacement.P1 to p1,V1HudPlacement.P2 to p2)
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
    private val dir=context.filesDir
    private val legacy=AtomicFile(File(dir,"ghost-v1-hud-pair.json"))
    private fun profile(layout:V1HudLayout):AtomicFile {
        fun gcd(a:Int,b:Int):Int=if(b==0) a else gcd(b,a%b)
        val d=gcd(layout.width,layout.height)
        return AtomicFile(File(dir,"ghost-v1-hud-${layout.width/d}x${layout.height/d}.json"))
    }
    private fun exists(file:AtomicFile)=file.baseFile.exists() || File(file.baseFile.path+".bak").exists()
    fun read(layout: V1HudLayout): V1CalibratedPair? {
        val preferred=profile(layout)
        val atomic=if(exists(preferred)) preferred else legacy
        if(!exists(atomic)) return null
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
        val atomic=profile(pair.p1.layout)
        val stream=atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch(failure: Throwable) { atomic.failWrite(stream); throw failure }
    }
    fun clear(layout:V1HudLayout) {
        profile(layout).delete()
        // Remove a matching legacy profile so resetting cannot resurrect it.
        if(exists(legacy)) {
            val old=runCatching {
                val bytes=legacy.openRead().use { it.readNBytes(2_000_001) }
                require(bytes.size<=2_000_000)
                Json.decodeFromString<V1CalibratedPair>(bytes.decodeToString())
            }.getOrNull()
            if(old==null || old.p1.layout.compatible(layout)) legacy.delete()
        }
    }
}

/** Explicit name sample for this source and HUD placement, never learned from the counter.
 * The user must select the actual player name, not an arbitrary HUD graphic.
 */
internal data class V1PovSelection(val region: HudRegion,val timeUs: Long,
    val confirmedRgb:ByteArray?=null,val templates:List<ByteArray> = emptyList()) {
    init { require(timeUs>=0 && (confirmedRgb==null || confirmedRgb.size==PovGuard.W*PovGuard.H*3)) }
}

internal data class V1NativeCounterResult(val sourceSha256: String,
    val coarse: List<V1CounterRead>, val dense: List<V1CounterRead>,
    val owned: List<PovRange>, val transitions: List<V1CounterTransition>,
    val unresolved: List<LongRange>) {
    // This remains review evidence, never automatic kill authority.
    val authority="review_only"
}

internal class V1NativeHudScanner(private val context: Context,private val checkpoint: () -> Unit,
    private val diagnostics:V1DiagnosticJournal?=null) {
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

    /** Capture a counter at a selected moment; later samples reuse fixed geometry. */
    fun calibrate(source: V1Source, counter: HudRegion, timeUs: Long,
        expectedCount: Int? = null, excludedPlacement: HudRegion? = null,
        fixedRegion:HudRegion?=null): V1CalibratedHud {
        requireSource(source)
        val layout=layout(source)
        require(timeUs in 0 until source.asset.durationUs)
        require(expectedCount==null || expectedCount in 0..99)
        val candidates=(fixedRegion?.let { listOf(it) } ?: V1HudAlignment.candidates(layout,counter)).filter {
            excludedPlacement==null || V1HudAlignment.distinct(excludedPlacement,it)
        }
        require(candidates.isNotEmpty()) { "Tap the visible kill number, away from the screen edge." }
        val start=(timeUs-600_000).coerceAtLeast(0)
        val end=minOf(source.asset.durationUs-1,start+1_200_000)
        val pixels=CounterPixels()
        data class Sample(val count:Int,val margin:Double,val rgb:ByteArray?)
        class Trial(val region:HudRegion) {
            var sampler:ReplayCrop?=null
            val samples=mutableListOf<Sample?>()
        }
        data class Qualified(val region:HudRegion,val count:Int,val rows:List<ByteArray>,
                             val support:Int,val quality:Double)
        val order=compareBy<Qualified> { it.support }.thenBy { it.quality }
        fun qualify(trial:Trial,retain:Boolean): Qualified? {
            // Never accept a single confident misread. Demand consecutive equal reads.
            val runs=mutableListOf<MutableList<Sample>>()
            var current:MutableList<Sample>?=null
            for(sample in trial.samples) {
                if(sample==null) { current=null; continue }
                val prior=current
                if(prior!=null && prior.last().count==sample.count) prior.add(sample)
                else { val next=mutableListOf(sample); runs.add(next); current=next }
            }
            return runs.filter { it.size>=3 }.mapNotNull { run ->
                if(!retain) Qualified(trial.region,run.first().count,emptyList(),run.size,run.map { it.margin }.average())
                else {
                    val rows=run.map { requireNotNull(it.rgb) }
                    val guard=V1DualHudProbe(V1HudPlacement.entries.associateWith { rows })
                    val valid=run.filter { guard.probe(V1HudPlacement.P1,requireNotNull(it.rgb))!=null }
                    if(valid.size<3) null else Qualified(trial.region,run.first().count,
                        valid.map { requireNotNull(it.rgb) },valid.size,valid.map { it.margin }.average())
                }
            }.maxWithOrNull(order)
        }
        fun search(regions:List<HudRegion>,model:CounterNet,retain:Boolean): List<Qualified> {
            if(regions.isEmpty()) return emptyList()
            val trials=regions.map { Trial(it) }
            var next=start
            var sampled=0
            ReplayDecoder(context,source.asset,checkpoint).decodeV1Hud(start,end) { pts,image,rotation ->
                if(pts>=next && sampled<8) {
                    next=pts+150_000
                    sampled++
                    for(trial in trials) {
                        checkpoint()
                        val sampler=trial.sampler?:crop(source,image,rotation,layout.strip(trial.region),500,43)
                            .also { trial.sampler=it }
                        val rgb=sampler.extract(image)
                        val field=V1DualHudProbe.field(rgb,390)
                        val sample=if(pixels.ratio(field)>HUD_THRESHOLD &&
                            V1DualHudProbe.counterCenter(field) in 49.0..55.0) {
                            val (value,length)=model.infer(field)
                            val margin=model.margin(length)
                            if(margin>=1.0 && (expectedCount==null || value==expectedCount))
                                Sample(value,margin,if(retain) rgb.copyOf() else null) else null
                        } else null
                        trial.samples.add(sample)
                    }
                }
            }
            return trials.mapNotNull { qualify(it,retain) }.sortedWith(order.reversed())
        }
        // The common trained layout needs only the quick pass. Broad search stores
        // no RGB history, then verifies a bounded shortlist with the existing guard.
        val best=CounterNet(context.assets).use { model ->
            search(candidates.take(3),model,true).firstOrNull() ?: run {
                val shortlist=search(candidates.drop(3),model,false).map { it.region }
                var selected:Qualified?=null
                for(batch in shortlist.chunked(24)) {
                    checkpoint()
                    val found=search(batch,model,true).firstOrNull()
                    if(found!=null) { selected=found; break }
                }
                selected
            }
        }
        val found=requireNotNull(best) {
            "Could not find a clear, stable kill counter near your tap. Choose a visible count, or enter the number shown and retry."
        }
        requireSource(source)
        return V1CalibratedHud(layout,found.region,found.rows.map { Base64.getEncoder().encodeToString(it) },found.count)
    }

    /** Locate the full name using native samples in the calibrated HUD strip.
     * Require three stable matching samples and an explicit user confirmation. */
    fun calibrateName(source:V1Source,pair:V1CalibratedPair,slot:V1HudPlacement,
        rough:HudRegion,timeUs:Long,fixedRegion:HudRegion?=null):V1PovSelection {
        requireSource(source)
        val layout=layout(source)
        require(pair.p1.layout.compatible(layout) && timeUs in 0 until source.asset.durationUs)
        val counter=pair.placements().getValue(slot).counter
        val search=V1NameAlignment.search(layout,counter,rough)
        val start=(timeUs-450_000).coerceAtLeast(0)
        val end=minOf(source.asset.durationUs-1,start+900_000)
        var next=start
        val region=fixedRegion ?: run {
            val rows=mutableListOf<ByteArray>()
            ReplayDecoder(context,source.asset,checkpoint).decodeV1Hud(start,end) { pts,image,rotation ->
                if(pts>=next && rows.size<6) {
                    next=pts+150_000
                    rows.add(crop(source,image,rotation,search.strip,V1NameAlignment.W,V1NameAlignment.H).extract(image).copyOf())
                }
            }
            requireNotNull(V1NameAlignment.locate(search,rough,rows)) {
                "Could not locate a stable player name near your tap. Choose a clear frame and tap or roughly box your full name."
            }
        }
        data class NameFrame(val pts:Long,val rgb:ByteArray)
        val samples=mutableListOf<NameFrame>()
        next=start
        ReplayDecoder(context,source.asset,checkpoint).decodeV1Hud(start,end) { pts,image,rotation ->
            if(pts>=next && samples.size<6) {
                next=pts+150_000
                samples.add(NameFrame(pts,
                    crop(source,image,rotation,region,PovGuard.W,PovGuard.H).extract(image).copyOf()))
            }
        }
        val confirmed=samples.sortedBy { kotlin.math.abs(it.pts-timeUs) }.firstOrNull { candidate ->
            val template=runCatching { PovGuard(candidate.rgb) }.getOrNull()
            template!=null && samples.count { template.matches(it.rgb) }>=3
        } ?: throw IllegalArgumentException("Player name is not stable across nearby frames. Choose a clearer moment.")
        requireSource(source)
        return V1PovSelection(region,confirmed.pts,confirmed.rgb)
    }

    /** Check only explicitly saved, fixed regions at separated points. No screen-wide
     * HUD search, no auto-training. Ambiguous or unsupported profiles are not reused. */
    fun matchProfiles(source:V1Source,profiles:V1FixedProfiles):V1ProfileMatch {
        val layout=layout(source)
        val counters=profiles.counters.filter { it.hud.layout.compatible(layout) }
        val names=profiles.names.filter { it.layout.compatible(layout) }
        if(counters.isEmpty() && names.isEmpty()) return V1ProfileMatch(null,null)
        requireSource(source)
        val probes=counters.map { it.pair().validate() }
        val guards=names.map { V1NameConsensus(it.templates()) }
        val counterHits=IntArray(counters.size)
        val nameHits=IntArray(names.size)
        // Eight separated moments across the replay; misses prompt manual calibration.
        val duration=source.asset.durationUs
        val moments=(1..8).map { duration*it/9 }.distinct()
        CounterNet(context.assets).use { model ->
            val decoder=ReplayDecoder(context,source.asset,checkpoint)
            for(moment in moments) {
                checkpoint()
                val cHits=IntArray(counters.size)
                val nHits=IntArray(names.size)
                var next=moment
                var frames=0
                decoder.decodeV1Hud(moment,minOf(duration-1,moment+500_000)) { pts,image,rotation ->
                    if(pts>=next && frames<3) {
                        next=pts+150_000;frames++
                        for(i in counters.indices) {
                            val rgb=crop(source,image,rotation,layout.strip(counters[i].hud.counter),500,43).extract(image)
                            if(probes[i].probe(V1HudPlacement.P1,rgb)!=null) {
                                val (_,length)=model.infer(V1DualHudProbe.field(rgb,390))
                                if(model.margin(length)>=1.0) cHits[i]++
                            }
                        }
                        for(i in names.indices) {
                            val rgb=crop(source,image,rotation,names[i].region,PovGuard.W,PovGuard.H).extract(image)
                            if(guards[i].matches(rgb)) nHits[i]++
                        }
                    }
                }
                for(i in counters.indices) if(cHits[i]>=2) counterHits[i]++
                for(i in names.indices) if(nHits[i]>=2) nameHits[i]++
            }
        }
        requireSource(source)
        return V1ProfileMatch(V1CalibrationRules.uniqueMatch(counterHits)?.let { counters[it] },
            V1CalibrationRules.uniqueMatch(nameHits)?.let { names[it] })
    }

    fun scan(source: V1Source, pair: V1CalibratedPair,
        selections: Map<V1HudPlacement,V1PovSelection>): V1NativeCounterResult {
        requireSource(source)
        val layout=layout(source)
        require(pair.p1.layout.compatible(layout) && pair.p2.layout.compatible(layout))
        require(selections.keys==pair.placements().keys)
        val probe=pair.validate()
        val decoder=ReplayDecoder(context,source.asset,checkpoint)
        val guards=selections.mapValues { (_,selection) ->
            require(selection.timeUs<source.asset.durationUs)
            val confirmed=selection.confirmedRgb
            if(selection.templates.isNotEmpty()) V1NameConsensus(selection.templates)
            else if(confirmed!=null) V1NameConsensus(listOf(confirmed)) else {
                var guard: V1NameConsensus?=null
                decoder.decodeV1Hud(selection.timeUs,minOf(selection.timeUs+250_000,source.asset.durationUs-1)) { _,image,rotation ->
                    if(guard==null) guard=V1NameConsensus(listOf(crop(source,image,rotation,selection.region,PovGuard.W,PovGuard.H).extract(image)))
                }
                requireNotNull(guard) { "Select a readable player name for both placements" }
            }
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
            val decision=V1DualHudProbe.Decision(strips.mapNotNull { (slot,rgb) -> probe.probe(slot,rgb) })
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
            diagnostics?.stage("Scanning counter and player name",source.asset.durationUs,"source µs")
            var next=0L
            decoder.decodeV1Hud(0,null) { pts,image,rotation ->
                val owned=ownership(image,rotation)
                coverage.observe(pts,owned.isNotEmpty())
                if(owned.isEmpty()) barriers+=V1CounterRead(pts,V1ReadStatus.POV_REJECTED)
                var observed:V1CounterRead?=null
                if(pts>=next) {
                    while(next<=pts) next+=500_000
                    val value=read(pts,image,rotation,owned,model)
                    coarse+=value
                    observed=value
                }
                diagnostics?.frame(pts,source.asset.durationUs,owned.isNotEmpty(),observed)
            }
            val windows=V1CounterEvidence.adaptiveWindows(coarse,decoder.durationUs)
            // One sequential dense pass; avoids repeating decoder startup for each window.
            if(windows.isNotEmpty()) {
                val start=windows.first().first
                val total=(windows.last().last-start).coerceAtLeast(1)
                diagnostics?.stage("Dense kill verification",total,"source µs")
                var index=0
                decoder.decodeV1Hud(start,windows.last().last) { pts,image,rotation ->
                    while(index<windows.size && pts>windows[index].last) index++
                    var observed:V1CounterRead?=null
                    var owned:Boolean?=null
                    if(index<windows.size && pts in windows[index]) {
                        val owners=ownership(image,rotation)
                        owned=owners.isNotEmpty()
                        val value=read(pts,image,rotation,owners,model)
                        dense+=value
                        observed=value
                    }
                    diagnostics?.frame((pts-start).coerceAtLeast(0),total,owned,observed)
                }
            }
        }
        diagnostics?.stage("Reconciling candidate events")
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
        return V1NativeCounterResult(source.contentSha256,coarse,dense,owned,transitions,unresolved).also {
            diagnostics?.scanComplete(it)
        }
    }
}
