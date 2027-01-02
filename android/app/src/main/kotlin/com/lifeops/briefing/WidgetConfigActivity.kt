package com.lifeops.briefing

import com.lifeops.briefing.scheduling.DueBadges
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.MoneyDisplayMode
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.rules.RuleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Per-widget-instance display customization screen -- Android's standard
 * AppWidget "configure" activity, launched by the App Widget host whenever
 * this widget is added or the user re-opens its configuration (see
 * android:configure on briefing_widget_info.xml + the
 * ACTION_APPWIDGET_CONFIGURE intent-filter in AndroidManifest.xml). Follows
 * the required contract: RESULT_CANCELED is set immediately so backing out
 * mid-configuration doesn't leave a half-placed widget behind; RESULT_OK is
 * only set once the user actually saves.
 *
 * Persists to the same per-GlanceId Glance Preferences DataStore
 * BriefingState/NextTasksState already use (WidgetKeys.DISPLAY_CONFIG_JSON)
 * -- not the separate global WidgetConfigStore (that's for the secret
 * panel URL/token, shared across every instance; this is per-instance
 * display preference, non-secret). */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // targetSdk 35+ forces edge-to-edge drawing regardless of this call,
        // but without it Compose's WindowInsets composition locals never got
        // real dispatched values here -- navigationBarsPadding() rendered as
        // 0dp even with this set (confirmed 2026-07-13 on a real Samsung
        // device: the Save button still sat directly under/behind the
        // 3-button nav bar's icons after adding navigationBarsPadding()).
        // navBarHeightDp() reads the platform view insets instead, so the
        // bottom action row still clears the system navigation area.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Must happen before any UI work -- if the user backs out without
        // saving, the App Widget host must not add the widget.
        setResult(Activity.RESULT_CANCELED)

        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        actionBar?.hide()
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        // Which provider (BriefingWidgetReceiver vs. a single-stat preset
        // like GymWidgetReceiver) placed this instance -- determines what
        // this screen should show pre-selected before anything's been saved.
        val providerClassName = AppWidgetManager.getInstance(this)
            .getAppWidgetInfo(appWidgetId)?.provider?.className
        val presetDefault = WidgetPresets.defaultConfigFor(providerClassName)

        setContent {
            // Same story as the nav bar: Compose's own insets read 0 here, so
            // the status bar height comes from the platform resource.
            val statusBarHeightDp = remember {
                val id = resources.getIdentifier("status_bar_height", "dimen", "android")
                (if (id > 0) resources.getDimension(id) / resources.displayMetrics.density else 24f).dp
            }
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !dark
            }
            var navBarHeightDp by remember { mutableStateOf(navigationBarHeightDp()) }
            DisposableEffect(Unit) {
                val decorView = window.decorView
                // One-shot: only the first dispatch is needed to capture the
                // real nav bar height, so the listener unregisters itself
                // immediately instead of staying live for the Activity's
                // whole lifetime and recomposing on every unrelated insets
                // change (keyboard, rotation, etc).
                ViewCompat.setOnApplyWindowInsetsListener(decorView) { view, insets ->
                    val px = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    navBarHeightDp = (px / view.resources.displayMetrics.density).dp
                    ViewCompat.setOnApplyWindowInsetsListener(decorView, null)
                    insets
                }
                ViewCompat.requestApplyInsets(decorView)
                onDispose {
                    ViewCompat.setOnApplyWindowInsetsListener(decorView, null)
                }
            }
            com.lifeops.briefing.ui.LifeOpsTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.padding(top = statusBarHeightDp)) { WidgetConfigScreen(
                        loadInitial = { loadInitialState(appWidgetId, glanceId, presetDefault) },
                        onSave = { config -> saveAndFinish(appWidgetId, glanceId, config) },
                        navBarHeightDp = navBarHeightDp,
                        providerClassName = providerClassName,
                    ) }
                }
            }
        }
    }

    /** One DataStore read for everything the config screen needs: the
     * persisted display config (or [fallback] if none saved yet), and the
     * currently-persisted briefing/next-tasks snapshot (feeds [WidgetPreview]
     * real data when available). */
    private suspend fun loadInitialState(
        appWidgetId: Int,
        glanceId: GlanceId,
        fallback: WidgetDisplayConfig,
    ): ConfigScreenData {
        val prefs = getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId)
        val configJson = prefs[WidgetKeys.DISPLAY_CONFIG_JSON]
        val config = try {
            if (configJson != null) WidgetDisplayConfig.fromJson(configJson) else fallback
        } catch (e: org.json.JSONException) {
            fallback
        }
        val stored = BriefingStore.read(this)
        val routines = LifeOpsDatabase.getInstance(this).routineDao().getAll()
        val off = routines.filter { it.off }.map { it.id }.toSet()
        return ConfigScreenData(
            config, stored.briefing?.withoutRoutines(off), stored.nextTasks?.withoutRoutines(off),
            socialCadence(routines), RuleStore(this).labels,
            phoneDueBadges(LifeOpsDatabase.getInstance(this).ownedTaskDao().getAll(), stored.nextTasks,
                planningHours(this), upcomingBusy(this)),
        )
    }

    private suspend fun saveAndFinish(appWidgetId: Int, glanceId: GlanceId, config: WidgetDisplayConfig) {
        updateAppWidgetState(this, glanceId) { prefs ->
            prefs[WidgetKeys.DISPLAY_CONFIG_JSON] = config.toJson()
        }
        if (config.moneyDisplayMode == MoneyDisplayMode.YNAB_CURRENT || config.ynabCategoryName.isNotBlank()) {
            enqueueForcedYnabRefresh(this)
        }
        // Read the headlines now if the news cell was just turned on.
        if (config.showsHeadline) LifeOpsComputeWorker.enqueueOnce(this)
        BriefingWidget().update(this, glanceId)
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }
}

