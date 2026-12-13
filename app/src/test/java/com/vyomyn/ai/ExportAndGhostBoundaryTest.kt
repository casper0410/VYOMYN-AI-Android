package com.vyomyn.ai

import android.content.Context
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.database.VyomynDatabase
import com.vyomyn.ai.data.repository.ProjectRepository
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.ghost.api.GhostOperationResult
import com.vyomyn.ai.ghost.integration.LocalGhostEngineGateway
import com.vyomyn.ai.media.effects.VyomynColorMatrixEffect
import com.vyomyn.ai.media.effects.VyomynLutFactory
import com.vyomyn.ai.media.export.ExportBackendOutcome
import com.vyomyn.ai.media.export.ExportValidationResult
import com.vyomyn.ai.media.export.MediaExportBackend
import com.vyomyn.ai.processing.jobs.ExportCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        // Ensure clean ghost directory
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
    fun cube3DLutParser_andColorMatrix_workWithoutExternalDependencies() {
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
        // [R=1][G=0][B=0] should pack to pure opaque red 0xFFFF0000
        assertEquals(0xFFFF0000.toInt(), parsed[1][0][0])
        cubeFile.delete()

        val identityMatrix = VyomynColorMatrixEffect.buildColorMatrix4x4(ColorGradeSettings())
        assertEquals(16, identityMatrix.size)
        assertEquals(1.0f, identityMatrix[0], 0.001f)
        assertEquals(1.0f, identityMatrix[5], 0.001f)
        assertEquals(1.0f, identityMatrix[10], 0.001f)
        assertEquals(1.0f, identityMatrix[15], 0.001f)
    }

    @Test
    fun exportCoordinator_supportsImmediateCancellationAndPreservesProject() = runBlocking {
        val repo = ProjectRepository(db.projectDao(), db.processingJobDao(), storage, Dispatchers.IO)
        val policy = ResourcePolicyManager(context)
        val startedSignal = CompletableDeferred<Unit>()
        val cancelGate = CompletableDeferred<Unit>()

        val fakeBackend = object : MediaExportBackend {
            override suspend fun exportProject(
                doc: ProjectDocument,
                tempOutputFile: File,
                finalOutputFile: File,
                onProgress: (Float, String) -> Unit
            ): ExportBackendOutcome {
                tempOutputFile.writeText("temp-stream")
                onProgress(0.25f, "Encoding...")
                startedSignal.complete(Unit)
                cancelGate.await()
                return ExportBackendOutcome.Cancelled
            }

            override fun cancelActiveExport() {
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

        val doc = ProjectDocument(id = "proj-cancel-1", name = "Cancelable Export", revision = 1L)
        coordinator.startExport(doc)
        withTimeout(5_000L) {
            startedSignal.await()
        }

        coordinator.cancelActiveExport()
        // Immediate state transition should reflect cancellation request or completed cancel
        assertTrue(
            coordinator.activeExport.value.state in setOf("CANCELLATION_REQUESTED", "CANCELLED")
        )

        // Wait briefly for coroutine to finish cancellation cleanup
        repeat(20) {
            if (coordinator.activeExport.value.state == "CANCELLED") return@repeat
            delay(25L)
        }
        assertEquals("CANCELLED", coordinator.activeExport.value.state)
        assertNotNull(repo.loadProjectDocument(doc.id))
    }

    @Test
    fun exportCoordinator_updatesProjectToExportedOnSuccess() = runBlocking {
        val repo = ProjectRepository(db.projectDao(), db.processingJobDao(), storage, Dispatchers.IO)
        val policy = ResourcePolicyManager(context)

        val successBackend = object : MediaExportBackend {
            override suspend fun exportProject(
                doc: ProjectDocument,
                tempOutputFile: File,
                finalOutputFile: File,
                onProgress: (Float, String) -> Unit
            ): ExportBackendOutcome {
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

            override fun cancelActiveExport() = Unit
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

        val doc = ProjectDocument(id = "proj-success-1", name = "Clean Export", revision = 1L)
        coordinator.startExport(doc)

        repeat(40) {
            if (coordinator.activeExport.value.state == "COMPLETED") return@repeat
            delay(25L)
        }
        assertEquals("COMPLETED", coordinator.activeExport.value.state)
        assertEquals(2048L, coordinator.activeExport.value.outputSizeBytes)
    }
}
