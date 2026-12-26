package com.lifeops.briefing.ui

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.lifeops.briefing.data.BriefingState

/**
 * The app's new single-Activity entry point, replacing SettingsActivity as
 * the launcher (see AndroidManifest.xml) and PanelActivity's WebView as the
 * primary home surface -- native Compose screens hosted by one Compose
 * Navigation graph, per this task's brief ("a single Activity + Compose
 * Navigation... rather than one Activity per screen"). PanelActivity itself
 * is kept, unmodified, as the secondary "web panel" fallback reachable from
 * [SystemScreen] -- see that file and PanelActivity.kt's kdoc.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bar icons must always be light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            LifeOpsTheme {
                LifeOpsApp()
            }
        }
    }
}

private enum class TopLevelDestination(val route: String, val label: String) {
    TODAY("today", "Today"),
    ATTENTION("attention", "Attention"),
    ROUTINES("routines", "Recurring"),
    HISTORY("history", "History"),
    SYSTEM("system", "System"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LifeOpsApp() {
    val navController = rememberNavController()

    Scaffold(
        bottomBar = { LifeOpsBottomBar(navController) },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.TODAY.route,
            // Consuming the insets stops each screen's own top bar adding them again.
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
        ) {
            composable(TopLevelDestination.TODAY.route) {
                TodayScreen()
            }
            composable(TopLevelDestination.ATTENTION.route) {
                // Reuses the same on-disk BriefingState the Today screen
                // reads (see TodayRepository) -- one load per screen visit
                // is cheap (a single SharedPreferences/DataStore read), so
                // no shared ViewModel/ok to keep these two screens
                // independent rather than wiring cross-screen state.
                var briefing by remember { mutableStateOf(BriefingState.empty()) }
                val context = LocalContext.current
                LaunchedEffect(Unit) {
                    briefing = TodayRepository.load(context).briefing
                }
                Scaffold(topBar = { TopAppBar(title = { Text("Attention") }) }) { inner ->
                    AttentionScreen(briefing = briefing, modifier = Modifier.padding(inner))
                }
            }
            composable(TopLevelDestination.ROUTINES.route) {
                RoutineListScreen(
                    onOpenRoutine = { id -> navController.navigate("routines/edit/$id") },
                    onNewRoutine = { navController.navigate("routines/edit/new") },
                )
            }
            composable(
                route = "routines/edit/{routineId}",
                arguments = listOf(navArgument("routineId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val arg = backStackEntry.arguments?.getString("routineId")
                RoutineEditScreen(
                    routineId = arg?.takeIf { it != "new" },
                    onSaved = { navController.popBackStack() },
                )
            }
            composable(TopLevelDestination.HISTORY.route) {
                HistoryScreen()
            }
            composable(TopLevelDestination.SYSTEM.route) {
                SystemScreen()
            }
        }
    }
}

@Composable
private fun LifeOpsBottomBar(navController: NavHostController) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination

    NavigationBar {
        TopLevelDestination.entries.forEach { destination ->
            NavigationBarItem(
                selected = currentRoute?.hierarchy?.any { it.route == destination.route } == true,
                onClick = {
                    navController.navigate(destination.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = { Icon(iconFor(destination), contentDescription = null) },
                label = { Text(destination.label) },
            )
        }
    }
}

private fun iconFor(destination: TopLevelDestination): ImageVector = when (destination) {
    TopLevelDestination.TODAY -> Icons.Default.DateRange
    TopLevelDestination.ATTENTION -> Icons.Default.Warning
    TopLevelDestination.ROUTINES -> Icons.Default.Refresh
    TopLevelDestination.HISTORY -> Icons.AutoMirrored.Filled.List
    TopLevelDestination.SYSTEM -> Icons.Default.Settings
}
