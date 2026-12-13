package com.vyomyn.ai.app.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.ObsidianMotion
import com.vyomyn.ai.core.designsystem.ObsidianNavTab
import com.vyomyn.ai.core.performance.UiWorkloadMode
import com.vyomyn.ai.feature.autostudio.AutoStudioLandingScreen
import com.vyomyn.ai.feature.autostudio.AutoStudioViewModel
import com.vyomyn.ai.feature.autostudio.AutoStudioWorkflowScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostEngineScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostModelDetailsScreen
import com.vyomyn.ai.feature.ghostmanagement.GhostModelManagementScreen
import com.vyomyn.ai.feature.home.HomeScreen
import com.vyomyn.ai.feature.projects.ProjectDetailsScreen
import com.vyomyn.ai.feature.projects.ProjectsListScreen
import com.vyomyn.ai.feature.prostudio.ProStudioExportScreen
import com.vyomyn.ai.feature.prostudio.ProStudioLandingScreen
import com.vyomyn.ai.feature.prostudio.ProStudioNewProjectScreen
import com.vyomyn.ai.feature.prostudio.ProStudioViewModel
import com.vyomyn.ai.feature.prostudio.ProStudioWorkspaceScreen
import com.vyomyn.ai.feature.settings.SettingsScreen
import com.vyomyn.ai.feature.splash.SplashLaunchScreen
import com.vyomyn.ai.ghost.api.GhostModuleCategory
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

// Type-safe @Serializable navigation keys passing ONLY lightweight IDs (never timelines or buffers)
@Serializable data object SplashRoute
@Serializable data object HomeRoute
@Serializable data object AutoStudioLandingRoute
@Serializable data object AutoStudioWorkflowRoute
@Serializable data object ProStudioLandingRoute
@Serializable data object ProStudioNewProjectRoute
@Serializable data class ProStudioWorkspaceRoute(val projectId: String)
@Serializable data class ProStudioExportRoute(val projectId: String)
@Serializable data object ProjectsRoute
@Serializable data class ProjectDetailsRoute(val projectId: String)
@Serializable data object SettingsRoute
@Serializable data object GhostEngineRoute
@Serializable data object GhostModelManagementRoute
@Serializable data class GhostModelDetailsRoute(val categoryName: String)

