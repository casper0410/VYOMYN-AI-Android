package com.vyomyn.ai

import android.content.Context
import com.vyomyn.ai.ghost.edit.*
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.media.timeline.mediaRange
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.core.performance.CodecCapabilityReport
import com.vyomyn.ai.core.performance.CodecSupportVerdict
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ExportSettings
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.ghost.api.GhostOperationResult
import com.vyomyn.ai.ghost.integration.LocalGhostEngineGateway
import com.vyomyn.ai.media.effects.VyomynColorMatrixEffect
import com.vyomyn.ai.media.effects.VyomynLutFactory
import com.vyomyn.ai.media.export.ExportBackendOutcome
import com.vyomyn.ai.media.export.ExportCancellationToken
import com.vyomyn.ai.media.export.ExportValidationResult
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.processing.jobs.ExportCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportAndGhostBoundaryTest {

    private lateinit var context: Context
    private lateinit var db: VyomynDatabase
    private lateinit var storage: ProjectStorageManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, VyomynDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = ProjectStorageManager(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun offlineManifest_containsZeroInternetPermission() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "Offline-first VYOMYN AI must never request android.permission.INTERNET",
            requested.contains(android.Manifest.permission.INTERNET)
        )
    }

    @Test
    fun ghostBoundary_reportsHonestUnavailableState_andRejectsOperationsWithoutFabrication() = runBlocking {
        storage.ghostDir.listFiles()?.forEach { it.deleteRecursively() }
        val gateway = LocalGhostEngineGateway(storage, Dispatchers.Unconfined)

        val state = gateway.availabilityProvider.refreshAvailability()
        assertTrue(state is GhostAvailabilityState.Unavailable)
        assertTrue(gateway.capabilityProvider.verifiedCapabilities.value.isEmpty())
        assertTrue(gateway.assetManager.inspectedAssets.value.isEmpty())

        val opResult = gateway.operationCoordinator.requestCapabilityOperation(
            projectId = "p1",
            capability = GhostCapability.GAMEPLAY_EVENTS
        )
        assertTrue(opResult is GhostOperationResult.RejectedUnavailable)
    }

    @Test
    fun cube3DLutParser_validatesValidAndRejectsMalformedFiles() {
        val cubeFile = File(context.cacheDir, "test_identity.cube")
        cubeFile.writeText(
            """
            # Test 2x2x2 Identity Cube
            LUT_3D_SIZE 2
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 1.0 1.0
            """.trimIndent()
        )
        val parsed = VyomynLutFactory.parseCubeFile(cubeFile)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.size)
        assertEquals(0xFFFF0000.toInt(), parsed[1][0][0])
        assertTrue(VyomynLutFactory.validateCubeFile(cubeFile).isSuccess)
        cubeFile.delete()

        val corruptCube = File(context.cacheDir, "corrupt.cube").apply {
            writeText("LUT_3D_SIZE 3\n0.0 0.0 0.0\n")
        }
        assertTrue(VyomynLutFactory.validateCubeFile(corruptCube).isFailure)
        corruptCube.delete()

        val identityMatrix = VyomynColorMatrixEffect.buildColorMatrix4x4(ColorGradeSettings())
        assertEquals(16, identityMatrix.size)
        assertEquals(1.0f, identityMatrix[0], 0.001f)
        assertEquals(1.0f, identityMatrix[5], 0.001f)
        assertEquals(1.0f, identityMatrix[10], 0.001f)
        assertEquals(1.0f, identityMatrix[15], 0.001f)
    }

    @Test
    fun hardwareCapabilityInspector_neverFabricatesSupportWhenUnprobed_andSeparates1440p60From1080p60() {
        val unprobedReport = CodecCapabilityReport(
            mimeType = "video/avc",
            hasHardwareEncoder = false,
            hasHardwareDecoder = false,
            hasAnyEncoder = false,
            encoderName = null,
            maxWidth = 0,
            maxHeight = 0,
            maxBitrateBps = 0,
            supports1080p60 = false,
            supports1440p60 = false,
            supports4k30 = false,
            supports4k60 = false,
            probedRuntime = false
        )
        val unprobedCaps = DeviceMediaCapabilities(unprobedReport, unprobedReport.copy(mimeType = "video/hevc"), "Test", 35)
        assertEquals(
            CodecSupportVerdict.UNKNOWN_RUNTIME,
            unprobedCaps.evaluateExportConfiguration(ExportSettings(AspectRatio.RATIO_16_9, ExportResolution.FHD_1080, 60, codec = ExportCodec.H264))
        )

        val limited1080 = unprobedReport.copy(
            hasHardwareEncoder = true,
            hasAnyEncoder = true,
            encoderName = "c2.test.avc",
            maxWidth = 2560,
            maxHeight = 1440,
            maxBitrateBps = 40_000_000,
            supports1080p60 = true,
            supports1440p60 = false,
            probedRuntime = true
        )
        val caps1080 = DeviceMediaCapabilities(limited1080, unprobedReport.copy(mimeType = "video/hevc", probedRuntime = true), "Test", 35)
        assertEquals(
            CodecSupportVerdict.HARDWARE_SUPPORTED,
            caps1080.evaluateExportConfiguration(ExportSettings(AspectRatio.RATIO_16_9, ExportResolution.FHD_1080, 60, codec = ExportCodec.H264))
        )
        assertEquals(
            CodecSupportVerdict.UNSUPPORTED,
            caps1080.evaluateExportConfiguration(ExportSettings(AspectRatio.RATIO_16_9, ExportResolution.QHD_1440, 60, codec = ExportCodec.H264))
        )
    }

    @Test
    fun exportCoordinator_supportsImmediateCancellation_isolatesProjects_andRejectsDoubleTap() = runBlocking {
        val repo = ProjectRepository(db.projectDao(), db.processingJobDao(), storage, Dispatchers.IO)
        val policy = ResourcePolicyManager(context)
        val startedSignal = CompletableDeferred<Unit>()
        val cancelGate = CompletableDeferred<Unit>()

        val fakeBackend = object : MediaExportBackend {
            override suspend fun exportProject(
                doc: ProjectDocument,
                tempOutputFile: File,
                finalOutputFile: File,
                cancellationToken: ExportCancellationToken,
                onProgress: (Float, String) -> Unit
            ): ExportBackendOutcome {
                tempOutputFile.writeText("temp-stream")
                onProgress(0.25f, "Encoding...")
                startedSignal.complete(Unit)
                cancelGate.await()
                return ExportBackendOutcome.Cancelled
            }

            override fun cancelExport(jobId: String) {
                cancelGate.complete(Unit)
            }
        }

        val coordinator = ExportCoordinator(
            context = context,
            projectRepository = repo,
            jobDao = db.processingJobDao(),
            storage = storage,
            exportBackend = fakeBackend,
            resourcePolicyManager = policy,
            ioDispatcher = Dispatchers.IO
        )

        val docA = ProjectDocument(id = "proj-cancel-A", name = "Cancelable Export A", revision = 1L)
        val docB = ProjectDocument(id = "proj-cancel-B", name = "Other Project B", revision = 1L)
        assertTrue(repo.commitProjectNow(docA).isSuccess)
        assertTrue(repo.commitProjectNow(docB).isSuccess)

        // Simulate a scanner in its finally block. The backend must wait for release.
        policy.mediaStage.lock()
        val firstJob = coordinator.startExport(docA)
        assertNotNull(firstJob)
        withTimeout(5_000L) { while (!policy.exportPending) delay(10L) }
        assertFalse(startedSignal.isCompleted)
        policy.mediaStage.unlock()
        withTimeout(5_000L) { startedSignal.await() }
        assertTrue(policy.mediaStage.isLocked)

        // Double-tap admission lock MUST reject a second simultaneous export (Audit D3)
        assertNull(coordinator.startExport(docA))
        assertNull(coordinator.startExport(docB))

        // Project B's scoped export state MUST stay IDLE (Audit C3)
        val stateB = coordinator.observeExportForProject(docB.id).first()
        assertEquals("IDLE", stateB.state)

        // Attempting to cancel Project B MUST NOT cancel Project A (Audit C3)
        coordinator.cancelExportForProject(docB.id)
        assertTrue(coordinator.observeExportForProject(docA.id).first().isRunning)

        // Now cancel Project A via its project-scoped API
        coordinator.cancelExportForProject(docA.id)
        repeat(30) {
            if (coordinator.observeExportForProject(docA.id).first().state == "CANCELLED") return@repeat
            delay(25L)
        }
        assertEquals("CANCELLED", coordinator.observeExportForProject(docA.id).first().state)
        withTimeout(5_000L) { while (policy.exportPending) delay(10L) }
        assertFalse(policy.mediaStage.isLocked)
        assertNotNull(repo.loadProjectDocument(docA.id))
    }

    @Test
    fun exportCoordinator_preservesConcurrentEditsAndIgnoresLateProgressAfterTerminal() = runBlocking {
        val repo = ProjectRepository(db.projectDao(), db.processingJobDao(), storage, Dispatchers.IO)
        val policy = ResourcePolicyManager(context)
        val started = CompletableDeferred<Unit>()
        val proceedFinish = CompletableDeferred<Unit>()
        var capturedProgressCb: ((Float, String) -> Unit)? = null

        val successBackend = object : MediaExportBackend {
            override suspend fun exportProject(
                doc: ProjectDocument,
                tempOutputFile: File,
                finalOutputFile: File,
                cancellationToken: ExportCancellationToken,
                onProgress: (Float, String) -> Unit
            ): ExportBackendOutcome {
                capturedProgressCb = onProgress
                onProgress(0.4f, "Working...")
                started.complete(Unit)
                proceedFinish.await()
                finalOutputFile.writeBytes(ByteArray(2048) { 1 })
                onProgress(1f, "Done")
                return ExportBackendOutcome.Success(
                    outputFile = finalOutputFile,
                    validation = ExportValidationResult(
                        isValid = true,
                        fileSizeBytes = 2048L,
                        durationUs = 3_000_000L,
                        width = 1920,
                        height = 1080,
                        hasVideoTrack = true,
                        hasAudioTrack = true
                    ),
                    warnings = emptyList()
                )
            }

            override fun cancelExport(jobId: String) = Unit
        }

        val coordinator = ExportCoordinator(
            context = context,
            projectRepository = repo,
            jobDao = db.processingJobDao(),
            storage = storage,
            exportBackend = successBackend,
            resourcePolicyManager = policy,
            ioDispatcher = Dispatchers.IO
        )

        val doc = ProjectDocument(id = "proj-success-1", name = "Original Title", revision = 1L)
        assertTrue(repo.commitProjectNow(doc).isSuccess)

        val jobId = coordinator.startExport(doc)
        assertNotNull(jobId)
        withTimeout(5_000L) { started.await() }

        // User renames & edits project while export is running (Audit C1)
        assertTrue(repo.commitProjectNow(doc.copy(name = "Edited While Exporting", revision = 2L)).isSuccess)
        proceedFinish.complete(Unit)

        repeat(40) {
            if (coordinator.observeExportForProject(doc.id).first().state == "COMPLETED") return@repeat
            delay(25L)
        }
        val finalUi = coordinator.observeExportForProject(doc.id).first()
        assertEquals("COMPLETED", finalUi.state)
        assertEquals(2048L, finalUi.outputSizeBytes)

        // Fire a stale/late progress callback AFTER terminal state — must be ignored (Audit D3)
        capturedProgressCb?.invoke(0.55f, "Stale late progress")
        delay(50L)
        assertEquals("COMPLETED", coordinator.observeExportForProject(doc.id).first().state)
        assertEquals("COMPLETED", db.processingJobDao().getJobById(jobId!!)?.state)

        // Project must still have the concurrent edit (rev 2, new title) intact (Audit C1)
        val reloaded = repo.loadProjectDocument(doc.id)
        assertNotNull(reloaded)
        assertEquals("Edited While Exporting", reloaded!!.name)
        assertEquals(2L, reloaded.revision)
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun editNetRoundTripPinsExactPreviewAndRejectsStaleRevision() = runBlocking {
        val repo = ProjectRepository(db.projectDao(), db.processingJobDao(), storage, Dispatchers.IO)
        val file = File(context.cacheDir, "preview-binding.mp4").apply { writeText("metadata test only") }
        val video = MediaAssetRef(uriString = "file://$file", displayName = "clip", kind = MediaAssetKind.VIDEO,
            managedCopyPath = file.path, durationUs = 12_000_000L)
        val source = "a".repeat(64)
        val event = CounterChange("$source:1", 0, 1, 28_000_002, 30_000_006, null, 1,
            "kill_candidate", false, 27_999_996, 30_060_012)
        val plan = MontagePlan(video.id,source,"d".repeat(64),EditNet.MODEL,72_000_000,2,
            listOf(event),listOf(MontageSpan(6_000_006,42_000_012,listOf(event.id))))
        val raw = ProjectDocument(name="Preview", assets=listOf(video))
        val preview = repo.commitProjectNow(EditNet.assemble(raw,plan)).getOrThrow()
        val reopened = requireNotNull(repo.loadProjectDocument(preview.id))
        assertEquals(preview, reopened)
        EditNet.verifyTimeline(reopened,plan)
        val range = reopened.videoClips.single().mediaRange()
        assertEquals(1_000_001L,range.startPositionUs)
        assertEquals(7_000_002L,range.endPositionUs)
        val pin = repo.pinPreview(preview).getOrThrow()
        assertEquals(preview,repo.loadPinnedSnapshotDocument(pin.filePath,pin.checksumSha256))
        repo.unpinSnapshot(preview.id,pin.snapshotId)
        repo.commitProjectNow(preview.copy(revision = 3, name = "Manual edit")).getOrThrow()
        assertTrue(repo.pinPreview(preview).isFailure)
        assertEquals("Manual edit", repo.loadProjectDocument(preview.id)?.name)
    }
}
