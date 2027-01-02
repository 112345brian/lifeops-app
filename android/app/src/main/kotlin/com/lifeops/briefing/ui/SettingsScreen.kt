package com.lifeops.briefing.ui

import com.lifeops.briefing.routines.observeRoutines
import com.lifeops.briefing.ui.AboutMeSettings
import androidx.compose.material3.Checkbox
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.scheduling.summary
import com.lifeops.briefing.ComputerMoney
import com.lifeops.briefing.data.YnabCategoryBalance
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.RoutineSwitch
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.WidgetKeys
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.fetchYnabCategoryBalances
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.registerToken
import com.lifeops.briefing.rules.RuleStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

private val LOCAL_HTTP = Regex("""^http://(localhost|127\.0\.0\.1|\[::1\])(?=[:/]|$)""", RegexOption.IGNORE_CASE)

/**
 * The address to store for what was typed: blank stays blank, a bare host gets
 * https, and null for anything that would send a token unencrypted. Plain http
 * is kept for this device only.
 */
internal fun webAddress(typed: String): String? {
    val text = typed.trim()
    return when {
        text.isEmpty() -> ""
        "://" !in text -> "https://$text"
        text.startsWith("https://", ignoreCase = true) -> "https://" + text.substring(8)
        LOCAL_HTTP.containsMatchIn(text) -> text
        else -> null
    }
}

/** The pages behind the Settings list, each under the one Back returns to. */
internal enum class SettingsPage(val title: String, private val under: String? = "HOME") {
    HOME("Settings", null),
    COMPUTER("Computer"),
    YNAB("YNAB"),
    CATEGORIES("Spending categories", "YNAB"),
    FLOWSAVVY("FlowSavvy"),
    AI("AI"),
    PANEL("Web panel"),
    CALENDARS("Calendars"),
    DEVICE_CALENDARS("Shown calendars", "CALENDARS"),
    EVENTS("Events and tasks"),
    ROUTINES("Built-in routines", "EVENTS"),
    HOURS("Scheduling hours"),
    BRIEFING("Daily briefing"),
    APPEARANCE("Appearance"),
    ADVANCED("Advanced"),
    SCRIPTS("Script docs", "ADVANCED"),
    SETUP("Set up", "ADVANCED"),
    ;

    val parent: SettingsPage? get() = under?.let(::valueOf)
}

/** The list of settings pages; each row opens its page. */
@Composable
fun SettingsScreen(
    context: Context, onOpenSystem: (() -> Unit)? = null, onOpenRules: (() -> Unit)? = null,
    /** A limit to open the Hours page at: "max", "off" or a set's id. */
    hoursAt: String? = null,
) {
    var page by rememberSaveable { mutableStateOf(if (hoursAt == null) SettingsPage.HOME else SettingsPage.HOURS) }
    val back = { page = page.parent ?: SettingsPage.HOME }
    if (page != SettingsPage.HOME) BackHandler(onBack = back)
    // A whole screen with its own scroll and buttons.
    if (page == SettingsPage.SETUP) {
        SetupScreen(rerun = true) { page = SettingsPage.HOME }
        return
    }
    // Its own scroll position per page, so a page always opens at its top.
    key(page) {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            page.parent?.let {
                TextButton(onClick = back, modifier = Modifier.padding(start = 4.dp, top = 8.dp)) { Text("‹ ${it.title}") }
            }
            ScreenTitle(page.title)
            val open = { next: SettingsPage -> page = next }
            when (page) {
                SettingsPage.HOME -> SettingsHome(context, open)
                SettingsPage.ADVANCED -> AdvancedPage(context, open, onOpenSystem, onOpenRules)
                SettingsPage.PANEL -> WebPanelPage(context)
                SettingsPage.CALENDARS -> {
                    CalendarGroup(context) { open(SettingsPage.DEVICE_CALENDARS) }
                    ComingUpGroup(context)
                }
                SettingsPage.EVENTS -> EventsPage(context, open)
                SettingsPage.APPEARANCE -> Group {
                    ChoiceRow("Theme", ThemePref.Mode.entries.map { it to it.name }, ThemePref.mode) { ThemePref.set(context, it) }
                }
                SettingsPage.COMPUTER -> ComputerPage(context)
                SettingsPage.YNAB -> YnabPage(context, open)
                SettingsPage.CATEGORIES -> CategoriesPage(context)
                SettingsPage.FLOWSAVVY -> FlowSavvyPage(context)
                SettingsPage.AI -> AiPage(context)
                SettingsPage.BRIEFING -> DailyBriefingPage(context)
                SettingsPage.DEVICE_CALENDARS -> CalendarsPage(context)
                SettingsPage.HOURS -> HoursPage(context, hoursAt)
                SettingsPage.SCRIPTS -> ScriptDocs(Modifier.padding(horizontal = 16.dp))
                SettingsPage.ROUTINES -> Group { BuiltInRoutines(context) }
                SettingsPage.SETUP -> {}
            }
        }
    }
}