@Composable
fun VyomynNavHost(
    container: AppContainer,
    navController: NavHostController = rememberNavController()
) {
    // Acquire a short 120/144 Hz refresh lease during route transitions (Audit P4)
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, _, _ ->
            container.resourcePolicyManager.acquireTimedRefreshLease(
                leaseId = "nav_transition",
                mode = UiWorkloadMode.NAVIGATION_TRANSITION,
                durationMs = ObsidianMotion.SCREEN_TRANSITION_MS.toLong() + 120L
            )
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
            container.resourcePolicyManager.releaseRefreshLease("nav_transition")
        }
    }

    val navigateTab: (ObsidianNavTab) -> Unit = { tab ->
        val dest: Any = when (tab) {
            ObsidianNavTab.STUDIO -> HomeRoute
            ObsidianNavTab.PROJECTS -> ProjectsRoute
            ObsidianNavTab.SETTINGS -> SettingsRoute
        }
        navController.navigate(dest) {
            popUpTo(HomeRoute) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = SplashRoute,
        enterTransition = {
            fadeIn(tween(ObsidianMotion.SCREEN_TRANSITION_MS)) +
                slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(ObsidianMotion.SCREEN_TRANSITION_MS))
        },
        exitTransition = {
            fadeOut(tween(ObsidianMotion.SCREEN_TRANSITION_MS))
        },
        popEnterTransition = {
            fadeIn(tween(ObsidianMotion.SCREEN_TRANSITION_MS))
        },
        popExitTransition = {
            fadeOut(tween(ObsidianMotion.SCREEN_TRANSITION_MS)) +
                slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(ObsidianMotion.SCREEN_TRANSITION_MS))
        }
    ) {
        composable<SplashRoute> {
            val isReady by container.startupReady.collectAsStateWithLifecycle()
            SplashLaunchScreen(
                isAppReady = isReady,
                onLaunchComplete = {
                    navController.navigate(HomeRoute) {
                        popUpTo(SplashRoute) { inclusive = true }
                    }
                }
            )
        }

        composable<HomeRoute> {
            val recent by container.projectRepository.recentProjects.collectAsStateWithLifecycle(initialValue = emptyList())
            val interrupted by container.reconciledInterruptedCount.collectAsStateWithLifecycle()
            HomeScreen(
                recentProjects = recent,
                reconciledInterruptedCount = interrupted,
                onOpenAutoStudio = { navController.navigate(AutoStudioLandingRoute) },
                onOpenProStudio = { navController.navigate(ProStudioLandingRoute) },
                onOpenProject = { id -> navController.navigate(ProjectDetailsRoute(id)) },
                onSeeAllProjects = { navigateTab(ObsidianNavTab.PROJECTS) },
                onSelectNavTab = navigateTab
            )
        }

        composable<AutoStudioLandingRoute> {
            val ghostAvail by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
            AutoStudioLandingScreen(
                ghostAvailability = ghostAvail,
                onBack = { navController.popBackStack() },
                onStartMontage = {
                    navController.navigate(AutoStudioWorkflowRoute)
                },
                onOpenGhostManagement = { navController.navigate(GhostEngineRoute) }
            )
        }

        composable<AutoStudioWorkflowRoute> { backStackEntry ->
            val autoViewModel: AutoStudioViewModel = viewModel(
                viewModelStoreOwner = backStackEntry,
                factory = AutoStudioViewModel.factory(container)
            )
            AutoStudioWorkflowScreen(
                viewModel = autoViewModel,
                onBack = { navController.popBackStack() },
                onOpenInProStudio = { projectId ->
                    navController.navigate(ProStudioWorkspaceRoute(projectId))
                },
                onOpenProjects = { navigateTab(ObsidianNavTab.PROJECTS) },
                onOpenGhostManagement = { navController.navigate(GhostEngineRoute) }
            )
        }

        composable<ProStudioLandingRoute> {
            ProStudioLandingScreen(
                onBack = { navController.popBackStack() },
                onNewProject = { navController.navigate(ProStudioNewProjectRoute) }
            )
        }

        composable<ProStudioNewProjectRoute> { backStackEntry ->
            val newProjectVm: ProStudioViewModel = viewModel(
                viewModelStoreOwner = backStackEntry,
                factory = ProStudioViewModel.factory(container)
            )
            val proState by newProjectVm.uiState.collectAsStateWithLifecycle()
            val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle(
                initialValue = com.vyomyn.ai.data.preferences.UserPreferences()
            )
            ProStudioNewProjectScreen(
                defaultAspectRatio = prefs.defaultAspectRatio,
                isCreating = proState.isBusyMediaOp,
                onBack = { navController.popBackStack() },
                onCreateProject = { name, aspect, uris ->
                    newProjectVm.createNewProject(name, aspect, uris) { createdId ->
                        navController.navigate(ProStudioWorkspaceRoute(createdId)) {
                            popUpTo(ProStudioLandingRoute) { inclusive = false }
                        }
                    }
                }
            )
        }

        composable<ProStudioWorkspaceRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<ProStudioWorkspaceRoute>()
            val proViewModel: ProStudioViewModel = viewModel(
                viewModelStoreOwner = backStackEntry,
                key = "pro_workspace_${route.projectId}",
                factory = ProStudioViewModel.factory(container)
            )
            ProStudioWorkspaceScreen(
                projectId = route.projectId,
                viewModel = proViewModel,
                onBack = { navController.popBackStack() },
                onOpenExport = { navController.navigate(ProStudioExportRoute(route.projectId)) },
                onOpenGhostManagement = { navController.navigate(GhostEngineRoute) }
            )
        }

        composable<ProStudioExportRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<ProStudioExportRoute>()
            val exportViewModel: ProStudioViewModel = viewModel(
                viewModelStoreOwner = backStackEntry,
                key = "pro_export_${route.projectId}",
                factory = ProStudioViewModel.factory(container)
            )
            LaunchedEffect(route.projectId) {
                exportViewModel.openProjectIfNeeded(route.projectId)
            }
            ProStudioExportScreen(
                projectId = route.projectId,
                viewModel = exportViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable<ProjectsRoute> {
            ProjectsListScreen(
                container = container,
                onOpenProjectDetails = { id -> navController.navigate(ProjectDetailsRoute(id)) },
                onOpenInProStudio = { id -> navController.navigate(ProStudioWorkspaceRoute(id)) },
                onOpenExport = { id -> navController.navigate(ProStudioExportRoute(id)) },
                onCreateNewProject = { navController.navigate(ProStudioNewProjectRoute) },
                onSelectNavTab = navigateTab
            )
        }

        composable<ProjectDetailsRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<ProjectDetailsRoute>()
            ProjectDetailsScreen(
                projectId = route.projectId,
                container = container,
                onBack = { navController.popBackStack() },
                onOpenInProStudio = { id -> navController.navigate(ProStudioWorkspaceRoute(id)) },
                onOpenExport = { id -> navController.navigate(ProStudioExportRoute(id)) },
                onOpenGhostManagement = { navController.navigate(GhostEngineRoute) }
            )
        }

        composable<SettingsRoute> {
            SettingsScreen(
                container = container,
                onOpenGhostEngine = { navController.navigate(GhostEngineRoute) },
                onSelectNavTab = navigateTab
            )
        }

        composable<GhostEngineRoute> {
            GhostEngineScreen(
                container = container,
                onBack = { navController.popBackStack() },
                onOpenModelManagement = { navController.navigate(GhostModelManagementRoute) }
            )
        }

        composable<GhostModelManagementRoute> {
            GhostModelManagementScreen(
                container = container,
                onBack = { navController.popBackStack() },
                onOpenModuleDetails = { cat -> navController.navigate(GhostModelDetailsRoute(cat.name)) }
            )
        }

        composable<GhostModelDetailsRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<GhostModelDetailsRoute>()
            val category = runCatching { GhostModuleCategory.valueOf(route.categoryName) }
                .getOrDefault(GhostModuleCategory.VISION)
            GhostModelDetailsScreen(
                category = category,
                container = container,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
