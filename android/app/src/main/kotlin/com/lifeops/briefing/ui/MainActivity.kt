package com.lifeops.briefing.ui

import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.cleanTag
import androidx.compose.runtime.CompositionLocalProvider
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.LifeOpsComputeWorker
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.ui.res.painterResource
import com.lifeops.briefing.R
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.lifeops.briefing.FirstRun
import kotlinx.coroutines.Dispatchers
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

private const val WHILE_VISIBLE_MS = 30_000L

private const val EXTRA_TASK = "com.lifeops.briefing.TASK"

/** Opens one task's screen, over whatever the app was showing. */
internal fun openTaskIntent(context: Context, id: String): Intent = Intent(context, MainActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    .putExtra(EXTRA_TASK, id)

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
        // Only when first opened: a rotation keeps the screen it is on.
        val open = if (savedInstanceState == null) intent?.getStringExtra(EXTRA_TASK) else null
        setContent {
            val dark = ThemePref.isDark()
            // The system bar icons follow the chosen theme, not only the system's.
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            LifeOpsTheme(darkTheme = dark) {
                val context = LocalContext.current
                // Only a first start has to make the database before it knows.
                val made = remember { getDatabasePath(LifeOpsDatabase.DATABASE_NAME).exists() }
                var setup by remember { mutableStateOf(if (made) FirstRun.pending(context) else null) }
                LaunchedEffect(Unit) {
                    if (setup == null) setup = withContext(Dispatchers.IO) { FirstRun.pending(context.applicationContext) }
                }
                when (setup) {
                    true -> SetupScreen { setup = false }
                    false -> ProvidePhoneCosts { LifeOpsApp(open) }
                    null -> {}
                }
            }
        }
    }
}