/** Bundles everything WidgetConfigScreen needs from one DataStore read: the
 * config to seed the form with, and the real persisted state/next-tasks
 * (nullable -- a freshly-placed widget has neither yet) [WidgetPreview]
 * renders live data from when available. */
private data class ConfigScreenData(
    val config: WidgetDisplayConfig,
    val state: BriefingState?,
    val nextTasks: NextTasksState?,
    val cadence: SocialCadence,
    val ruleLabels: Map<String, String>,
    val badges: DueBadges,
)

private fun sectionLabel(section: WidgetSection): String = when (section) {
    WidgetSection.SEVERITY_DOTS -> "Severity dots"
    WidgetSection.GYM_RING -> "Gym ring"
    WidgetSection.MONEY_TILE -> "Money tile"
    WidgetSection.COURSEWORK_TILE -> "Coursework tile"
    WidgetSection.BRIEFING_PARAGRAPH -> "Briefing text"
    WidgetSection.TODAY_EVENTS -> "Today's events"
    WidgetSection.UP_NEXT -> "Up next tasks"
    WidgetSection.WEATHER -> "Weather"
    WidgetSection.SLEEP_TILE -> "Sleep tile"
    WidgetSection.SOCIAL -> "Social (partner/friends)"
    WidgetSection.NOTABLE_EVENTS -> "Notable events"
    WidgetSection.NEWS -> "Top headline"
}

private fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    val mutable = toMutableList()
    val item = mutable.removeAt(from)
    mutable.add(to, item)
    return mutable
}

/** Reads the 3-button/gesture nav bar's real height from the platform view
 * insets, in dp -- see the [WidgetConfigActivity.onCreate] comment for why
 * this exists instead of Compose's own navigationBarsPadding(). Falls back
 * to 0dp when insets have not been dispatched yet or there is no persistent
 * navigation area. */
private fun Activity.navigationBarHeightDp(): Dp {
    val insets = ViewCompat.getRootWindowInsets(window.decorView)
    val px = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
    return (px / resources.displayMetrics.density).dp
}

// Same package as BriefingWidget.kt -- reuses its MAX_TASKS_HARD_CEILING
// directly rather than a second hand-copied literal, so this slider can't
// drift from the real ceiling and let a user pick a value that
// allocateDynamicListCounts silently clamps back down.
private val MAX_TASKS_SLIDER_MAX = MAX_TASKS_HARD_CEILING.toFloat()
private val MAX_TASKS_SLIDER_STEPS = MAX_TASKS_HARD_CEILING - 2 // 1..N inclusive, N-2 intermediate steps

