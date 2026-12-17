package com.vyomyn.ai.ghost

import android.content.Context
import android.util.AtomicFile
import com.vyomyn.ai.BuildConfig
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.v1.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
private data class ScanRange(val from:Long,val to:Long)
@Serializable
private data class ScanSnapshot(val key:String,val sourceSha256:String,
    val coarse:List<V1CounterRead>,val dense:List<V1CounterRead>,
    val owned:List<PovRange>,val transitions:List<V1CounterTransition>,val unresolved:List<ScanRange>)

/** One completed scan, bound to build, source bytes and exact counter/name
 * templates. A cache miss or corrupt file causes a fresh scan, never false evidence. */
internal class V1CompletedScanCache(context:Context) {
    private val atomic=AtomicFile(File(context.filesDir,"ghost-v1-completed-scan.json"))
    private fun key(source:V1Source,pair:V1CalibratedPair,names:Map<V1HudPlacement,V1PovSelection>):String {
        val hash=MessageDigest.getInstance("SHA-256")
        fun part(value:String) { val b=value.encodeToByteArray();hash.update(b.size.toString().encodeToByteArray());hash.update(0.toByte());hash.update(b) }
        part("ghost.v1.scan-cache/1");part(BuildConfig.DIAGNOSTIC_BUILD_SHA)
        part(source.contentSha256);part("${source.displayWidth}x${source.displayHeight}:${source.asset.durationUs}")
        part(Json.encodeToString(V1CalibratedPair.serializer(),pair))
        for((slot,name) in names.toSortedMap()) {
            part(slot.name);part(name.region.toString())
            if(name.templates.isNotEmpty()) name.templates.forEach { part(it.hex()) }
            else if(name.confirmedRgb!=null)part(name.confirmedRgb.hex())
            else part(name.timeUs.toString())
        }
        return hash.digest().hex()
    }
    fun read(source:V1Source,pair:V1CalibratedPair,names:Map<V1HudPlacement,V1PovSelection>):V1NativeCounterResult? =
        runCatching {
            val bytes=atomic.openRead().use { it.readNBytes(64_000_001) }
            require(bytes.size<=64_000_000)
            val s=Json.decodeFromString<ScanSnapshot>(bytes.decodeToString())
            if(s.key!=key(source,pair,names) || s.sourceSha256!=source.contentSha256) null
            else V1NativeCounterResult(s.sourceSha256,s.coarse,s.dense,s.owned,s.transitions,s.unresolved.map { it.from..it.to })
        }.getOrNull()
    fun write(source:V1Source,pair:V1CalibratedPair,names:Map<V1HudPlacement,V1PovSelection>,scan:V1NativeCounterResult) {
        require(scan.sourceSha256==source.contentSha256)
        val snapshot=ScanSnapshot(key(source,pair,names),scan.sourceSha256,scan.coarse,scan.dense,scan.owned,scan.transitions,
            scan.unresolved.map { ScanRange(it.first,it.last) })
        val bytes=Json.encodeToString(ScanSnapshot.serializer(),snapshot).encodeToByteArray()
        require(bytes.size<=64_000_000) { "Completed scan exceeds the supported cache size" }
        val stream=atomic.startWrite()
        try { stream.write(bytes);atomic.finishWrite(stream) }
        catch(t:Throwable) { atomic.failWrite(stream);throw t }
    }
}
