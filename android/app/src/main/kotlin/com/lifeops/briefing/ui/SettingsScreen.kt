package com.lifeops.briefing.ui

import android.os.Build
import kotlinx.coroutines.CoroutineScope
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.RoutineSwitch
import com.lifeops.briefing.formatMoney
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.ComputerMoney
import androidx.activity.compose.BackHandler
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.TaskSync
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.ScheduledTaskSetting
import com.lifeops.briefing.fetchYnabCategoryBalances
import com.lifeops.briefing.formatCategoryNames
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.planningHours
import com.lifeops.briefing.savePlanningHours
import com.lifeops.briefing.saveHourSettings
import com.lifeops.briefing.data.LifeOpsDatabase
import java.time.LocalDate
import com.lifeops.briefing.parseCategoryNames
import com.lifeops.briefing.refreshYnabCategoriesIfConfigured
import com.lifeops.briefing.registerToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

private enum class Section { YNAB, FLOWSAVVY, ANTHROPIC, ADVANCED }

/** Connections as collapsed rows that say whether they are set up; the fields
 * only appear for the one being edited. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(context: Context, onClose: () -> Unit,
    onOpenHistory: (() -> Unit)? = null, onOpenSystem: (() -> Unit)? = null,
    onOpenRules: (() -> Unit)? = null) {
    var baseUrl by remember { mutableStateOf(WidgetConfigStore.getBaseUrl(context) ?: "") }
    var token by remember { mutableStateOf(WidgetConfigStore.getToken(context) ?: "") }
    var ynabToken by remember { mutableStateOf(WidgetConfigStore.getYnabToken(context) ?: "") }
    var ynabBudget by remember { mutableStateOf(WidgetConfigStore.getYnabBudget(context)) }
    var categories by remember {
        mutableStateOf(parseCategoryNames(WidgetConfigStore.getYnabDiscretionaryCategoriesRaw(context)))
    }
    var anthropicKey by remember { mutableStateOf(WidgetConfigStore.getAnthropicApiKey(context) ?: "") }
    var flowSavvyUrl by remember { mutableStateOf(WidgetConfigStore.getFlowSavvyBaseUrl(context) ?: "") }
    var flowSavvyToken by remember { mutableStateOf(WidgetConfigStore.getFlowSavvyToken(context) ?: "") }
    var expanded by remember { mutableStateOf<Section?>(null) }
    val scope = rememberCoroutineScope()
    var showCategories by remember { mutableStateOf(false) }
    // Save only appears once something differs from what is stored.
    fun values() = listOf(baseUrl, token, ynabToken, ynabBudget, formatCategoryNames(categories), anthropicKey, flowSavvyUrl, flowSavvyToken)
    val stored = remember { values() }

    fun save() {
        // Tokens travel in these addresses, so nothing but https is stored.
        val panel = webAddress(baseUrl)
        val flowSavvy = webAddress(flowSavvyUrl)
        if (panel == null || flowSavvy == null) {
            val name = if (panel == null) "Web panel address" else "FlowSavvy address"
            Toast.makeText(context, "$name must start with https://", Toast.LENGTH_LONG).show()
            return
        }
        WidgetConfigStore.save(
            context, panel, token.trim(), ynabToken.trim(), ynabBudget.trim(),
            formatCategoryNames(categories), anthropicKey.trim(),
        )
        WidgetConfigStore.saveFlowSavvyConfig(context, flowSavvy, flowSavvyToken.trim())
        LifeOpsComputeWorker.enqueueOnce(context)
        // Register the current FCM token now too -- covers Settings being
        // configured after BriefingFcmService.onNewToken already fired.
        scope.launch {
            val fcmToken = try {
                FirebaseMessaging.getInstance().token.await()
            } catch (e: Exception) {
                null
            }
            if (fcmToken != null) withContext(Dispatchers.IO) { registerToken(context, fcmToken) }
        }
        Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
        onClose()
    }

    if (showCategories) BackHandler { showCategories = false }
    Scaffold(
        modifier = Modifier.imePadding(),
        bottomBar = {
            if (values() != stored) {
                Button(
                    onClick = ::save,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) { Text("Save") }
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState())) {
            fun toggle(section: Section) {
                expanded = if (expanded == section) null else section
            }
            if (showCategories) {
                TextButton(onClick = { showCategories = false }, modifier = Modifier.padding(start = 4.dp)) { Text("‹ Settings") }
                ScreenTitle("Spending categories")
                val computer = if (ynabToken.isBlank()) ComputerMoney.report(context)?.reading?.categories.orEmpty() else emptyList()
                CategoryPicker(ynabToken.trim(), ynabBudget.trim(), categories, computer) { categories = it }
                return@Column
            }
            ScreenTitle("Settings")

            SectionLabel("Accounts")
            Connection("YNAB", ynabToken.isNotBlank(), expanded == Section.YNAB, { toggle(Section.YNAB) }) {
                Field("API token", ynabToken, { ynabToken = it }, secret = true)
                TextButton(onClick = {
                    scope.launch {
                        WidgetConfigStore.importYnabConfigFileIfPresent(context)
                        refreshYnabCategoriesIfConfigured(context, force = true)
                        Toast.makeText(context, "Refreshed YNAB", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Refresh balances now") }
            }
            Rule()
            Connection(
                "FlowSavvy",
                flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank(),
                expanded == Section.FLOWSAVVY,
                { toggle(Section.FLOWSAVVY) },
            ) {
                Field("Token", flowSavvyToken, { flowSavvyToken = it }, secret = true)
                Field("Address", flowSavvyUrl, { flowSavvyUrl = it }, keyboard = KeyboardType.Uri)
            }
            Rule()
            Connection("Weekly digest (Anthropic)", anthropicKey.isNotBlank(), expanded == Section.ANTHROPIC, { toggle(Section.ANTHROPIC) }) {
                Field("API key", anthropicKey, { anthropicKey = it }, secret = true)
            }
            Rule()

            SectionLabel("Routines")
            BuiltInRoutines(context)
            Rule()

            SectionLabel("Planning")
            // With no way to YNAB there is nothing to choose from.
            if (ynabToken.isNotBlank() || ComputerMoney.report(context)?.reading != null) {
                ValueRow(
                    "Spending categories",
                    if (categories.isEmpty()) "Default categories" else "${categories.size} ticked: ${categories.joinToString(", ")}",
                ) { showCategories = true }
            }
            onOpenRules?.let { ValueRow("Rules", "", it) }
            HoursSetting(context)
            if (flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank()) {
                var inFlowSavvy by remember { mutableStateOf(ScheduledTaskSetting.inFlowSavvy(context)) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Scheduled tasks", Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(false to "Phone", true to "FlowSavvy").forEach { (value, name) ->
                            FilterChip(
                                selected = inFlowSavvy == value,
                                onClick = { inFlowSavvy = value; ScheduledTaskSetting.setInFlowSavvy(context, value) },
                                label = { Text(name) },
                            )
                        }
                    }
                }
            }

            SectionLabel("Appearance")
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Theme", Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ThemePref.Mode.entries.forEach { mode ->
                        FilterChip(selected = ThemePref.mode == mode, onClick = { ThemePref.set(context, mode) }, label = { Text(mode.name) })
                    }
                }
            }
            Rule()

            SectionLabel("This phone")
            LocationRow(context)
            Rule()
            DesktopSyncRow(context)
            Rule()
            SectionLabel("Calendar")
            CalendarRow(context)
            ReminderRows(context)
            Rule()
            onOpenHistory?.let { ValueRow("History", "", it) }
            onOpenSystem?.let { ValueRow("Diagnostics", "", it) }

            Connection("Advanced", null, expanded == Section.ADVANCED, { toggle(Section.ADVANCED) }) {
                Field("YNAB budget ID", ynabBudget, { ynabBudget = it })
                Field("Web panel address", baseUrl, { baseUrl = it }, keyboard = KeyboardType.Uri)
                Field("Web panel token", token, { token = it }, secret = true)
            }
        }
    }
}

@Composable
private fun Rule() = HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)

/** Hours for each weekday and days off; saved as they are changed. */
@Composable
private fun HoursSetting(context: Context) {
    var open by remember { mutableStateOf(false) }
    var hours by remember { mutableStateOf(planningHours(context)) }
    val scope = rememberCoroutineScope()
    ValueRow("Hours", "") { open = !open }
    if (open) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            WorkHoursEditor(hours, LocalDate.now(), { changed ->
                hours = changed
                savePlanningHours(context, changed)
                scope.launch { localTasksChanged(context) }
            }) { pick -> DateButton(null, "Add day off", onPick = pick) }
            val tasks by remember { LifeOpsDatabase.getInstance(context).ownedTaskDao().observeAll() }
                .collectAsState(emptyList())
            HourSetsEditor(hours.sets, tasks.mapNotNull { it.listName }.distinct().sorted(), LocalDate.now(), { changes ->
                saveHourSettings(context, changes)
                hours = planningHours(context)
                scope.launch { localTasksChanged(context) }
            }) { pick -> DateButton(null, "Change a date", onPick = pick) }
        }
        Rule()
    }
}

