package com.vyomyn.ai.ghost

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vyomyn.ai.VyomynApplication
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.REPLAY_COUNTER_FIELD
import com.vyomyn.ai.ghost.api.ReplayHudProfile
import com.vyomyn.ai.ghost.api.ownedAt
import com.vyomyn.ai.ghost.edit.ScanReview
import java.io.DataInputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as VyomynApplication
    private fun asset(name: String) = instrumentation.context.assets.open("step56/$name")
    private fun text(name: String) = asset(name).bufferedReader().use { it.readText() }

    @Test fun nativeFixtureParity() {
        val rgb = ByteArray(RGB_SIZE)
        val hud = CounterPixels()
        var maxError = 0.0
        var heads = 0
        var visible = 0
        val rows = text("fixture.jsonl").lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(819, rows.size)
        CounterNet(app.assets).use { model ->
            DataInputStream(asset("fixture.rgb").buffered()).use { input ->
                rows.forEachIndexed { i, line ->
                    input.readFully(rgb)
                    val reference = JSONObject(line)
                    assertEquals(i, reference.getInt("index"))
                    val ratio = hud.ratio(rgb)
                    assertEquals(reference.getDouble("ratio"), ratio.toDouble(), .001)
                    val present = ratio > HUD_THRESHOLD
                    assertEquals("HUD $i", reference.getBoolean("hud_present"), present)
                    if (present) visible++
                    // All heads are evaluated even for hidden rows, for qualification only.
                    val result = model.infer(rgb)
                    assertEquals("counter $i", reference.getInt("oracle_decoded"), result.first)
                    for ((name, output) in model.logits) {
                        val expected = reference.getJSONObject("oracle_logits").getJSONArray(name)
                        val actual = output.single()
                        assertEquals(expected.length(), actual.size)
                        assertEquals("$name $i", actual.indices.maxBy { expected.getDouble(it) },
                            actual.indices.maxBy { actual[it] })
                        for (j in actual.indices) {
                            val error = abs(actual[j] - expected.getDouble(j))
                            assertTrue("row $i $name[$j] deviation $error", error < 0.0001)
                            maxError = maxOf(error, maxError)
                        }
                        heads++
                    }
                }
                assertEquals(-1, input.read())
            }
        }
        assertEquals(754, visible)
        assertEquals(3276, heads)
        Log.i("GhostParity", "819 crops, $visible visible, $heads heads, maximum absolute error $maxError")
    }

    /** Run explicitly with the private original Hardpoint replay staged in app-specific storage. */
    @Test fun calibratedHardpointAutomaticAcceptance() = runBlocking {
        val scan = calibratedScan("sniper_hp_1.mp4", ReplayHudProfile(1, REPLAY_COUNTER_FIELD))
        assertNull(scan.ownedPovRanges)
        val ready = ScanReview.inspect(scan).ready
        assertTrue("Expected automatic HP highlights", ready.isNotEmpty())
        assertTrue(ready.all { it.after == it.before + 1 && it.lastSupportTick != null })
        assertEquals(ready.size, ready.map { it.after }.distinct().size)
        Log.i("GhostParity", "Calibrated HP supported=${ready.size}, issues=${scan.issues.size}")
    }

    /** Run explicitly with the private original SnD replay staged in app-specific storage. */
    @Test fun calibratedSearchAndDestroyAutomaticAcceptance() = runBlocking {
        val nameField = HudRegion(1936.0 / 2400, 989.0 / 1080, 2166.0 / 2400, 1020.0 / 1080)
        val scan = calibratedScan("snd_snipinng.mp4",
            ReplayHudProfile(1, REPLAY_COUNTER_FIELD, nameField, 40_000_000L))
        val owned = checkNotNull(scan.ownedPovRanges)
        val ready = ScanReview.inspect(scan).ready
        assertTrue("Expected automatic SnD highlights", ready.isNotEmpty())
        assertNull("Teammate kill at 171.160 s must be outside owned ranges", owned.ownedAt(ticks(171_160_000L)))
        assertTrue(ready.all { candidate ->
            owned.ownedAt(candidate.protectStartTick)?.let { candidate.protectEndExclusiveTick <= it.endExclusive } == true
        })
        assertEquals(ready.size, ready.map { it.after }.distinct().size)
        Log.i("GhostParity", "Calibrated SnD supported=${ready.size}, owned ranges=${owned.size}, issues=${scan.issues.size}")
    }

    private suspend fun calibratedScan(name: String, profile: ReplayHudProfile): ReplayEvidence {
        val source = File(requireNotNull(app.getExternalFilesDir(null)), name)
        assertTrue("Stage the original $name to execute calibrated replay acceptance", source.isFile)
        val input = MediaAssetRef(uriString = source.toURI().toString(), managedCopyPath = source.absolutePath,
            displayName = source.name, kind = MediaAssetKind.VIDEO)
        val project = "qualification-" + UUID.randomUUID()
        val storage = app.container.storageManager
        try {
            val result = checkNotNull(app.container.ghostGateway.replayAnalyzer)
                .analyzeCalibrated(project, input, profile, adaptive = true) { _, _ -> }
            verifyReplay(result)
            assertEquals(1, result.qualificationVersion)
            assertFalse(storage.hasActiveProjectLease(project))
            return result
        } finally {
            storage.projectDir(project).deleteRecursively()
        }
    }

    /** Run explicitly after staging the original file via adb. */
    @Test fun recording8() = runBlocking {
        val source = File(requireNotNull(app.getExternalFilesDir(null)), "recording8.mp4")
        assertTrue("Stage original recording8.mp4 first", source.isFile)
        val input = MediaAssetRef(uriString = source.toURI().toString(), managedCopyPath = source.absolutePath,
            displayName = source.name, kind = MediaAssetKind.VIDEO)
        val gateway = app.container.ghostGateway
        val analyzer = checkNotNull(gateway.replayAnalyzer)
        val storage = app.container.storageManager
        val project = "qualification-" + UUID.randomUUID()
        val folder = storage.projectDir(project)
        try {
            try {
                analyzer.analyze(project, input, true, true) { stage, _ ->
                    if (stage == "Scanning") gateway.operationCoordinator.cancelActiveOperation()
                }
                fail("Expected cancellation")
            } catch (_: CancellationException) {
                assertFalse(storage.hasActiveProjectLease(project))
                assertFalse(gateway.operationCoordinator.isOperationActive.value)
                assertTrue(folder.listFiles()!!.isEmpty())
            }
            val result = analyzer.analyze(project, input, true, true) { _, _ -> }
            Log.i("GhostParity", result.diagnostics.toString())
            assertFalse(storage.hasActiveProjectLease(project))
            val saved = Json.decodeFromString<ReplayEvidence>(folder.listFiles()!!.single().readText())
            assertEquals(result.candidates, saved.candidates)
            val scan = JSONObject(text("scan.json"))
            assertEquals(scan.getString("source_sha256"), result.sourceSha256)
            val pts = text("presentation.csv").trim().lines().drop(1)
            assertEquals(pts.size, result.framePtsUs.size)
            pts.forEachIndexed { i, line ->
                assertTrue("PTS $i", abs(ticks(result.framePtsUs[i]) - line.substringAfter(',').toLong()) <= 6)
            }
            fun compare(name: String, actual: List<CounterObservation>) {
                val rows = scan.getJSONArray(name)
                assertEquals(rows.length(), actual.size)
                actual.forEachIndexed { i, r ->
                    val ref = rows.getJSONObject(i)
                    assertEquals("$name frame $i", ref.getInt("frame"), r.frame)
                    assertEquals("$name raw $i", ref.optInt("raw", -1), r.raw ?: -1)
                    assertEquals("$name layout $i", ref.optInt("layout_index", -1), r.layoutIndex ?: -1)
                    if (ref.has("corrected")) assertEquals(ref.optInt("corrected", -1), r.corrected ?: -1)
                }
            }
            assertEquals(813, result.baseline.size)
            assertEquals(798, result.baseline.count { it.raw != null })
            assertEquals(186, result.dense.size)
            compare("observations", result.baseline)
            compare("dense", result.dense)
            assertEquals(39, result.candidates.count { it.status == "kill_candidate" })
            assertTrue(result.issues.isEmpty())
            val registry = JSONArray(text("registry.json"))
            assertEquals(40, result.candidates.size)
            assertEquals(40, result.candidates.map { it.id }.distinct().size)
            result.candidates.forEachIndexed { i, event ->
                val ref = scan.getJSONArray("transitions").getJSONObject(i)
                val protected = registry.getJSONObject(i)
                assertEquals(ref.getString("candidate_id"), event.id)
                assertEquals(ref.getString("status"), event.status)
                assertEquals(ref.getInt("before"), event.before)
                assertEquals(ref.getInt("after"), event.after)
                assertEquals(protected.getBoolean("review_required"), event.reviewRequired)
                assertTrue(abs(event.previousReadTick - ref.getLong("previous")) <= 6)
                assertTrue(abs(event.firstChangedTick - ref.getLong("changed")) <= 6)
                assertTrue(event.protectStartTick <= ref.getLong("previous"))
                assertTrue(event.protectEndExclusiveTick > ref.getLong("changed"))
                assertTrue(abs(event.firstChangedTick - protected.getLong("first_changed_tick")) <= 3006)
            }
            val last = result.candidates.last()
            assertEquals("R8-C40", registry.getJSONObject(39).getString("event_id"))
            assertTrue(last.reviewRequired && last.status == "adaptive_recovery_review")
            assertTrue(abs(last.lastSupportTick!! - registry.getJSONObject(39).getLong("last_support_tick")) <= 6)
        } finally {
            folder.deleteRecursively()
        }
        Unit
    }
}
