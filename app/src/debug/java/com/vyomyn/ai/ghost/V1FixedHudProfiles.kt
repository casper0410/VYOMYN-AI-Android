package com.vyomyn.ai.ghost

import android.content.Context
import android.util.AtomicFile
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.v1.*
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Local, independent, append-only profiles. Old dual-placement files are not
 * deleted or silently promoted: they lack three confirmed distinct samples. */
@Serializable
internal data class V1CounterProfile(val id:String=UUID.randomUUID().toString(),
    val hud:V1CalibratedHud,val counts:List<Int>,val times:List<Long>) {
    init { require(V1CalibrationRules.complete(times,counts) && hud.references.size==3) }
    fun pair()=V1CalibratedPair(p1=hud,p2=hud,singlePlacement=true)
}

@Serializable
internal data class V1NameProfile(val id:String=UUID.randomUUID().toString(),
    val layout:V1HudLayout,val region:HudRegion,val references:List<String>,val times:List<Long>) {
    init { require(V1CalibrationRules.complete(times) && references.size==3) }
    fun templates()=references.map {
        Base64.getDecoder().decode(it).also { rgb -> require(rgb.size==PovGuard.W*PovGuard.H*3) }
    }
    fun selection()=V1PovSelection(region,0,templates().first(),templates())
}

@Serializable
internal data class V1FixedProfiles(val counters:List<V1CounterProfile> = emptyList(),
    val names:List<V1NameProfile> = emptyList())

internal class V1FixedHudStore(context:Context) {
    private val file=AtomicFile(File(context.filesDir,"ghost-v1-fixed-profiles-v2.json"))
    @Synchronized fun read():V1FixedProfiles {
        if(!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists()) return V1FixedProfiles()
        val bytes=file.openRead().use { it.readNBytes(32_000_001) }
        require(bytes.size<=32_000_000) { "Calibration storage exceeds the supported size" }
        return Json.decodeFromString<V1FixedProfiles>(bytes.decodeToString())
    }
    @Synchronized private fun save(profiles:V1FixedProfiles) {
        val bytes=Json.encodeToString(V1FixedProfiles.serializer(),profiles).encodeToByteArray()
        require(bytes.size<=32_000_000) { "Calibration storage is full; existing profiles are preserved." }
        val stream=file.startWrite()
        try { stream.write(bytes);file.finishWrite(stream) }
        catch(t:Throwable) { file.failWrite(stream);throw t }
    }
    @Synchronized fun add(counter:V1CounterProfile) {
        counter.pair().validate()
        val old=read()
        save(old.copy(counters=old.counters+counter))
    }
    @Synchronized fun add(name:V1NameProfile) {
        val rows=name.templates()
        require(rows.all { a -> rows.all { b -> PovGuard(a).matches(b) } }) { "The name samples do not match the same player." }
        val old=read()
        save(old.copy(names=old.names+name))
    }
}

internal class V1NameConsensus(rows:List<ByteArray>) {
    private val guards=rows.map { PovGuard(it) }
    init { require(guards.isNotEmpty()) }
    fun matches(rgb:ByteArray)=guards.count { it.matches(rgb) }>=if(guards.size==1) 1 else 2
}
internal data class V1ProfileMatch(val counter:V1CounterProfile?,val name:V1NameProfile?)
