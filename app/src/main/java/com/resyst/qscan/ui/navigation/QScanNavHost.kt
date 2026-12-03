package com.resyst.qscan.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.resyst.qscan.di.AppContainer
import com.resyst.qscan.ui.components.QScanLogoMark
import com.resyst.qscan.ui.screens.capture.CaptureScreen
import com.resyst.qscan.ui.screens.home.HomeScreen
import com.resyst.qscan.ui.screens.library.LibraryScreen
import com.resyst.qscan.ui.screens.project.ProjectReviewScreen
import com.resyst.qscan.ui.screens.settings.SettingsScreen

private const val ROUTE_SCAN = "scan"
private const val ROUTE_LIBRARY = "library"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_CAPTURE =
    "capture/{projectId}?replacePageId={replacePageId}&dropdownForPageId={dropdownForPageId}"
private const val ROUTE_PROJECT = "project/{projectId}"

private data class TopLevelDestination(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val TOP_LEVEL_DESTINATIONS = listOf(
    TopLevelDestination(
        route = ROUTE_SCAN,
        label = "Scan",
        icon = Icons.Rounded.DocumentScanner
    ),
    TopLevelDestination(
        route = ROUTE_LIBRARY,
        label = "Library",
        icon = Icons.Rounded.CollectionsBookmark
    ),
    TopLevelDestination(
        route = ROUTE_SETTINGS,
        label = "Settings",
        icon = Icons.Rounded.Settings
    )
)

private val TOP_LEVEL_ROUTE_SET = setOf(ROUTE_SCAN, ROUTE_LIBRARY, ROUTE_SETTINGS)

/**
 * Top-level Material 3 navigation shell hosting the 3-tab Scan / Library / Settings destinations
 * (NavigationBar on compact screens, NavigationRail on tablets) and full-screen capture/review routes.
 */
@Composable
fun QScanNavHost(
    container: AppContainer,
    isTablet: Boolean
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showTopLevelChrome = currentDestination?.route in TOP_LEVEL_ROUTE_SET

    val navigateToTopLevel: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!isTablet && showTopLevelChrome) {
                QScanBottomNavigationBar(
                    currentRoute = currentDestination?.route,
                    isSelected = { route ->
                        currentDestination?.hierarchy?.any { it.route == route } == true
                    },
                    onSelectRoute = navigateToTopLevel
                )
            }
        }
    ) { innerPadding ->
        Row(modifier = Modifier.fillMaxSize()) {
            if (isTablet && showTopLevelChrome) {
                QScanNavigationRail(
                    isSelected = { route ->
                        currentDestination?.hierarchy?.any { it.route == route } == true
                    },
                    onSelectRoute = navigateToTopLevel
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
            ) {
                NavHost(
                    navController = navController,
                    startDestination = ROUTE_SCAN
                ) {
                    composable(ROUTE_SCAN) {
                        HomeScreen(
                            container = container,
                            isTablet = isTablet,
                            onStartCapture = { projectId ->
                                navController.navigate("capture/$projectId")
                            },
                            onOpenProjectReview = { projectId ->
                                navController.navigate("project/$projectId")
                            },
                            contentPadding = innerPadding
                        )
                    }

                    composable(ROUTE_LIBRARY) {
                        LibraryScreen(
                            container = container,
                            isTablet = isTablet,
                            onOpenProjectReview = { projectId ->
                                navController.navigate("project/$projectId")
                            },
                            onContinueScan = { projectId ->
                                navController.navigate("capture/$projectId")
                            },
                            contentPadding = innerPadding
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        SettingsScreen(
                            container = container,
                            contentPadding = innerPadding
                        )
                    }

                    composable(
                        route = ROUTE_CAPTURE,
                        arguments = listOf(
                            navArgument("projectId") { type = NavType.StringType },
                            navArgument("replacePageId") {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            },
                            navArgument("dropdownForPageId") {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            }
                        )
                    ) { entry ->
                        val projectId = entry.arguments?.getString("projectId") ?: return@composable
                        val replacePageId = entry.arguments?.getString("replacePageId")
                        val dropdownForPageId = entry.arguments?.getString("dropdownForPageId")

                        CaptureScreen(
                            projectId = projectId,
                            replacePageId = replacePageId,
                            dropdownForPageId = dropdownForPageId,
                            container = container,
                            onFinishedToProject = { finishedProjectId ->
                                navController.navigate("project/$finishedProjectId") {
                                    popUpTo(ROUTE_CAPTURE) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(
                        route = ROUTE_PROJECT,
                        arguments = listOf(
                            navArgument("projectId") { type = NavType.StringType }
                        )
                    ) { entry ->
                        val projectId = entry.arguments?.getString("projectId") ?: return@composable

                        ProjectReviewScreen(
                            projectId = projectId,
                            container = container,
                            isTablet = isTablet,
                            onCaptureMore = { id ->
                                navController.navigate("capture/$id")
                            },
                            onRetakePage = { id, pageId ->
                                navController.navigate("capture/$id?replacePageId=$pageId")
                            },
                            onCaptureDropdown = { id, pageId ->
                                navController.navigate("capture/$id?dropdownForPageId=$pageId")
                            },
                            onPdfGenerated = {
                                navController.navigate(ROUTE_LIBRARY) {
                                    popUpTo(ROUTE_SCAN) { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QScanBottomNavigationBar(
    currentRoute: String?,
    isSelected: (String) -> Boolean,
    onSelectRoute: (String) -> Unit
) {
    Column {
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outline
        )
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp
        ) {
            TOP_LEVEL_DESTINATIONS.forEach { destination ->
                val selected = isSelected(destination.route) || currentRoute == destination.route
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelectRoute(destination.route) },
                    icon = {
                        Icon(
                            imageVector = destination.icon,
                            contentDescription = destination.label
                        )
                    },
                    label = { Text(destination.label) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}

@Composable
private fun QScanNavigationRail(
    isSelected: (String) -> Boolean,
    onSelectRoute: (String) -> Unit
) {
    Row(modifier = Modifier.fillMaxHeight()) {
        NavigationRail(
            containerColor = MaterialTheme.colorScheme.surface,
            header = {
                Spacer(modifier = Modifier.height(12.dp))
                QScanLogoMark(
                    size = 32.dp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            TOP_LEVEL_DESTINATIONS.forEach { destination ->
                val selected = isSelected(destination.route)
                NavigationRailItem(
                    selected = selected,
                    onClick = { onSelectRoute(destination.route) },
                    icon = {
                        Icon(
                            imageVector = destination.icon,
                            contentDescription = destination.label
                        )
                    },
                    label = { Text(destination.label) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
        VerticalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outline
        )
    }
}
