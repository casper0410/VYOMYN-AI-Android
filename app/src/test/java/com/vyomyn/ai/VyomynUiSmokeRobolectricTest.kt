package com.vyomyn.ai

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.ObsidianTheme
import com.vyomyn.ai.feature.ghostmanagement.GhostEngineScreen
import com.vyomyn.ai.feature.home.HomeScreen
import com.vyomyn.ai.feature.settings.SettingsScreen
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
    fun ghostEngineScreen_truthfullyReportsZeroInstalledModelsWithoutFabricatedVersions() {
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

            composeRule.onNodeWithText("Verified Installed Models (0)").assertIsDisplayed()
            composeRule.onNodeWithText("v2.4.0", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("482 MB", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("Check for Updates", substring = true).assertDoesNotExist()
        } finally {
            container.database.close()
        }
    }
}
