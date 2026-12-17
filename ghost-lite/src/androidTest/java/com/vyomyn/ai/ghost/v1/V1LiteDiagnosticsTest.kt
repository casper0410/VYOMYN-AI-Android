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
