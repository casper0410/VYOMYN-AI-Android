package com.vyomyn.ai.ghost.v1

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class V1NativeMusicTest {
    @Test fun offlinePeriodicMusicAnalyzesAndFits() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"ghost-v1-music-test")
        dir.deleteRecursively();check(dir.mkdirs())
        try {
            val original=24*48000L
            val source=File(dir,"song.f32")
            V1FloatPcm(source,true).use { pcm ->
                val block=FloatArray(8192*2)
                while(pcm.frames<original) {
                    val start=pcm.frames
                    val n=minOf(8192L,original-start).toInt()
                    for(i in 0 until n) {
                        val p=start+i
                        val local=(p%24000)/48000.0
                        val t=p/48000.0
                        val envelope=.15+.85*exp(-local*28)
                        val v=(envelope*(.22*sin(2*PI*440*t)+.09*sin(2*PI*660*t))).toFloat()
                        block[i*2]=v;block[i*2+1]=v
                    }
                    pcm.write(start,n,block)
                }
            }
            val analysis=requireNotNull(V1MusicFrontend.analyze(source))
            assertEquals(120.0,analysis.bpm,5.0)
            assertTrue(analysis.features.beatSamples.size>=40)
            val target=original+93_600
            val fitted=File(dir,"fitted.f32")
            val choice=V1PhrasePlanner.choose(analysis.features,original,target)
            val status=V1AudioNet.fit(source,target,fitted,analysis.features)
            assertNotNull("Periodic synthetic phrase must have a compatible insertion",choice)
            assertEquals(V1MusicStatus.COMPATIBLE_EXTENSION,status)
            V1FloatPcm(source).use { input -> V1FloatPcm(fitted).use { output ->
                assertEquals(target,output.frames)
                val first=FloatArray(8192*2);val second=FloatArray(8192*2)
                input.read(0,8192,first);output.read(0,8192,second)
                assertArrayEquals(first,second,0f)
                output.read(target-1,1,second);assertEquals(0f,second[0],0f)
            }}
            val aac=File(dir,"music.m4a")
            V1AudioWriter.encodeQualified(context,fitted,aac,{})
            assertTrue(V1AudioWriter.measure(context,aac,{})<=V1TruePeak.LIMIT)
            Log.i("GhostV1Music","candidate bpm=${analysis.bpm} beats=${analysis.features.beatSamples.size} status=$status samples=$target")
        } finally {dir.deleteRecursively()}
    }
}