private enum class TopLevelDestination(val route: String, val label: String) {
    TODAY("today", "Today"),
    TASKS("tasks", "Tasks"),
    CALENDAR("calendar", "Calendar"),
    ROUTINES("routines", "Routines"),
    HISTORY("history", "History"),
    SYSTEM("system", "Settings"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LifeOpsApp(open: String?) {
    val navController = rememberNavController()
    // Where the setting behind a "short" verdict is.
    val openLimit = { limit: Limit ->
        navController.navigate(when (limit) {
            Limit.Events -> TopLevelDestination.CALENDAR.route
            Limit.DailyMax -> "hours/max"
            Limit.DayOff -> "hours/off"
            // A task's own typed hours have no set to open.
            is Limit.Hours -> "hours/" + Uri.encode(limit.ids.firstOrNull() ?: "list")
        })
    }

    var viewKey by rememberSaveable { mutableStateOf(TaskView.All.key) }
    val view = TaskView.of(viewKey)
    val onView = { chosen: TaskView -> viewKey = chosen.key }

    val tags = rememberPhoneTags()
    var editingTags by rememberSaveable { mutableStateOf(false) }
    CompositionLocalProvider(LocalTags provides tags.tags) {
    if (editingTags) tags.Dialog({ action ->
        // The page on show follows its tag.
        val shown = (view as? TaskView.Named)?.name
        if (action is TagAction.Change && action.name == shown) {
            viewKey = TaskView.Named(cleanTag(action.newName) ?: action.name).key
        }
        if (action is TagAction.Delete && action.name == shown) viewKey = TaskView.All.key
    }) { editingTags = false }
    Scaffold(
        bottomBar = { LifeOpsBottomBar(navController) { viewKey = TaskView.All.key } },
        snackbarHost = { AddedBar() },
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
                Box(Modifier.fillMaxSize()) {
                    TodayScreen(
                        onOpenTask = { id -> navController.navigate("task/${Uri.encode(id)}") },
                        onOpenRoutine = { id -> navController.navigate("routines/edit/${Uri.encode(id)}") },
                        onOpenSettings = { navController.navigate(TopLevelDestination.SYSTEM.route) },
                        onOpenSystem = { navController.navigate("diagnostics") },
                    )
                    // Above the screen's own add button, as on Tasks.
                    MicButton(Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 84.dp))
                }
            }
            composable("hours/{at}", arguments = listOf(navArgument("at") { type = NavType.StringType })) { entry ->
                val context = LocalContext.current
                SettingsScreen(context,
                    onOpenSystem = { navController.navigate("diagnostics") },
                    onOpenRules = { navController.navigate("rules") },
                    hoursAt = entry.arguments?.getString("at"))
            }
            // Reached only through PartsEntry, which shows nothing until the screen is drawn.
            composable("parts/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                PhonePartsScreen(entry.arguments?.getString("id").orEmpty(),
                    onOpenTask = { navController.navigate("task/" + Uri.encode(it)) },
                    onBack = { navController.popBackStack() })
            }
            composable("task/{taskId}", arguments = listOf(navArgument("taskId") { type = NavType.StringType })) { entry ->
                LocalTasksScreen(open = entry.arguments?.getString("taskId"), onOpenParts = { navController.navigate("parts/" + Uri.encode(it)) }, onOpenLimit = openLimit, view = view, onView = onView,
                    onEditTags = { editingTags = true })
            }
            composable(TopLevelDestination.TASKS.route) {
                Box(Modifier.fillMaxSize()) {
                    LocalTasksScreen(onOpenParts = { navController.navigate("parts/" + Uri.encode(it)) },
                        onOpenLimit = openLimit, view = view, onView = onView,
                        onEditTags = { editingTags = true })
                    // Centred above the screen's own add button.
                    MicButton(Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 84.dp))
                }
            }
            composable(TopLevelDestination.CALENDAR.route) {
                CalendarScreen(onOpenLimit = openLimit)
            }
            composable("diagnostics") { SystemScreen() }
            composable(TopLevelDestination.ROUTINES.route) {
                RoutineListScreen(
                    onOpenRoutine = { id -> navController.navigate("routines/edit/$id") },
                    onNewRoutine = { navController.navigate("routines/edit/new") },
                    onOpenHistory = { navController.navigate("history") },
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
                SettingsScreen(context,
                    onOpenSystem = { navController.navigate("diagnostics") },
                    onOpenRules = { navController.navigate("rules") })
            }
            composable("rules") { RulesScreen() }
        }
        LaunchedEffect(Unit) {
            if (open != null) navController.navigate("task/${Uri.encode(open)}")
        }
    }
    }
}

/** One press and the app is listening. */
@Composable
private fun MicButton(modifier: Modifier) {
    val context = LocalContext.current
    SmallFloatingActionButton(onClick = { context.startActivity(Intent(context, VoiceActivity::class.java)) },
        modifier = modifier, containerColor = androidx.compose.material3.MaterialTheme.colorScheme.primary,
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onPrimary) {
        Icon(painterResource(R.drawable.ic_mic), contentDescription = "Speak")
    }
}

/** A tab always opens at its top level, never where it was left. */
private fun NavHostController.openTop(destination: TopLevelDestination) = navigate(destination.route) {
    popUpTo(graph.findStartDestination().id)
    launchSingleTop = true
}

@Composable
private fun LifeOpsBottomBar(navController: NavHostController, onTab: () -> Unit) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination

    Row(Modifier.fillMaxWidth().background(Signboard.Charcoal).navigationBarsPadding()) {
        TopLevelDestination.entries.filter { it in listOf(TopLevelDestination.TODAY, TopLevelDestination.TASKS, TopLevelDestination.CALENDAR, TopLevelDestination.ROUTINES, TopLevelDestination.SYSTEM) }.forEach { destination ->
            val selected = currentRoute?.hierarchy?.any { it.route == destination.route } == true
            Column(Modifier.weight(1f).selectable(selected = selected, role = Role.Tab) {
                onTab()
                navController.openTop(destination)
            }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(if (selected) Signboard.Yellow else Signboard.Charcoal))
                Text(destination.label, color = if (selected) Signboard.Yellow else Signboard.BoardMuted,
                    fontWeight = FontWeight.Bold, style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 17.dp))
            }
        }
    }
}
