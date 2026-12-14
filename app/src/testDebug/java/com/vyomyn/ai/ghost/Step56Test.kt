package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.api.CounterObservation
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** External, SHA-pinned Step 56 files. No gameplay or expected data bundled with the app. */
class Step56Test {
    private val folder = File("src/androidTest/assets/step56")
    @Before fun staged() = assumeTrue("Run tools/stage_ghost_fixtures.py first", folder.isDirectory)
    private fun read(name: String) = Json.parseToJsonElement(File(folder, name).readText())
    private fun JsonObject.field(name: String) = getValue(name).jsonPrimitive

    @Test fun crops() {
        val pixels = CounterPixels()
        val rgb = ByteArray(RGB_SIZE)
        val buffer = ByteBuffer.allocate(RGB_SIZE * 4).order(ByteOrder.LITTLE_ENDIAN)
        val rows = File(folder, "fixture.jsonl").readLines()
        assertEquals(819, rows.size)
        var visible = 0
        var deviation = 0f
        val output = System.getenv("GHOST_NORMALIZED")?.let { File(it).outputStream().buffered() }
        output.use {
            DataInputStream(File(folder, "fixture.rgb").inputStream().buffered()).use { stream ->
                rows.forEachIndexed { index, line ->
                    stream.readFully(rgb)
                    val row = Json.parseToJsonElement(line).jsonObject
                    assertEquals(index, row.field("index").int)
                    val ratio = pixels.ratio(rgb)
                    deviation = maxOf(deviation, abs(ratio - row.field("ratio").float))
                    assertEquals("HUD $index", row.field("hud_present").boolean, ratio > HUD_THRESHOLD)
                    if (ratio > HUD_THRESHOLD) visible++
                    pixels.normalize(rgb, buffer)
                    output?.write(buffer.array())
                    val heads = row.getValue("oracle_logits").jsonObject.mapValues { (_, v) ->
                        arrayOf(v.jsonArray.map { it.jsonPrimitive.float }.toFloatArray())
                    }
                    assertEquals(row.field("oracle_decoded").int, CounterNet.decode(heads).first)
                }
                assertEquals(-1, stream.read())
            }
        }
        println("HUD max ratio error $deviation")
        assertTrue(deviation < .001f)
        assertEquals(754, visible)
    }

    @Test fun recording8TemporalReplay() {
        val scan = read("scan.json").jsonObject
        val pts = File(folder, "presentation.csv").readLines().drop(1)
            .map { it.substringBefore(',').toLong() * 1_000_000 / 90_000 }.toLongArray()
        assertEquals(scan.field("frames").int, pts.size)
        val duration = scan.field("end_exclusive_tick").long
        fun rows(name: String) = scan.getValue(name).jsonArray.map {
            val r = it.jsonObject
            val frame = r.field("frame").int
            val tick = ticks(pts[frame])
            assertTrue(abs(tick - r.field("tick").long) <= 6)
            CounterObservation(frame, pts[frame], tick, r.field("ratio").float, r.field("raw").intOrNull,
                r.field("layout_index").intOrNull, window = r.field("window").intOrNull)
        }
        val baseline = correct(rows("observations"))
        assertEquals(813, baseline.size)
        assertEquals(798, baseline.count { it.raw != null })
        assertEquals(scan.getValue("observations").jsonArray.map { it.jsonObject.field("corrected").intOrNull },
            baseline.map { it.corrected })
        val source = scan.field("source_sha256").content
        val timeline = CounterTimeline(source, pts, duration / 6)
        val base = timeline.baseline(baseline)
        assertEquals(39, base.size)
        val windows = windows(baseline, duration)
        val dense = rows("dense")
        assertEquals(186, dense.size)
        val (events, issues) = timeline.recover(base, windows, dense)
        assertTrue(issues.isEmpty())
        assertEquals(40, events.size)
        val registry = read("registry.json").jsonArray
        assertEquals(40, registry.size)
        events.forEachIndexed { i, event ->
            val r = scan.getValue("transitions").jsonArray[i].jsonObject
            assertEquals(r.field("before").int, event.before)
            assertEquals(r.field("after").int, event.after)
            assertEquals(r.field("status").content, event.status)
            assertTrue(abs(event.previousReadTick - r.field("previous").long) <= 6)
            assertTrue(abs(event.firstChangedTick - r.field("changed").long) <= 6)
            val obligation = registry[i].jsonObject
            assertTrue(abs(event.firstChangedTick - obligation.field("first_changed_tick").long) <= 3006)
            assertTrue(abs(event.previousReadTick - obligation.field("previous_read_tick").long) <= 3006)
            assertEquals(obligation.field("review_required").boolean, event.reviewRequired)
        }
        assertEquals("R8-C40", registry.last().jsonObject.field("event_id").content)
        assertTrue(events.last().reviewRequired)
        assertEquals(15, events.last().supportFrames)
        assertTrue(abs(events.last().lastSupportTick!! - registry.last().jsonObject.field("last_support_tick").long) <= 6)
    }

    @Test fun guards() {
        val life = read("lifeguard_test_vectors.json").jsonArray
        assertEquals(240, life.size)
        for (element in life) {
            val row = element.jsonObject
            val f = row.getValue("features").jsonObject
            val actual = if (row.field("model").content == "original_tree")
                AdvisoryGuards.original(f.field("bright_fraction_220").float)
            else AdvisoryGuards.shape(f.field("curve_support_30").float)
            assertEquals(row.field("expected_prediction").int, actual)
        }
        val temporal = read("lifeguard_temporal_test_vectors.json").jsonArray.map { it.jsonObject }
        assertEquals(1630, temporal.size)
        val states = AdvisoryGuards.life(temporal.map {
            AdvisoryGuards.Sample((it.field("timestamp_seconds").double * 6_000_000).roundToLong(),
                it.field("hud_ratio").double, it.field("bright_fraction_220").float, it.field("curve_support_30").float)
        })
        temporal.forEachIndexed { i, row ->
            assertEquals("raw $i", row.field("expected_raw_state").content, states.first[i])
            assertEquals("confirmed $i", row.field("expected_confirmed_state").content, states.second[i])
        }
        val damage = read("damageguard_test_vectors.json").jsonArray
        assertEquals(240, damage.size)
        for (element in damage) {
            val f = element.jsonObject.getValue("features").jsonObject
            val expected = element.jsonObject.getValue("expected_context_outputs").jsonObject
            for (state in listOf("alive", "dead", "unknown")) {
                assertEquals(expected.field(state).content, AdvisoryGuards.damage(f.field("longest_arc_degrees").int,
                    f.field("isolated_arc_degrees").int, state))
            }
        }
    }
}
