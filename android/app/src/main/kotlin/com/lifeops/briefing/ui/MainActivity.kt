package com.lifeops.briefing.ui

import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.rules.RoutineRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.TaskSync
import com.lifeops.briefing.data.LifeOpsDatabase
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.lifeops.briefing.data.BriefingState

private const val WHILE_VISIBLE_MS = 30_000L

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
    /** On opening, and after each change to a local task. */
    private fun syncTasksWhileOpen() {
        // While on screen: the computer's changes and answers, without waiting for a tick.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    PhoneAsks.refresh(applicationContext)
                    delay(WHILE_VISIBLE_MS)
                    withContext(NonCancellable) { TaskSync.syncIfConfigured(applicationContext) }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LifeOpsDatabase.getInstance(this@MainActivity).ownedTaskDao().observeAll().collectLatest {
                    delay(1_000)
                    // The sync's own writes restart this block; let it finish.
                    withContext(NonCancellable) { TaskSync.syncIfConfigured(applicationContext) }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Background sync and reminders need no widget; a repeat call changes nothing.
        LifeOpsComputeWorker.schedulePeriodic(applicationContext)
        // Match system icons to the same system appearance used by LifeOpsTheme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        ThemePref.load(this)
        com.lifeops.briefing.Reminders.requestPermissionOnce(this)
        syncTasksWhileOpen()
        setContent {
            val dark = ThemePref.isDark()
            // The system bar icons follow the chosen theme, not only the system's.
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            LifeOpsTheme(darkTheme = dark) {
                LifeOpsApp()
            }
        }
    }
}

private enum class TopLevelDestination(val route: String, val label: String) {
    TODAY("today", "Today"),
    TASKS("tasks", "Tasks"),
    ATTENTION("attention", "Attention"),
    ROUTINES("routines", "Routines"),
    HISTORY("history", "History"),
    SYSTEM("system", "Settings"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LifeOpsApp() {
    val navController = rememberNavController()

    Scaffold(
        bottomBar = { LifeOpsBottomBar(navController) },
        // Each screen handles the status bar, so Today's sign can reach the top.
        contentWindowInsets = WindowInsets(0),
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
            composable(TopLevelDestination.TASKS.route) { LocalTasksScreen() }
            composable("diagnostics") { SystemScreen() }
            composable(TopLevelDestination.ATTENTION.route) {
                // Reuses the same on-disk BriefingState the Today screen
                // reads (see TodayRepository) -- one load per screen visit
                // is cheap (a single SharedPreferences/DataStore read), so
                // no shared ViewModel/ok to keep these two screens
                // independent rather than wiring cross-screen state.
                var briefing by remember { mutableStateOf(BriefingState.empty()) }
                val context = LocalContext.current
                LaunchedEffect(Unit) {
                    val loaded = TodayRepository.load(context).briefing
                    briefing = loaded.quietFor(withContext(Dispatchers.IO) { RoutineRules.load(context).first })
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
                val context = LocalContext.current
                SettingsScreen(context, onClose = { navController.navigate("today") },
                    onOpenRoutine = { id -> navController.navigate("routines/edit/$id") },
                    onOpenAttention = { navController.navigate("attention") },
                    onOpenHistory = { navController.navigate("history") },
                    onOpenSystem = { navController.navigate("diagnostics") },
                    onOpenRules = { navController.navigate("rules") })
            }
            composable("rules") { RulesScreen() }
        }
    }
}

@Composable
private fun LifeOpsBottomBar(navController: NavHostController) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination

    Row(Modifier.fillMaxWidth().background(Signboard.Charcoal).navigationBarsPadding()) {
        TopLevelDestination.entries.filter { it in listOf(TopLevelDestination.TODAY, TopLevelDestination.TASKS, TopLevelDestination.ROUTINES, TopLevelDestination.SYSTEM) }.forEach { destination ->
            val selected = currentRoute?.hierarchy?.any { it.route == destination.route } == true
            Column(Modifier.weight(1f).selectable(selected = selected, role = Role.Tab) {
                navController.navigate(destination.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(if (selected) Signboard.Yellow else Signboard.Charcoal))
                Text(destination.label, color = if (selected) Signboard.Yellow else Signboard.BoardMuted,
                    fontWeight = FontWeight.Bold, style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 17.dp))
            }
        }
    }
}
private fun iconFor(destination: TopLevelDestination): ImageVector = when (destination) {
    TopLevelDestination.TASKS -> Icons.AutoMirrored.Filled.List
    TopLevelDestination.TODAY -> Icons.Default.DateRange
    TopLevelDestination.ATTENTION -> Icons.Default.Warning
    TopLevelDestination.ROUTINES -> Icons.Default.Refresh
    TopLevelDestination.HISTORY -> Icons.AutoMirrored.Filled.List
    TopLevelDestination.SYSTEM -> Icons.Default.Settings
}


