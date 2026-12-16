package com.vyomyn.ai

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.feature.autostudio.AutoMontageModePicker
import com.vyomyn.ai.feature.autostudio.AutoScanReview
import com.vyomyn.ai.feature.autostudio.ScanReviewActions
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.ObsidianTheme
import com.vyomyn.ai.data.database.ProjectEntity
import com.vyomyn.ai.feature.autostudio.AutoStudioLandingScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostEngineScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostModelDetailsScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostModelManagementScreen
import com.vyomyn.ai.feature.home.HomeScreen
import com.vyomyn.ai.feature.projects.ProjectsListScreen
import com.vyomyn.ai.feature.prostudio.ProStudioLandingScreen
import com.vyomyn.ai.feature.settings.SettingsScreen
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostModuleCategory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class VyomynUiSmokeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun autoStudioOffersBothModesAndContinuesWithSupportedHighlights() {
        val launched = mutableListOf<AutoMontageMode>()
        composeRule.setContent {
            ObsidianTheme {
                var mode by remember { mutableStateOf(AutoMontageMode.NORMAL) }
                Column {
                    AutoMontageModePicker(mode) { mode = it }
                    ScanReviewActions(AutoScanReview(2, emptyList(), emptyList(), 0)) { launched += mode }
                }
            }
        }
        composeRule.onNodeWithText("Normal Montage").assertIsDisplayed()
        composeRule.onNodeWithText("Sniper Montage").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_build_reviewed").performClick()
        composeRule.onNodeWithText("Sniper Montage").performClick()
        composeRule.onNodeWithTag("auto_build_reviewed").performClick()
        assertEquals(listOf(AutoMontageMode.NORMAL, AutoMontageMode.SNIPER), launched)
    }

    @Test
    fun autoStudioExplainsWhyMontageCannotBeBuiltWhenNothingIsSupported() {
        composeRule.setContent {
            ObsidianTheme { Column { ScanReviewActions(AutoScanReview(0, emptyList(), emptyList(), 0)) {} } }
        }
        composeRule.onNodeWithText("No supported highlights.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("auto_build_reviewed").assertDoesNotExist()
    }

    @Test
    fun homeScreen_rendersAuthoritativeCardsEmptyProjectsAndBottomNav() {
        composeRule.setContent {
            ObsidianTheme {
                HomeScreen(
                    recentProjects = emptyList(),
                    reconciledInterruptedCount = 0,
                    onOpenAutoStudio = {},
                    onOpenProStudio = {},
                    onOpenProject = {},
                    onSeeAllProjects = {},
                    onSelectNavTab = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Auto Studio").assertIsDisplayed()
        composeRule.onNodeWithText("Pro Studio").assertIsDisplayed()
        composeRule.onNodeWithText("Recent Projects").assertIsDisplayed()
        composeRule.onNodeWithTag("home_recent_empty_card").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_studio").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_projects").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_settings").assertIsDisplayed()
    }

    @Test
    fun homeScreen_populatedProjects_rendersRealRowsOnly() {
        val sample = ProjectEntity(
            id = "p-real-1",
            name = "My Real Project",
            type = "PRO_STUDIO",
            status = "DRAFT",
            folderName = null,
            aspectRatio = "16:9",
            durationUs = 178_000_000L,
            estimatedSizeBytes = 10_000L,
            revision = 1L,
            commitSeq = 1L,
            schemaVersion = 1,
            documentFilePath = "/tmp/doc.json",
            documentChecksumSha256 = "abc",
            thumbnailPath = null,
            lastExportedPath = null,
            hasMissingAssets = false,
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L
        )
        composeRule.setContent {
            ObsidianTheme {
                HomeScreen(
                    recentProjects = listOf(sample),
                    reconciledInterruptedCount = 0,
                    onOpenAutoStudio = {},
                    onOpenProStudio = {},
                    onOpenProject = {},
                    onSeeAllProjects = {},
                    onSelectNavTab = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("My Real Project").assertIsDisplayed()
        composeRule.onNodeWithText("Rank Push Montage").assertDoesNotExist()
    }

    @Test
    fun autoAndProLandingScreens_renderCleanlyWithApprovedCopy() {
        composeRule.setContent {
            ObsidianTheme {
                AutoStudioLandingScreen(
                    ghostAvailability = GhostAvailabilityState.Unavailable("Not installed", "/files/ghost"),
                    onBack = {},
                    onStartMontage = {},
                    onOpenGhostManagement = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Auto Studio")[0].assertIsDisplayed()
        composeRule.onNodeWithTag("auto_create_montage_button").assertIsDisplayed()
    }

    @Test
    fun proStudioLandingScreen_rendersCleanly() {
        composeRule.setContent {
            ObsidianTheme {
                ProStudioLandingScreen(
                    onBack = {},
                    onNewProject = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Pro Studio")[0].assertIsDisplayed()
        composeRule.onNodeWithTag("pro_new_project_button").assertIsDisplayed()
    }

    @Test
    fun projectsListScreen_rendersEmptyStateWithoutMockData() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        try {
            composeRule.setContent {
                ObsidianTheme {
                    ProjectsListScreen(
                        container = container,
                        onOpenProjectDetails = {},
                        onOpenInProStudio = {},
                        onOpenExport = {},
                        onCreateNewProject = {},
                        onSelectNavTab = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText("Projects")[0].assertIsDisplayed()
            composeRule.onNodeWithText("Rank Push Montage").assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }

    @Test
    fun settingsScreen_rendersApprovedRows_andNeverExposesPerformanceModeToggle() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        try {
            composeRule.setContent {
                ObsidianTheme {
                    SettingsScreen(
                        container = container,
                        onOpenGhostEngine = {},
                        onSelectNavTab = {}
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("GHOST Engine").assertIsDisplayed()
            composeRule.onNodeWithText("Edit Preferences").assertIsDisplayed()
            composeRule.onNodeWithText("Export Settings").assertIsDisplayed()
            composeRule.onNodeWithText("Storage").assertIsDisplayed()
            composeRule.onNodeWithText("Performance Mode", substring = true, ignoreCase = true).assertDoesNotExist()
            composeRule.onNodeWithText("High Performance", substring = true, ignoreCase = true).assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }

    @Test
    fun ghostScreens_showIntegratedCounterWithoutFabricatedVersions() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        try {
            composeRule.setContent {
                ObsidianTheme {
                    GhostEngineScreen(
                        container = container,
                        onBack = {},
                        onOpenModelManagement = {}
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("CounterNet and HUDGuard").assertIsDisplayed()
            composeRule.onNodeWithText("v2.4.0", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("482 MB", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("Check for Updates", substring = true).assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }

    @Test
    fun ghostModelManagementAndDetails_renderZeroFabricatedMetadata() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        try {
            composeRule.setContent {
                ObsidianTheme {
                    GhostModelManagementScreen(
                        container = container,
                        onBack = {},
                        onOpenModuleDetails = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("GHOST Engine").assertIsDisplayed()
            composeRule.onNodeWithText("v2.4.0", substring = true).assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }

    @Test
    fun ghostModelDetails_rendersUnavailableHonestly() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val container = AppContainer(context)
        try {
            composeRule.setContent {
                ObsidianTheme {
                    GhostModelDetailsScreen(
                        category = GhostModuleCategory.VISION,
                        container = container,
                        onBack = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("GHOST Engine").assertIsDisplayed()
            composeRule.onNodeWithText("v2.4.0", substring = true).assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }
}