/** A setting with its current value under its title. */
@Composable
private fun ValueRow(title: String, value: String, onClick: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        RowText(title, value, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp))
        Rule()
    }
}

@Composable
private fun RowText(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        if (detail.isNotEmpty()) Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Connection(
    title: String,
    setUp: Boolean?,
    expanded: Boolean,
    onToggle: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(
            title,
            when (setUp) {
                true -> "Set up"
                false -> "Not set up"
                null -> "Budget and web panel"
            },
            Modifier.weight(1f),
        )
        Icon(
            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "Collapse" else "Expand",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(expanded) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = fields,
        )
    }
}

@Composable
private fun Field(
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
private fun CategoryPicker(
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
                    TickBox(on, MaterialTheme.colorScheme.onSurface)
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
internal fun BuiltInRoutines(context: Context) {
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val saved by remember(db) { db.routineDao().observeAll() }.collectAsState(emptyList())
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
            TickBox(on, MaterialTheme.colorScheme.onSurface)
            Text(routine.title, Modifier.padding(start = 12.dp), fontWeight = FontWeight.Bold)
        }
    }
}

/** Weather reports run in the background, so only "all the time" counts as allowed. */
@Composable
private fun LocationRow(context: Context) {
    val foreground = rememberOnResume { hasLocation(context) }
    val all = rememberOnResume { hasBackgroundLocation(context) }
    var refused by remember { mutableStateOf(false) }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        all.value = hasBackgroundLocation(context)
        // Android stops asking after two refusals.
        if (!ok) refused = true
    }
    val first = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        foreground.value = hasLocation(context)
        all.value = hasBackgroundLocation(context)
        if (!foreground.value) refused = true
    }
    PermissionRow("Location", all.value, if (foreground.value) "Allow all the time" else "Allow",
        Modifier.padding(16.dp)) {
        when {
            refused -> context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", context.packageName, null)),
            )
            !foreground.value -> first.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
            // Android 11+ answers this with its own settings page.
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
}