@Composable
private fun WidgetConfigScreen(
    loadInitial: suspend () -> ConfigScreenData,
    onSave: suspend (WidgetDisplayConfig) -> Unit,
    navBarHeightDp: Dp,
    providerClassName: String?,
) {
    var initial by remember { mutableStateOf<ConfigScreenData?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        initial = loadInitial()
    }

    val loaded = initial
    if (loaded == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    var order by remember { mutableStateOf(loaded.config.sectionOrder) }
    var hidden by remember { mutableStateOf(loaded.config.hiddenSections) }
    var scale by remember { mutableFloatStateOf(loaded.config.scale) }
    var maxTasksAuto by remember { mutableStateOf(loaded.config.maxTasksOverride == null) }
    var maxTasksValue by remember { mutableFloatStateOf((loaded.config.maxTasksOverride ?: 3).toFloat()) }
    var moneyAppPackage by remember { mutableStateOf(loaded.config.moneyAppPackage) }
    var gymAppPackage by remember { mutableStateOf(loaded.config.gymAppPackage) }
    var weatherAppPackage by remember { mutableStateOf(loaded.config.weatherAppPackage) }
    var moneyDisplayMode by remember { mutableStateOf(loaded.config.moneyDisplayMode) }
    val configContext = LocalContext.current
    val hasMoney = remember { ComputerMoney.available(configContext) }
    var ynabCategoryName by remember { mutableStateOf(loaded.config.ynabCategoryName) }
    val context = LocalContext.current
    // queryLauncherActivities scans every installed app's launcher activity
    // -- on a phone with 100+ apps that's real synchronous PackageManager
    // work, so it runs off the composition/main thread via LaunchedEffect
    // instead of blocking the config screen's first frame (remember { } by
    // itself only skips re-running on recomposition, not on screen entry).
    var installedApps by remember { mutableStateOf<List<AppChoice>>(emptyList()) }
    LaunchedEffect(Unit) {
        installedApps = withContext(Dispatchers.IO) { launchableApps(context) }
    }
    val moneyApps = remember(installedApps) {
        appChoicesWithDefault("YNAB", WidgetDisplayConfig.DEFAULT_MONEY_APP_PACKAGE, installedApps)
    }
    val gymApps = remember(installedApps) {
        appChoicesWithDefault("24GO", WidgetDisplayConfig.DEFAULT_GYM_APP_PACKAGE, installedApps)
    }

    // Save lives in a Scaffold bottomBar, not as the last item in the
    // scrolling content -- on a long section list it used to be scrolled
    // out of reach until you happened to keep scrolling past everything
    // else; now it's always one tap away regardless of scroll position.
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            // Scaffold's bottomBar isn't automatically padded above the
            // system nav bar/gesture bar -- targetSdk 35+ enforces
            // edge-to-edge by default, so without this the Save button
            // rendered right underneath the 3-button nav bar's Home
            // button, unreachable. navBarHeightDp is read from platform view
            // insets (see [navigationBarHeightDp]), not from Compose's own
            // WindowInsets -- navigationBarsPadding() measured 0dp here even
            // after enabling edge-to-edge (confirmed
            // 2026-07-13 on a real Samsung device: the button still
            // rendered directly behind the nav bar's icons).
            Surface(
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.padding(bottom = navBarHeightDp),
            ) {
                Button(
                    onClick = {
                        val config = WidgetDisplayConfig(
                            sectionOrder = order,
                            hiddenSections = hidden,
                            scale = scale,
                            maxTasksOverride = if (maxTasksAuto) null else maxTasksValue.toInt(),
                            moneyAppPackage = moneyAppPackage.trim(),
                            gymAppPackage = gymAppPackage.trim(),
                            weatherAppPackage = weatherAppPackage.trim(),
                            moneyDisplayMode = moneyDisplayMode,
                            ynabCategoryName = ynabCategoryName.trim()
                                .ifBlank { WidgetDisplayConfig.DEFAULT_YNAB_CATEGORY_NAME },
                            // Not user-toggleable from this screen -- carried
                            // through unchanged from whatever was loaded, so
                            // saving a "LifeOps Combo" instance's config
                            // (even just to force a redraw, see
                            // android/CLAUDE.md) doesn't silently revert it
                            // back to the generic section-by-section layout.
                            comboGrid = loaded.config.comboGrid,
                            // Same "not user-toggleable, carried through
                            // unchanged" reasoning as comboGrid immediately
                            // above -- a Strip/Strip Tall instance's Save
                            // must not silently revert it to the generic
                            // combo-grid renderer.
                            stripLayout = loaded.config.stripLayout,
                        )
                        // rememberCoroutineScope, not GlobalScope -- tied to
                        // this composable's lifecycle so it can't leak past
                        // the screen being torn down mid-save.
                        scope.launch { onSave(config) }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Text("Save")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = "Widget setup", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold)

            ConfigCard(title = "Preview") {
                val shown = loaded.config.copy(
                    sectionOrder = order, scale = scale,
                    hiddenSections = if (hasMoney) hidden else hidden + WidgetSection.MONEY_TILE,
                    moneyDisplayMode = moneyDisplayMode, ynabCategoryName = ynabCategoryName,
                )
                if (loaded.config.comboGrid) {
                    ComboGridPreview(loaded.state, loaded.nextTasks, shown, loaded.cadence, loaded.ruleLabels,
                        shape = when (providerClassName) {
                            StripWidgetReceiver::class.java.name -> ComboShape.STRIP
                            StripTallWidgetReceiver::class.java.name -> ComboShape.STRIP_TALL
                            else -> ComboShape.SQUARE
                        }, badges = loaded.badges)
                } else {
                    WidgetPreview(loaded.state, loaded.nextTasks, shown, loaded.cadence, loaded.ruleLabels,
                        loaded.badges)
                }
            }

            ConfigCard(
                title = "Sections",
                subtitle = if (loaded.config.comboGrid) {
                    if (hasMoney) "Compact combo prioritizes what is coming, Weather, and YNAB."
                        else "Compact combo prioritizes what is coming, Weather, and Gym."
                } else {
                    "Toggle on/off, reorder with the arrows."
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    order.forEachIndexed { index, section ->
                        if (loaded.config.comboGrid && section !in WidgetDisplayConfig.COMBO_GRID_SUPPORTED_SECTIONS) {
                            return@forEachIndexed
                        }
                        if (!hasMoney && section == WidgetSection.MONEY_TILE) return@forEachIndexed
                        if ((!loaded.config.comboGrid || loaded.config.stripLayout) && section == WidgetSection.NEWS) {
                            return@forEachIndexed
                        }
                        if (index > 0) HorizontalDivider()
                        SectionRow(
                            label = sectionLabel(section),
                            enabled = section !in hidden,
                            onToggle = { checked ->
                                if (checked && section == WidgetSection.NEWS) {
                                    order = WidgetDisplayConfig.withNewsUp(order, hidden)
                                }
                                hidden = if (checked) hidden - section else hidden + section
                            },
                            onMoveUp = { order = order.moved(index, index - 1) },
                            onMoveDown = { order = order.moved(index, index + 1) },
                            moveUpEnabled = index > 0,
                            moveDownEnabled = index < order.lastIndex,
                        )
                    }
                }
            }

            ConfigCard(title = "Font & icon size", subtitle = "${"%.2f".format(scale)}x") {
                Slider(value = scale, onValueChange = { scale = it },
                    valueRange = WidgetDisplayConfig.MIN_SCALE..WidgetDisplayConfig.MAX_SCALE)
            }

            if (hasMoney) {
                ConfigCard(title = "Money display", subtitle = moneyDisplayMode.label()) {
                    MoneyDisplayModeRow(selected = moneyDisplayMode, onSelected = { moneyDisplayMode = it })
                }

                ConfigCard(title = "YNAB category", subtitle = ynabCategoryName) {
                    YnabCategoryPickerRow(
                        selected = ynabCategoryName,
                        categories = (loaded.state ?: SAMPLE_STATE).ynabCategoryBalances.map { it.name },
                        onSelected = { ynabCategoryName = it },
                    )
                }
            }

            ConfigCard(title = "Tap targets", subtitle = "Choose what each tile opens.") {
                if (hasMoney) {
                    AppPickerRow(
                        title = "Money",
                        selectedPackage = moneyAppPackage,
                        choices = moneyApps,
                        onSelected = { moneyAppPackage = it },
                        allowPanel = true,
                    )
                }
                AppPickerRow(
                    title = "Gym",
                    selectedPackage = gymAppPackage,
                    choices = gymApps,
                    onSelected = { gymAppPackage = it },
                    allowPanel = true,
                )
                AppPickerRow(
                    title = "Weather",
                    selectedPackage = weatherAppPackage,
                    choices = installedApps,
                    onSelected = { weatherAppPackage = it },
                    allowDefault = true,
                    defaultLabel = "weather.gov",
                    allowPanel = true,
                )
            }

            if (!loaded.config.comboGrid) {
                ConfigCard(title = "Task list") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "Auto-size to the widget's placed height", modifier = Modifier.weight(1f))
                        Switch(checked = maxTasksAuto, onCheckedChange = { maxTasksAuto = it })
                    }
                    if (!maxTasksAuto) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(text = "Max tasks shown: ${maxTasksValue.toInt()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(
                            value = maxTasksValue,
                            onValueChange = { maxTasksValue = it },
                            valueRange = 1f..MAX_TASKS_SLIDER_MAX,
                            steps = MAX_TASKS_SLIDER_STEPS,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** One card, consistent title/subtitle/content styling and spacing --
 * every section of the screen (Preview/Sections/Font/Task list) wraps in
 * one of these instead of being loose Text+content siblings directly on
 * the page background, which read as an unstyled form rather than a
 * designed screen (confirmed 2026-07-13). */
@Composable
private fun ConfigCard(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) {
                    Text(text = subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

private data class AppChoice(val label: String, val packageName: String)

private fun appChoicesWithDefault(
    defaultLabel: String,
    defaultPackage: String,
    installedApps: List<AppChoice>,
): List<AppChoice> {
    return (listOf(AppChoice(defaultLabel, defaultPackage)) + installedApps)
        .distinctBy { it.packageName }
}

private fun launchableApps(context: Context): List<AppChoice> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = context.packageManager.queryLauncherActivities(intent)
    return resolved
        .mapNotNull { info ->
            val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
            AppChoice(info.loadLabel(context.packageManager).toString(), packageName)
        }
        .distinctBy { it.packageName }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}

private fun PackageManager.queryLauncherActivities(intent: Intent): List<ResolveInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        queryIntentActivities(intent, 0)
    }

@Composable
private fun AppPickerRow(
    title: String,
    selectedPackage: String,
    choices: List<AppChoice>,
    onSelected: (String) -> Unit,
    allowDefault: Boolean = false,
    defaultLabel: String = "Default",
    allowPanel: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val selectedLabel = when {
        WidgetDisplayConfig.isPanelTarget(selectedPackage) -> "LifeOps panel"
        selectedPackage.isBlank() -> defaultLabel
        else -> choices.firstOrNull { it.packageName == selectedPackage }?.label ?: selectedPackage
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontWeight = FontWeight.SemiBold)
            Text(
                text = selectedLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = { open = true }) {
            Text("Choose")
        }
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Open $title with") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(360.dp)) {
                    if (allowPanel) {
                        item {
                            TextButton(
                                onClick = {
                                    onSelected(WidgetDisplayConfig.TAP_TARGET_PANEL)
                                    open = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("LifeOps panel")
                            }
                        }
                    }
                    if (allowDefault) {
                        item {
                            TextButton(
                                onClick = {
                                    onSelected("")
                                    open = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(defaultLabel)
                            }
                        }
                    }
                    items(choices) { app ->
                        TextButton(
                            onClick = {
                                onSelected(app.packageName)
                                open = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(app.label)
                                Text(
                                    app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun MoneyDisplayMode.label(): String = when (this) {
    MoneyDisplayMode.YNAB_CURRENT -> "Current YNAB"
    MoneyDisplayMode.TODAY -> "Today"
    MoneyDisplayMode.PROJECTED -> "Projected"
}

private fun MoneyDisplayMode.description(): String = when (this) {
    MoneyDisplayMode.YNAB_CURRENT -> "Raw category balance"
    MoneyDisplayMode.TODAY -> "Earmarked for today"
    MoneyDisplayMode.PROJECTED -> "After planned spending"
}

@Composable
private fun YnabCategoryPickerRow(selected: String, categories: List<String>, onSelected: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val choices = (listOf(WidgetDisplayConfig.DEFAULT_YNAB_CATEGORY_NAME) + categories)
        .distinctBy { it.lowercase() }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = selected.ifBlank { WidgetDisplayConfig.DEFAULT_YNAB_CATEGORY_NAME }, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (categories.isEmpty()) {
                    "Save YNAB token in app settings, then refresh."
                } else {
                    "Fetched locally from YNAB"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = { open = true }) {
            Text("Choose")
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("YNAB category") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(360.dp)) {
                    items(choices) { category ->
                        TextButton(
                            onClick = {
                                onSelected(category)
                                open = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(category)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun MoneyDisplayModeRow(selected: MoneyDisplayMode, onSelected: (MoneyDisplayMode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MoneyDisplayMode.entries.forEach { mode ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = mode.label(), fontWeight = FontWeight.SemiBold)
                    Text(
                        text = mode.description(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (mode == selected) {
                    Button(onClick = { onSelected(mode) }) {
                        Text("Selected")
                    }
                } else {
                    TextButton(onClick = { onSelected(mode) }) {
                        Text("Use")
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionRow(
    label: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    moveUpEnabled: Boolean,
    moveDownEnabled: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        IconButton(onClick = onMoveUp, enabled = moveUpEnabled, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up",
                tint = if (moveUpEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outlineVariant)
        }
        IconButton(onClick = onMoveDown, enabled = moveDownEnabled, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down",
                tint = if (moveDownEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outlineVariant)
        }
        Spacer(modifier = Modifier.width(4.dp))
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}