@Composable
private fun SettingsHome(context: Context, open: (SettingsPage) -> Unit) {
    val hours = rememberPlanningHours()
    val computer = if (PhoneCloud.isOn(context)) PhoneCloud.status(context) else "Not connected"
    val ynabFailed = context.getSharedPreferences(WidgetKeys.YNAB_REFRESH_PREFS_NAME, Context.MODE_PRIVATE)
        .getString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, null) == "error"
    val ynab = when {
        WidgetConfigStore.getYnabToken(context) == null ->
            if (computerCategories(context) == null) "Not connected" else "From computer"
        ynabFailed -> "Error"
        else -> "Connected"
    }
    val flowSavvy = if (flowSavvyConnected(context)) "Connected" else "Not connected"
    val panel = if (WidgetConfigStore.getBaseUrl(context).isNullOrBlank()) "Not set up" else "Set up"

    Group("Connections") {
        NavRow("Computer", computer) { open(SettingsPage.COMPUTER) }
        NavRow("YNAB", ynab) { open(SettingsPage.YNAB) }
        NavRow("FlowSavvy", flowSavvy) { open(SettingsPage.FLOWSAVVY) }
        NavRow("AI", aiSummary(context)) { open(SettingsPage.AI) }
        NavRow("Web panel", panel) { open(SettingsPage.PANEL) }
    }
    Group("Planning") {
        NavRow("Calendars", "") { open(SettingsPage.CALENDARS) }
        NavRow("Events and tasks", "") { open(SettingsPage.EVENTS) }
        NavRow("Scheduling hours", "", detail = hours.summary()) { open(SettingsPage.HOURS) }
    }
    Group("App") {
        NavRow("Daily briefing", "") { open(SettingsPage.BRIEFING) }
        NavRow("Scheduled widgets", "") {
            context.startActivity(Intent(context, com.lifeops.briefing.board.BoardEditorActivity::class.java))
        }
        NavRow("Appearance", ThemePref.mode.name) { open(SettingsPage.APPEARANCE) }
    }
    AlertsGroup(context)
    Group {
        NavRow("Advanced", "") { open(SettingsPage.ADVANCED) }
    }
}

@Composable
private fun AdvancedPage(
    context: Context,
    open: (SettingsPage) -> Unit,
    onOpenSystem: (() -> Unit)?,
    onOpenRules: (() -> Unit)?,
) {
    Group {
        NavRow("Set up again", "") { open(SettingsPage.SETUP) }
        NavRow("Script docs", "") { open(SettingsPage.SCRIPTS) }
        onOpenRules?.let { NavRow("Rules", if (RuleStore(context).script == null) "Default" else "Custom script", onClick = it) }
        onOpenSystem?.let { NavRow("Diagnostics", "", onClick = it) }
    }
}

@Composable
private fun EventsPage(context: Context, open: (SettingsPage) -> Unit) {
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    Group {
        val saved by remember(db) { db.observeRoutines() }.collectAsState(emptyList())
        val off = RoutineDefaults.ALL.count { default -> saved.firstOrNull { it.id == default.id }?.off == true }
        NavRow("Built-in routines", "${RoutineDefaults.ALL.size - off} of ${RoutineDefaults.ALL.size} on") {
            open(SettingsPage.ROUTINES)
        }
    }
    Group {
        val rows by remember(db) { db.hourSettingDao().observeAll() }.collectAsState(emptyList())
        val settings = rows.associate { it.key to it.value }
        val write: (Map<String, String>) -> Unit = { changes ->
            // Outlives the page, as "About me" is also saved on leaving it.
            CoroutineScope(Dispatchers.IO).launch { db.setHourSettings(changes); localTasksChanged(context.applicationContext) }
        }
        AboutMeSettings(settings, write, Modifier.padding(horizontal = 16.dp))
        TasteSettings(settings, write, Modifier.padding(horizontal = 16.dp))
    }
}

internal fun flowSavvyConnected(context: Context) =
    !WidgetConfigStore.getFlowSavvyBaseUrl(context).isNullOrBlank() &&
        !WidgetConfigStore.getFlowSavvyToken(context).isNullOrBlank()

/** What a new or changed connection sets going. */
internal fun connectionChanged(context: Context) {
    val app = context.applicationContext
    LifeOpsComputeWorker.enqueueOnce(app)
    // Register the current FCM token now too -- covers Settings being
    // configured after BriefingFcmService.onNewToken already fired.
    CoroutineScope(Dispatchers.IO).launch {
        currentFcmToken()?.let { registerToken(app, it) }
    }
}

