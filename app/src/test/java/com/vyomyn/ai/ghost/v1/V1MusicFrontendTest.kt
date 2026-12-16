package com.vyomyn.ai.ghost.v1

import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V1MusicFrontendTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun pinnedLibrosa011SpectralRows() {
        val s=V1MusicFrontend.spectral(44100){i->
            val t=i/22050.0
            (.3*sin(2*PI*440*t)+.11*sin(2*PI*659.255*t))*(if(t>=.5)1.0 else .25)
        }
        assertEquals(87,s.frames.size)
        val rows=javaClass.getResourceAsStream("/ghost-v1/music-spectral-librosa011.csv")!!.bufferedReader().use{it.readLines()}
        for(line in rows.drop(1)) {
            val parts=line.split(',');val i=parts[0].toInt();val expected=parts.drop(1).map{it.toDouble()}
            val frame=s.frames[i]
            assertEquals("rms $i",expected[0],frame.rms,1e-7)
            assertEquals("onset $i",expected[1],s.onset[i],.0002)
            for(c in 0..11) {
                assertEquals("chroma $i/$c",expected[c+2],frame.chroma[c],.00002)
                assertEquals("mfcc $i/$c",expected[c+14],frame.mfcc[c],.002)
            }
        }
    }
    @Test fun periodicOnsetAndSilence() {
        val on=DoubleArray(1000)
        for(i in 0 until 45) {
            val p=(8+i*22050.0/512/2).roundToInt()
            if(p in on.indices)on[p]=1.0
        }
        val (bpm,beats)=requireNotNull(V1MusicFrontend.beats(on))
        assertEquals(120.0,bpm,4.0)
        val expected=on.indices.filter{on[it]>0}
        assertTrue(expected.count{p->beats.any{abs(it-p)<=2}}>=expected.size-2)
        assertNull(V1MusicFrontend.beats(DoubleArray(1000)))
    }
    @Test fun fileBackedSilentMusicHasNoInventedBeatOrExtension() {
        val input=File(folder.root,"silent.f32")
        V1FloatPcm(input,true).use{p->
            val block=FloatArray(8192*2)
            var remaining=48000*5
            while(remaining>0){val n=minOf(8192,remaining);p.write(p.frames,n,block);remaining-=n}
        }
        assertNull(V1MusicFrontend.analyze(input))
        val fitted=File(folder.root,"fitted.f32")
        assertEquals(V1MusicStatus.NATURAL_END_FALLBACK,V1AudioNet.fit(input,6*48000L,fitted,null))
        V1FloatPcm(fitted).use{assertEquals(6*48000L,it.frames)}
    }
}
