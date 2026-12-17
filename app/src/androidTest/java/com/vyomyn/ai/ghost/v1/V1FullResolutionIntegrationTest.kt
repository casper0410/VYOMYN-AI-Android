package com.vyomyn.ai.ghost.v1

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.V1NativeMotion
import com.vyomyn.ai.ghost.api.PovRange
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Full-resolution offline combined execution with actual decoded LK evidence.
 * Independent synthetic anchors exercise preservation; they do not certify CounterNet.
 */
@RunWith(AndroidJUnit4::class)
class V1FullResolutionIntegrationTest {
    @Test fun actualNativeMotionAndFullResolutionMux() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val work=File(context.cacheDir,"ghost-v1-full-resolution")
        work.deleteRecursively()
        check(work.mkdirs())
        val input=File(work,"source.mp4")
        instrumentation.context.assets.open("ghost-parity/motion-1080.mp4").use { from ->
            input.outputStream().use { from.copyTo(it) }
        }
        val digest=MessageDigest.getInstance("SHA-256")
        input.inputStream().use { from ->
            val buf=ByteArray(128*1024)
            while(true){ val n=from.read(buf);if(n<0)break;digest.update(buf,0,n) }
        }
        val hash=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        val extractor=MediaExtractor()
        val samples=mutableListOf<Long>()
        val duration:Long
        try {
            extractor.setDataSource(input.absolutePath)
            val track=(0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
            }
            val format=extractor.getTrackFormat(track)
            assertEquals(1920,format.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(1080,format.getInteger(MediaFormat.KEY_HEIGHT))
            duration=format.getLong(MediaFormat.KEY_DURATION)
            extractor.selectTrack(track)
            while(extractor.sampleTrackIndex>=0){samples+=extractor.sampleTime;extractor.advance()}
        } finally {extractor.release()}
        val pts=samples.sorted().toLongArray()
        assertEquals(300,pts.size)
        val asset=MediaAssetRef(uriString=Uri.fromFile(input).toString(),managedCopyPath=input.absolutePath,
            displayName="1080p moving texture",kind=MediaAssetKind.VIDEO,durationUs=duration,hasAudio=true)
        val source=V1Source(asset,hash,1920,1080)
        fun nearest(us:Long)=pts.minBy{abs(it-us)}
        val anchors=listOf(V1KillAnchor("synthetic-a",nearest(1_300_000)*6),
            V1KillAnchor("synthetic-b",nearest(4_000_000)*6))
        val owned=listOf(PovRange(pts.first()*6,nearest(2_000_000)*6),
            PovRange(nearest(2_600_000)*6,pts.last()*6))
        val history=CreativeHistoryStore({File(work,"history")})
        for(i in 1L..3L)assertTrue(history.append(CreativeHistoryEntry(
            "previous-$i","full-res",i,"full-res/1","previous-$i",CreativeLane.ESTABLISHED,i)))
        val operation=V1CreativeRenderScheduler.Operation("full-res-4","full-res",4,"full-res/1",4)
        val target=File(work,"full-resolution.mp4")
        var tracks=0
        var groups=0
        val result=V1CombinedQualification.render(context,source,pts,anchors,owned,V1MatchMode.SND,
            emptyList(),null,operation,history,work,target,{},motionProvider={plan,schedule,protected->
                val rows=V1NativeMotion.collect(context,source,plan,schedule,protected,{})
                tracks=rows.size
                groups=rows.map{it.group}.toSet().size
                assertTrue("Need actual native motion evidence, got $tracks",tracks>=18)
                assertEquals(2,groups)
                assertTrue("Known horizontal motion must dominate",
                    rows.count{abs(it.dx)>=1.5 && abs(it.dy)<1.0} >= tracks*3/4)
                rows
            },emulatorEncoderProbe=true){_,_->}
        assertEquals(result.frames*800,result.audioFrames)
        assertTrue(result.fadeApplied)
        assertEquals(CreativeLane.VARIATION,result.outcome.entry.lane)
        assertTrue(result.outcome.changedFrames!!>=18)
        assertTrue(result.truePeak<=V1TruePeak.LIMIT)
        assertEquals(result.outcome.entry,history.findOperation(operation.operationId))
        assertTrue(target.length()>0)
        assertFalse(File(work,"combined-staging.mp4").exists())
        assertFalse(File(work,"combined-video.mp4").exists())
        File(work,"full-resolution.csv").writeText("frames,samples,tracks,groups,lane,changed,peak,fade\n"+
            "${result.frames},${result.audioFrames},$tracks,$groups,${result.outcome.entry.lane},${result.outcome.changedFrames},${result.truePeak},${result.fadeApplied}\n")
    }
}
