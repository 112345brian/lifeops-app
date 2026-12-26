package com.lifeops.briefing.ui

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
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.SnapshotExport
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.fetchYnabCategoryBalances
import com.lifeops.briefing.formatCategoryNames
import com.lifeops.briefing.parseCategoryNames
import com.lifeops.briefing.refreshYnabCategoriesIfConfigured
import com.lifeops.briefing.registerToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

private enum class Section { YNAB, FLOWSAVVY, ANTHROPIC, PANEL }

/** Connections as collapsed rows that say whether they are set up; the fields
 * only appear for the one being edited. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(context: Context, onClose: () -> Unit, onOpenAttention: (() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null, onOpenSystem: (() -> Unit)? = null) {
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

    fun save() {
        WidgetConfigStore.save(
            context, baseUrl.trim(), token.trim(), ynabToken.trim(), ynabBudget.trim(),
            formatCategoryNames(categories), anthropicKey.trim(),
        )
        WidgetConfigStore.saveFlowSavvyConfig(context, flowSavvyUrl.trim(), flowSavvyToken.trim())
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

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Button(
                    onClick = ::save,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                ) { Text("Save") }
            }
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            fun toggle(section: Section) {
                expanded = if (expanded == section) null else section
            }

            GroupTitle("Money")
            Group {
                Connection("YNAB", ynabToken.isNotBlank(), expanded == Section.YNAB, { toggle(Section.YNAB) }) {
                    Field("API token", ynabToken, { ynabToken = it }, secret = true)
                    Field("Budget", ynabBudget, { ynabBudget = it }, help = "last-used picks your latest budget.")
                    TextButton(onClick = {
                        scope.launch {
                            WidgetConfigStore.importYnabConfigFileIfPresent(context)
                            refreshYnabCategoriesIfConfigured(context, force = true)
                            Toast.makeText(context, "Refreshed YNAB", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Refresh balances now") }
                }
                HorizontalDivider()
                CategoryPicker(ynabToken.trim(), ynabBudget.trim(), categories) { categories = it }
            }

            GroupTitle("Tasks and services")
            Group {
                Connection(
                    "FlowSavvy",
                    flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank(),
                    expanded == Section.FLOWSAVVY,
                    { toggle(Section.FLOWSAVVY) },
                ) {
                    Field("Base URL", flowSavvyUrl, { flowSavvyUrl = it }, keyboard = KeyboardType.Uri)
                    Field("Token", flowSavvyToken, { flowSavvyToken = it }, secret = true)
                }
                HorizontalDivider()
                Connection(
                    "Weekly digest (Anthropic)",
                    anthropicKey.isNotBlank(),
                    expanded == Section.ANTHROPIC,
                    { toggle(Section.ANTHROPIC) },
                ) {
                    Field("API key", anthropicKey, { anthropicKey = it }, secret = true)
                }
                HorizontalDivider()
                Connection("Web panel", baseUrl.isNotBlank(), expanded == Section.PANEL, { toggle(Section.PANEL) }) {
                    Field("Panel URL", baseUrl, { baseUrl = it }, keyboard = KeyboardType.Uri)
                    Field("Auth token", token, { token = it }, secret = true)
                }
            }

            if (onOpenAttention != null || onOpenHistory != null || onOpenSystem != null) {
                GroupTitle("More")
                Group {
                    onOpenAttention?.let { TextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Attention details") } }
                    onOpenHistory?.let { TextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("History") } }
                    onOpenSystem?.let { TextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Connection status and diagnostics") } }
                }
            }
            GroupTitle("This phone")
            Group {
                LocationRow(context)
                HorizontalDivider()
                DesktopSyncRow(context)
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp).semantics { heading() },
    )
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        content = content,
    )
}

@Composable
private fun RowText(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Connection(
    title: String,
    setUp: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, if (setUp) "Set up" else "Not set up", Modifier.weight(1f))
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
    onChange: (List<String>) -> Unit,
) {
    var fromYnab by remember { mutableStateOf<List<String>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }

    // Keyed on the attempt, not on the token, so typing one does not send a
    // request per keystroke.
    LaunchedEffect(attempt) {
        if (token.isBlank()) return@LaunchedEffect
        message = "Loading categories from YNAB"
        message = try {
            fromYnab = withContext(Dispatchers.IO) {
                fetchYnabCategoryBalances(token, budget.ifBlank { "last-used" }).map { it.name }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't load categories from YNAB."
        }
    }

    Column(Modifier.padding(16.dp)) {
        RowText("Spending categories", "Ticked categories make up the money you see as left.")
        // Saved names YNAB did not return stay listed so they can be unticked.
        val names = fromYnab + selected.filter { name -> fromYnab.none { it.equals(name, ignoreCase = true) } }
        Column(Modifier.padding(top = 8.dp)) {
            names.distinct().forEach { name ->
                val on = selected.any { it.equals(name, ignoreCase = true) }
                Row(Modifier.fillMaxWidth().toggleable(value = on, role = Role.Checkbox, onValueChange = {
                    onChange(if (on) selected.filterNot { it.equals(name, ignoreCase = true) } else selected + name)
                }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
                }
                HorizontalDivider(thickness = 1.dp)
            }
        }
        val note = message
            ?: if (token.isBlank()) "Add your YNAB token to list every category."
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

@Composable
private fun LocationRow(context: Context) {
    var granted by remember { mutableStateOf(hasLocation(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.any { it }
    }
    // Background location cannot be requested together with foreground on
    // API 30+, so "All the time" is set in the system's app settings.
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        RowText(
            "Location for weather",
            if (granted) {
                "Allowed. For background reports, choose \"All the time\" in system settings."
            } else {
                "Lets weather follow your phone instead of a fixed spot."
            },
        )
        TextButton(onClick = {
            if (granted) {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", context.packageName, null)),
                )
            } else {
                launcher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            }
        }) { Text(if (granted) "Open location settings" else "Allow location") }
    }
}

/** Folder the desktop app's snapshot is written to; see [SnapshotExport]. */
@Composable
private fun DesktopSyncRow(context: Context) {
    var folder by remember { mutableStateOf(SnapshotExport.folder(context)) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            SnapshotExport.setFolder(context, uri)
            folder = uri
            LifeOpsComputeWorker.enqueueOnce(context)
        }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        RowText(
            "Desktop sync",
            folder?.let { "Writing to ${it.lastPathSegment?.substringAfter(':')}" }
                ?: "Off. Choose a folder your computer syncs, such as one in MEGA. " +
                "The file holds task titles and money figures, no passwords or tokens.",
        )
        Row {
            TextButton(onClick = { picker.launch(null) }) {
                Text(if (folder == null) "Choose folder" else "Change folder")
            }
            if (folder != null) {
                TextButton(onClick = {
                    SnapshotExport.setFolder(context, null)
                    folder = null
                }) { Text("Stop") }
            }
        }
    }
}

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



