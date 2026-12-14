package com.vyomyn.ai.ghost

import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.VyomynApplication
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.ReplayAnalyzer
import com.vyomyn.ai.ghost.integration.LocalGhostEngineGateway
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayLifecycleTest {
    private val asset = MediaAssetRef(uriString = "content://local/replay", displayName = "clip",
        kind = MediaAssetKind.VIDEO)

    @Test fun cancelReleasesJobAndGatesConcurrentOperations() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<VyomynApplication>()
        val policy = app.container.resourcePolicyManager
        var releases = 0
        val gateway = LocalGhostEngineGateway(app.container.storageManager,
            policy = policy, scanner = ReplayAnalyzer { _, _, _, _, _ ->
                try { awaitCancellation() } finally {
                    assertTrue(policy.mediaStage.isLocked)
                    releases++
                }
            })
        val analyzer = gateway.replayAnalyzer!!
        val ops = gateway.operationCoordinator
        repeat(2) { pass ->
            val work = async(start = CoroutineStart.UNDISPATCHED) {
                analyzer.analyze("lease", asset, true, true) { _, _ -> }
            }
            assertTrue(ops.isOperationActive.value)
            assertFalse(policy.mediaStage.tryLock())
            try {
                analyzer.analyze("another", asset, true, true) { _, _ -> }
                fail("Concurrent scan succeeded")
            } catch (_: IllegalStateException) { /* busy */ }
            if (pass == 0) ops.cancelActiveOperation() else gateway.lifecycleManager.releaseResources()
            work.join()
            assertTrue(work.isCancelled)
            assertFalse(ops.isOperationActive.value)
            assertFalse(policy.mediaStage.isLocked)
        }
        assertEquals(2, releases)
    }

    @Test fun badLayoutAndMissingFileDoNotLeakLeases() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<VyomynApplication>()
        val storage = app.container.storageManager
        val gateway = app.container.ghostGateway
        val input = asset.copy(managedCopyPath = File(app.cacheDir, "never-created.mp4").path)
        for (immersive in listOf(false, true, true)) {
            val error = runCatching {
                gateway.replayAnalyzer!!.analyze("missing", input, immersive, true) { _, _ -> }
            }.exceptionOrNull()
            if (!immersive) assertTrue(error is IllegalArgumentException)
            else assertTrue(error.toString(), error is java.io.FileNotFoundException)
            assertFalse(storage.hasActiveProjectLease("missing"))
            assertFalse(gateway.operationCoordinator.isOperationActive.value)
        }
    }
}
