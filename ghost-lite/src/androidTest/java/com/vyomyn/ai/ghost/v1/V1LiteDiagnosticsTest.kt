package com.vyomyn.ai.ghost.v1

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.*
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.lite.GhostLiteActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class V1LiteDiagnosticsTest {
    @Test fun opensDirectDiagnosticActivity() {
        ActivityScenario.launch(GhostLiteActivity::class.java).use { scenario ->
            scenario.onActivity { assertFalse(it.isFinishing) }
        }
    }
    @Test fun explicitPlacementsStayIsolatedAndScaleOnlyAtSameAspect() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val p1=V1FixedHudStore(context,V1HudPlacement.P1)
        val p2=V1FixedHudStore(context,V1HudPlacement.P2)
        // Fresh emulator app; no implicit legacy assignment.
        val layout=V1HudLayout(1920,1080)
        assertNull(p1.selected(layout).counter)
        assertNull(p2.selected(layout).counter)
        val nameRegion=HudRegion(.3,.2,.45,.24)
        // A data-only identity template with nonzero blue-channel contrast.
        val rgb=ByteArray(PovGuard.W*PovGuard.H*3) { i ->
            if(i%3==2 && (i/3)%PovGuard.W in 20..140 && (i/3/PovGuard.W)%4==0) 255.toByte() else 0
        }
        val refs=List(3){java.util.Base64.getEncoder().encodeToString(rgb)}
        val name=V1NameProfile(layout=layout,region=nameRegion,references=refs,times=listOf(0L,2_000_000L,4_000_000L))
        p1.add(name)
        assertEquals(name.id,p1.selected(V1HudLayout(3840,2160)).name?.id)
        assertNull(p2.selected(layout).name)
        assertNull(p1.selected(V1HudLayout(2400,1080)).name)
        val hud=V1CalibratedHud(layout,HudRegion(.88,.9,.935,.9399),emptyList())
        assertEquals(setOf(V1HudPlacement.P2),V1CalibratedPair(p1=hud,p2=hud,singlePlacement=true,singleSlot=V1HudPlacement.P2).placements().keys)
    }
    @Test fun failedRunPreservesActualReadAndProgressEvidence() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val journal=V1DiagnosticJournal(context)
        val layout=V1HudLayout(1920,1080)
        val hud=V1CalibratedHud(layout,HudRegion(.88,.9,.935,.9399),emptyList())
        val pair=V1CalibratedPair(p1=hud,p2=hud,singlePlacement=true)
        val source=V1Source(MediaAssetRef(uriString=Uri.parse("file:///synthetic").toString(),
            displayName="Synthetic diagnostic",kind=MediaAssetKind.VIDEO,durationUs=10_000_000),
            "0".repeat(64),1920,1080)
        journal.begin(source,pair,emptyMap(),"synthetic failure test")
        journal.stage("scan",10_000_000,"source µs")
        journal.frame(5_000_000,10_000_000,true,V1CounterRead(5_000_000,V1ReadStatus.ACCEPTED,V1HudPlacement.P1,8,1.5))
        journal.finish("failed","synthetic failure")
        val report=JSONObject(requireNotNull(V1DiagnosticJournal(context).latestReport()))
        assertEquals("failed",report.getString("state"))
        assertEquals(5_000_000L,report.getLong("completed"))
        assertEquals(1L,report.getLong("decodedFrames"))
        assertEquals(8,report.getInt("lastRawCount"))
        assertEquals(1L,report.getJSONObject("reads").getLong("ACCEPTED"))
        assertTrue(report.getJSONArray("events").toString().contains("synthetic failure"))
        assertEquals(8,report.getJSONArray("recentReads").getJSONObject(0).getInt("count"))
        val read=V1CounterRead(5_000_000,V1ReadStatus.ACCEPTED,V1HudPlacement.P1,8,1.5)
        val cache=V1CompletedScanCache(context)
        cache.write(source,pair,emptyMap(),V1NativeCounterResult(source.contentSha256,listOf(read),emptyList(),emptyList(),emptyList(),emptyList()))
        assertEquals(read,cache.read(source,pair,emptyMap())!!.coarse.single())
        assertNull(cache.read(source.copy(contentSha256="1".repeat(64)),pair,emptyMap()))
    }
}
