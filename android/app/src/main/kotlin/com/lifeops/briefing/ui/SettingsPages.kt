package com.lifeops.briefing.ui

import com.lifeops.briefing.routines.observeRoutines
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.availability.RoutineGate
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ComputerMoney
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.PanelActivity
import com.lifeops.briefing.registerTokenDirect
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.ScheduledTaskSetting
import com.lifeops.briefing.TaskSync
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.WidgetKeys
import com.lifeops.briefing.YnabAutomation
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.fetchYnabBudgets
import com.lifeops.briefing.fetchYnabCategoryBalances
import com.lifeops.briefing.formatCategoryNames
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.parseCategoryNames
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.refreshYnabCategoriesIfConfigured
import com.lifeops.briefing.saveHourSettings
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

@Composable
private fun Fields(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), content = content)
}

/** The line under a field or button that says what went wrong, or what happened. */
@Composable
private fun Result(text: String?) {
    text?.let {
        Text(it, Modifier.padding(horizontal = 28.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

/** Null when [check] went through, else what to show. */
private suspend fun problemWith(rejected: String, check: () -> Unit): String? = try {
    withContext(Dispatchers.IO) { check() }
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    rejected
}

private fun saveAccounts(
    context: Context,
    baseUrl: String = WidgetConfigStore.getBaseUrl(context).orEmpty(),
    token: String = WidgetConfigStore.getToken(context).orEmpty(),
    ynabToken: String = WidgetConfigStore.getYnabToken(context).orEmpty(),
    budget: String = WidgetConfigStore.getYnabBudget(context),
    categories: String = WidgetConfigStore.getYnabDiscretionaryCategoriesRaw(context),
) = WidgetConfigStore.save(context, baseUrl, token, ynabToken, budget, categories)

@Composable
internal fun ComputerPage(context: Context) {
    var on by remember { mutableStateOf(PhoneCloud.isOn(context)) }
    var status by remember { mutableStateOf(PhoneCloud.status(context)) }
    var key by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<String?>(null) }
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
    Result(if (syncing) "Syncing" else status)
    if (on) {
        if (!PhoneCloud.isEncrypted(context)) Result("Not encrypted · money not synced")
        Group {
            NavRow("Sync now", "") { if (!syncing) sync() }
            NavRow("Disconnect", "This phone") { asking = "Disconnect" }
            NavRow("Revoke key", "Every device") { asking = "Revoke key" }
        }
    } else {
        Fields {
            Field("Sync key", key, { key = it }, secret = true)
            Button(onClick = {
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
    if (asking == "Disconnect") {
        ConfirmDialog("Disconnect this phone?", "You will need the key again.", "Disconnect", { asking = null }) {
            asking = null
            PhoneCloud.setKey(context, null)
            on = false
            status = PhoneCloud.status(context)
        }
    }
    if (asking == "Revoke key") {
        ConfirmDialog("Revoke the key?", "Every device using it stops syncing.", "Revoke", { asking = null }) {
            asking = null
            syncing = true
            scope.launch {
                val problem = withContext(Dispatchers.IO) { PhoneCloud.revoke(context) }
                on = PhoneCloud.isOn(context)
                status = problem ?: PhoneCloud.status(context)
                syncing = false
            }
        }
    }
}

@Composable
internal fun YnabPage(context: Context, open: (SettingsPage) -> Unit) {
    var saved by remember { mutableStateOf(WidgetConfigStore.getYnabToken(context).orEmpty()) }
    var typed by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (saved.isEmpty()) {
        Fields {
            Field("API token", typed, { typed = it }, secret = true)
            Button(enabled = typed.isNotBlank() && !busy, onClick = {
                busy = true
                result = "Checking"
                scope.launch {
                    val token = typed.trim()
                    result = problemWith("YNAB did not accept it") { fetchYnabCategoryBalances(token, "last-used") }
                    busy = false
                    if (result == null) {
                        // Seeded before the token is stored, so a new connection starts with both off.
                        YnabAutomation.seed(context, connected = false)
                        saveAccounts(context, ynabToken = token)
                        saved = token
                        typed = ""
                        connectionChanged(context)
                    }
                }
            }) { Text("Connect") }
        }
        Result(result)
        if (computerCategories(context) != null) Group { CategoriesRow(context, open) }
        return
    }

    var budgets by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var budget by remember { mutableStateOf(WidgetConfigStore.getYnabBudget(context)) }
    LaunchedEffect(saved) {
        budgets = withContext(Dispatchers.IO) { runCatching { fetchYnabBudgets(saved) }.getOrDefault(emptyList()) }
    }
    if (budgets.size > 1) {
        Group {
            ChoiceRow("Budget", listOf("last-used" to "Last used") + budgets, budget) {
                budget = it
                saveAccounts(context, budget = it)
                connectionChanged(context)
            }
        }
    }
    var automation by remember {
        YnabAutomation.seed(context, connected = true)
        mutableStateOf(YnabAutomation.load(context))
    }
    fun set(value: YnabAutomation) {
        automation = value
        YnabAutomation.save(context, value)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    Group("Once a day") {
        ToggleRow("Categorize and approve", automation.categorize) { set(automation.copy(categorize = it)) }
        ToggleRow("Cover overspending", automation.cover) { set(automation.copy(cover = it)) }
    }
    Group {
        CategoriesRow(context, open)
        NavRow("Refresh balances", if (busy) "Refreshing" else "") {
            if (!busy) {
                busy = true
                scope.launch {
                    WidgetConfigStore.importYnabConfigFileIfPresent(context)
                    refreshYnabCategoriesIfConfigured(context, force = true)
                    val failed = context.getSharedPreferences(WidgetKeys.YNAB_REFRESH_PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, null) == "error"
                    result = if (failed) "Could not reach YNAB" else "Refreshed"
                    busy = false
                }
            }
        }
        NavRow("Disconnect", "") { asking = true }
    }
    Result(result)
    if (asking) {
        ConfirmDialog("Disconnect YNAB?", "You will need the token again.", "Disconnect", { asking = false }) {
            asking = false
            saveAccounts(context, ynabToken = "")
            YnabAutomation.save(context, YnabAutomation(categorize = false, cover = false))
            saved = ""
            result = null
            connectionChanged(context)
        }
    }
}

/** The categories the computer read; null when it has sent none. */
internal fun computerCategories(context: Context) = ComputerMoney.report(context)?.reading?.categories

@Composable
private fun CategoriesRow(context: Context, open: (SettingsPage) -> Unit) {
    val picked = parseCategoryNames(WidgetConfigStore.getYnabDiscretionaryCategoriesRaw(context))
    NavRow("Spending categories", if (picked.isEmpty()) "Default" else "${picked.size} ticked") {
        open(SettingsPage.CATEGORIES)
    }
}

@Composable
internal fun CategoriesPage(context: Context) {
    var categories by remember {
        mutableStateOf(parseCategoryNames(WidgetConfigStore.getYnabDiscretionaryCategoriesRaw(context)))
    }
    val token = WidgetConfigStore.getYnabToken(context).orEmpty()
    val computer = if (token.isBlank()) computerCategories(context).orEmpty() else emptyList()
    CategoryPicker(token, WidgetConfigStore.getYnabBudget(context), categories, computer) {
        categories = it
        saveAccounts(context, categories = formatCategoryNames(it))
        LifeOpsComputeWorker.enqueueOnce(context)
    }
}

@Composable
internal fun FlowSavvyPage(context: Context) {
    var connected by remember { mutableStateOf(flowSavvyConnected(context)) }
    var token by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(WidgetConfigStore.getFlowSavvyBaseUrl(context).orEmpty()) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (!connected) {
        Fields {
            Field("Address", address, { address = it }, keyboard = KeyboardType.Uri)
            Field("Token", token, { token = it }, secret = true)
            Button(enabled = token.isNotBlank() && address.isNotBlank() && !busy, onClick = {
                val url = webAddress(address)
                if (url == null) {
                    result = "Address must start with https://"
                } else {
                    busy = true
                    result = "Checking"
                    scope.launch {
                        result = problemWith("FlowSavvy did not answer") {
                            FlowSavvyClient(url, token.trim()).listItems(mapOf("itemType" to "task", "completed" to false))
                        }
                        busy = false
                        if (result == null) {
                            WidgetConfigStore.saveFlowSavvyConfig(context, url, token.trim())
                            connected = true
                            token = ""
                            connectionChanged(context)
                        }
                    }
                }
            }) { Text("Connect") }
        }
        Result(result)
        return
    }
    var inFlowSavvy by remember { mutableStateOf(ScheduledTaskSetting.inFlowSavvy(context)) }
    Group {
        ChoiceRow("Routine tasks go to", listOf(false to "Phone", true to "FlowSavvy"), inFlowSavvy) {
            inFlowSavvy = it
            ScheduledTaskSetting.setInFlowSavvy(context, it)
        }
        NavRow("Disconnect", "") { asking = true }
    }
    if (asking) {
        ConfirmDialog("Disconnect FlowSavvy?", "You will need the token again.", "Disconnect", { asking = false }) {
            asking = false
            WidgetConfigStore.saveFlowSavvyConfig(context, address, "")
            connected = false
            connectionChanged(context)
        }
    }
}

/** Hours changed and not yet saved, kept while the app runs so that leaving the page loses none. */
private val hoursDraft = mutableStateOf<Map<String, String>>(emptyMap())

/** [start] is "max", "off" or a set's id, to open there. */
@Composable
internal fun HoursPage(context: Context, start: String? = null) {
    val hours = rememberPlanningHours()
    var open by rememberSaveable { mutableStateOf(start) }
    val scope = rememberCoroutineScope()
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val tasks by remember(db) { db.ownedTaskDao().observeAll() }.collectAsState(emptyList())
    val routines by remember(db) { db.observeRoutines() }.collectAsState(emptyList())
    if (open != null && hours.sets.byId(open) != null) BackHandler { open = null }
    Column(Modifier.padding(horizontal = 16.dp)) {
        HoursScreen(
            hours = hours,
            tasks = tasks.filter { !it.completed }.map { it.title to it.hoursSpec },
            routines = routines.map { it.title to RoutineGate.of(it.constraintsJson, hours.sets).window },
            today = LocalDate.now(),
            open = open,
            onOpen = { open = it },
            onChange = { changes ->
                scope.launch {
                    saveHourSettings(context, changes)
                    localTasksChanged(context)
                }
            },
            pickScript = { ScriptButton(it) },
            show = when (start) { "max" -> Limit.DailyMax; "off" -> Limit.DayOff; else -> null },
            draft = hoursDraft,
        )
    }
}

/**
 * What Save says about the web panel. Only the server answering counts as
 * registered; the background fallback cannot confirm anything.
 */
internal suspend fun panelSaveResult(
    url: String,
    token: String,
    fcmToken: suspend () -> String?,
    register: (url: String, token: String, fcmToken: String) -> Unit,
): String {
    if (url.isBlank() || token.isBlank()) return "Saved. Phone not registered: enter both the address and the token."
    val fcm = fcmToken() ?: return "Saved. Phone not registered: Android gave no notification token. Save again to retry."
    val problem = problemWith("Saved. Phone not registered: check the address and token, then save again.") {
        register(url, token, fcm)
    }
    return problem ?: "Saved. This phone is registered with the server."
}

@Composable
internal fun WebPanelPage(context: Context) {
    var address by remember { mutableStateOf(WidgetConfigStore.getBaseUrl(context).orEmpty()) }
    var token by remember { mutableStateOf(WidgetConfigStore.getToken(context).orEmpty()) }
    var saved by remember { mutableStateOf(WidgetConfigStore.getBaseUrl(context)) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Group {
        Fields {
            Field("Address", address, { address = it; result = null }, keyboard = KeyboardType.Uri)
            Field("Token", token, { token = it; result = null }, secret = true)
            Button(enabled = !busy, onClick = {
                val url = webAddress(address)
                if (url == null) {
                    result = "Address must start with https://"
                } else {
                    saveAccounts(context, baseUrl = url, token = token.trim())
                    saved = WidgetConfigStore.getBaseUrl(context)
                    connectionChanged(context)
                    busy = true
                    result = "Saved. Registering this phone"
                    scope.launch {
                        result = panelSaveResult(url, token.trim(), { currentFcmToken() }, ::registerTokenDirect)
                        busy = false
                    }
                }
            }) { Text("Save") }
        }
    }
    Result(result)
    saved?.takeIf { it.isNotBlank() }?.let { url ->
        Group {
            NavRow("Open web panel", "") { context.startActivity(PanelActivity.authenticatedIntent(context, url)) }
        }
    }
}
