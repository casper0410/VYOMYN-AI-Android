package com.vyomyn.ai.ghost.v1

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.net.Uri
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.*
import com.vyomyn.ai.ghost.api.HudRegion
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic negative native path: no gameplay pixels or labels are invented. */
@RunWith(AndroidJUnit4::class)
class V1NativeScannerTest {
    @Test fun nativeTaggedBlankRejectsCalibrationAndLoadsFrozenModel() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val file=File(context.cacheDir,"ghost-v1-blank-hud.mp4")
        try {
            instrumentation.context.assets.open("ghost-parity/blank-hud.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val hash=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).hex()
            val asset=MediaAssetRef(uriString=Uri.fromFile(file).toString(),managedCopyPath=file.absolutePath,
                displayName="Blank synthetic",kind=MediaAssetKind.VIDEO,durationUs=1_000_000)
            val source=V1Source(asset,hash,1920,1080)
            val field=HudRegion(1700.0/1920,980.0/1080,1800.0/1920,1023.0/1080)
            val decoder=ReplayDecoder(context,asset,{})
            var last=-1L; var frames=0
            decoder.decodeV1Hud(0,null) { pts,image,rotation ->
                assertTrue(pts>last);last=pts;frames++
                val crop=ReplayCrop(image.cropRect.width(),image.cropRect.height(),rotation,field)
                assertFalse(CounterPixels().observe(crop.extract(image)).visible)
            }
            assertTrue(frames>=20)
            CounterNet(context.assets).use { model ->
                val read=model.read(ByteArray(CounterNetV3Contract.RGB_BYTES))
                assertTrue(read.value in 0..99)
            }
            val failure=runCatching { V1NativeHudScanner(context,{}).calibrate(source,field,500_000) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("clear, stable kill counter"))
            assertTrue(runCatching { V1HudLayout(1280,720) }.isFailure)
        } finally { file.delete() }
    }
}
