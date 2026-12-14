package com.vyomyn.ai

import com.vyomyn.ai.ghost.beat.*
import com.vyomyn.ai.media.audio.StreamingPcm
import com.vyomyn.ai.media.export.OutputPacing
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlin.math.*

class BeatSyncTest {
    @Test fun pulseAndAbstention() {
        assertNull(BeatSync.pulse(80000,{}) { 0.0 })
        val p = requireNotNull(BeatSync.pulse(24*16000,{}) {
            val k = it % 8000 - 800
            if (k !in 0..639) 0.0 else sin(k*.4)*(.5-.5*cos(2*PI*k/639))*
                (if (it / 8000 % 4 == 0) 2.0 else 1.0)
        })
        assertEquals(120.0,p.bpm,.1)
        assertTrue(p.cues.any { it.kind == "strong" || it.kind == "drop" })
        assertTrue(p.score > .1)
        assertThrows(CancellationException::class.java) {
            BeatSync.pulse(80000,{ throw CancellationException() }) { 1.0 }
        }
    }

    @Test fun warpHasHandlesAndBoundedSlope() {
        val cues = List(24) { BeatSync.Cue(.24+it*.5,if (it == 10) "drop" else "beat",1.0,1) }
        val targets = listOf(BeatSync.Target(30000000,true),BeatSync.Target(41700000,false))
        assertNull(BeatSync.plan(cues,targets,9.0,9.05,{}))
        val w = requireNotNull(BeatSync.plan(cues,targets,9.0,12.0,{}))
        assertEquals(19,w.ticks.size)
        for (i in 1..18) assertTrue(abs(w.ticks[i]-w.ticks[i-1]-3000000) <= 84001)
        assertEquals(5.24,w.sourceFrame(240000)/48000.0,.08)
        assertEquals(30000000L,targets.first().tick)
    }

    @Test fun noLevelInversionAndLinkedStereoCeiling() {
        var prev = 0f
        for (i in 0..20000) {
            val next = StreamingPcm.limit(i/10000f)
            assertTrue(next in prev..1f)
            prev = next
        }
        var n = 0
        val limiter = GhostMix.Limiter { l,r ->
            assertTrue(abs(l) <= .80001f)
            assertEquals(l*-.5f,r,.00001f)
            if (n == 1500) assertEquals(.80f,l,.00001f)
            n++
        }
        repeat(4000) { val x = if (it == 1500) 5.0 else .2; limiter.push(x,-.5*x) }
        repeat(1440) { limiter.push(0.0,0.0) }
        assertEquals(4000,n)
    }

    @Test fun samePreviewAndExportPcmAcrossPageBoundaries() {
        val dir = Files.createTempDirectory("ghost-stereo").toFile()
        try {
            val file = File(dir,"bus")
            val n = 48000
            val buf = ByteBuffer.allocate(n*8).order(ByteOrder.LITTLE_ENDIAN)
            repeat(n) {
                val x = sin(it*.3).toFloat()
                buf.putFloat(x).putFloat(-x*.5f)
            }
            file.writeBytes(buf.array())
            val song = File(dir,"song")
            StereoBus(file,n).use {
                Wsola().write(it,song,24000,BeatSync.Warp(longArrayOf(12000,3012000)),{})
            }
            assertEquals(24000L*8,song.length())
            fun render(name: String): ByteArray {
                val wav = File(dir,name)
                StereoBus(song,24000).use { bus ->
                    StreamingPcm.render(wav,500000) { mix ->
                        GhostMix.render(bus,bus,24000,listOf(BeatSync.Target(1500000,true)),{},mix::append)
                    }
                }
                return wav.readBytes()
            }
            val preview = render("preview.wav")
            assertArrayEquals(preview,render("export.wav"))
            assertEquals(44+24000*4,preview.size)
            val pcm = ByteBuffer.wrap(preview).order(ByteOrder.LITTLE_ENDIAN)
            var peak = 0
            repeat(24000) {
                val l = pcm.getShort(44+4*it).toInt()
                val r = pcm.getShort(46+4*it).toInt()
                assertTrue(abs(l+2*r) <= 2)
                peak = max(peak,abs(l))
            }
            assertTrue(peak in 100..26215)
        } finally { dir.deleteRecursively() }
    }

    @Test fun tracedMusicCueMatchesItsSampleInTheArrangedPcm() {
        val dir = Files.createTempDirectory("ghost-cue").toFile()
        try {
            val raw = File(dir, "original")
            val out = File(dir, "arranged")
            val frames = 48000
            val sourcePeak = 5400
            val song = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frames) { i ->
                val value = if (i == sourcePeak) 1f else 0f
                song.putFloat(value).putFloat(value)
            }
            raw.writeBytes(song.array())
            val warp = BeatSync.Warp(longArrayOf(600_000, 3_600_000))
            val cue = BeatSync.Cue(sourcePeak / 48000.0, "beat", 1.0, 1)
            val wsola = Wsola()
            val mapped = StereoBus(raw, frames).use {
                val offsets = wsola.offsets(it, 24000, warp) {}
                wsola.writeScheduled(it, out, 24000, offsets) {}
                wsola.mapCues(it, 24000, offsets, listOf(cue)) {}.single()
            }
            val peak = StereoBus(out, 24000).use { bus ->
                (0 until 24000).maxBy { bus.at(it, 0) }
            }
            assertEquals(600, peak)
            assertEquals(peak / 48000.0, mapped.sec, 1e-9)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun decodedMeterCountsPcmAndFloatRails() {
        val meter = com.vyomyn.ai.media.audio.VyomynMultiTrackAudioMixer.Peak()
        meter.accept(ByteBuffer.allocate(4).putShort(-32768).putShort(16384).apply { flip() },false)
        meter.accept(ByteBuffer.allocate(8).putFloat(.25f).putFloat(1f).apply { flip() },true)
        assertTrue(meter.summary().contains("2 full-scale samples"))
        assertThrows(IllegalArgumentException::class.java) {
            meter.accept(ByteBuffer.allocate(8).putFloat(Float.NaN).putFloat(0f).apply { flip() },true)
        }
    }

    @Test fun presentationCadenceAndSync() {
        fun track(n: Int, hz: Int, skip: IntRange = IntRange.EMPTY) = OutputPacing().apply {
            repeat(n) { if (it !in skip) accept(it*1000000L/hz) }
        }
        assertEquals(60.0,track(600,60).verify(60,track(470,47),10000000),.01)
        assertThrows(IllegalArgumentException::class.java) { track(300,30).verify(60,null,10000000) }
        assertThrows(IllegalArgumentException::class.java) { track(600,60).verify(60,track(470,47,220..229),10000000) }
        assertThrows(IllegalArgumentException::class.java) { track(600,60,311..321).verify(60,null,10000000) }
        assertThrows(IllegalArgumentException::class.java) { track(600,60).verify(60,track(450,47),10000000) }
    }
}