/** The key from the computer that turns sync on; see [PhoneCloud]. */
@Composable
private fun DesktopSyncRow(context: Context) {
    var on by remember { mutableStateOf(PhoneCloud.isOn(context)) }
    var status by remember { mutableStateOf(PhoneCloud.status(context)) }
    var key by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    var revoking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun sync() {
        syncing = true
        scope.launch {
            TaskSync.syncIfConfigured(context)
            status = PhoneCloud.status(context)
            syncing = false
            LifeOpsComputeWorker.enqueueOnce(context)
        }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        RowText("Computer sync", if (syncing) "Syncing" else status)
        if (on) {
            Row {
                TextButton(onClick = { sync() }, enabled = !syncing) { Text("Sync now") }
                TextButton(onClick = {
                    PhoneCloud.setKey(context, null)
                    on = false
                    status = PhoneCloud.status(context)
                }) { Text("Stop") }
                TextButton(onClick = {
                    if (!revoking) {
                        revoking = true
                    } else {
                        revoking = false
                        syncing = true
                        scope.launch {
                            val problem = withContext(Dispatchers.IO) { PhoneCloud.revoke(context) }
                            on = PhoneCloud.isOn(context)
                            status = problem ?: PhoneCloud.status(context)
                            syncing = false
                        }
                    }
                }, enabled = !syncing) { Text(if (revoking) "Revoke for all?" else "Revoke key") }
            }
        } else {
            Field("Sync key", key, { key = it }, secret = true)
            TextButton(onClick = {
                if (PhoneCloud.setKey(context, key)) {
                    on = true
                    key = ""
                    sync()
                } else {
                    status = "Not a sync key"
                }
            }, enabled = key.isNotBlank()) { Text("Connect") }
        }
    }
}

private fun hasBackgroundLocation(context: Context): Boolean = hasLocation(context) &&
    (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
        PackageManager.PERMISSION_GRANTED)

private fun hasLocation(context: Context): Boolean =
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