/** This phone's notification token, or null when Android cannot give one now. */
internal suspend fun currentFcmToken(): String? = try {
    withTimeoutOrNull(FCM_TOKEN_TIMEOUT_MS) { FirebaseMessaging.getInstance().token.await() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

private const val FCM_TOKEN_TIMEOUT_MS = 15_000L

@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    secret: Boolean = false,
    help: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        supportingText = help?.let { { Text(it) } },
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboard,
            autoCorrectEnabled = false,
        ),
        trailingIcon = if (secret) {
            { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } }
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Ticked categories count as spending money. The names come from YNAB itself
 * (a read-only request), so nothing has to be typed or spelled correctly. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryPicker(
    token: String,
    budget: String,
    selected: List<String>,
    /** The categories the computer read, listed when there is no token here. */
    computer: List<YnabCategoryBalance>,
    onChange: (List<String>) -> Unit,
) {
    var fromYnab by remember { mutableStateOf(computer.map { it.name }) }
    var left by remember { mutableStateOf(computer.associate { it.name to it.dollars }) }
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }

    // Keyed on the attempt, not on the token, so typing one does not send a
    // request per keystroke.
    LaunchedEffect(attempt) {
        if (token.isBlank()) return@LaunchedEffect
        message = "Loading categories from YNAB"
        message = try {
            val balances = withContext(Dispatchers.IO) { fetchYnabCategoryBalances(token, budget.ifBlank { "last-used" }) }
            fromYnab = balances.map { it.name }
            left = balances.associate { it.name to it.dollars }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't load categories from YNAB."
        }
    }

    if (left.isNotEmpty()) {
        val total = left.entries.filter { entry -> selected.any { it.equals(entry.key, ignoreCase = true) } }.sumOf { it.value }
        Surface(color = signColor(), contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Left to spend", style = MaterialTheme.typography.bodySmall)
                Text(formatMoney(total), style = MaterialTheme.typography.headlineMedium)
            }
        }
    }
    Column(Modifier.padding(16.dp)) {
        // Saved names YNAB did not return stay listed so they can be unticked.
        val names = fromYnab + selected.filter { name -> fromYnab.none { it.equals(name, ignoreCase = true) } }
        Column(Modifier.padding(top = 8.dp)) {
            names.distinct().forEach { name ->
                val on = selected.any { it.equals(name, ignoreCase = true) }
                Row(Modifier.fillMaxWidth().toggleable(value = on, role = Role.Checkbox, onValueChange = {
                    onChange(if (on) selected.filterNot { it.equals(name, ignoreCase = true) } else selected + name)
                }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, onCheckedChange = null)
                    Text(name, Modifier.weight(1f).padding(start = 12.dp), fontWeight = FontWeight.Bold)
                    left[name]?.let { Text(formatMoney(it), fontWeight = FontWeight.Bold) }
                }
                HorizontalDivider(thickness = 1.dp)
            }
        }
        val note = message
            ?: if (token.isBlank() && computer.isEmpty()) "Add your YNAB token to list every category."
            else if (selected.isEmpty()) "With none ticked, the default categories are used."
            else null
        note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (token.isNotBlank()) {
            TextButton(onClick = { attempt++ }) { Text("Reload categories") }
        }
    }
}

/** One checkbox for each built-in routine; unticked is switched off. */
@Composable
private fun BuiltInRoutines(context: Context) {
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val saved by remember(db) { db.observeRoutines() }.collectAsState(emptyList())
    RoutineDefaults.ALL.forEach { default ->
        val routine = saved.firstOrNull { it.id == default.id } ?: default
        val on = !routine.off
        Row(
            Modifier.fillMaxWidth().toggleable(value = on, role = Role.Checkbox) { value ->
                val app = context.applicationContext
                // Outlives the screen: leaving Settings must not leave it half switched.
                CoroutineScope(Dispatchers.IO).launch { RoutineSwitch.set(app, db, default.id, value) }
            }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(on, onCheckedChange = null)
            Text(routine.title, Modifier.padding(start = 12.dp), fontWeight = FontWeight.Bold)
        }
    }
}

internal fun hasBackgroundLocation(context: Context): Boolean = hasLocation(context) &&
    (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
        PackageManager.PERMISSION_GRANTED)

internal fun hasLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

/** Small await() for a Firebase Task, avoiding a dependency on
 * kotlinx-coroutines-play-services for one call. */
private suspend fun <T> com.google.android.gms.tasks.Task<T>.await(): T =
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resumeWith(Result.success(it)) }
        addOnFailureListener { cont.resumeWith(Result.failure(it)) }
    }
