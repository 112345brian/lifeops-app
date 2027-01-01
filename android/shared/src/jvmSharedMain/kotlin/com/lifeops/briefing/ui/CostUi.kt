package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.IconButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.lifeops.briefing.datedCosts
import com.lifeops.briefing.tonight
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.CostFit
import com.lifeops.briefing.PlannedCost
import com.lifeops.briefing.budgetChange
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.costChange
import com.lifeops.briefing.costFits
import com.lifeops.briefing.costKey
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.dayCost
import com.lifeops.briefing.CostGuess
import com.lifeops.briefing.Spend
import com.lifeops.briefing.costHistory
import com.lifeops.briefing.estimatePrompt
import com.lifeops.briefing.forget
import com.lifeops.briefing.historyEstimate
import com.lifeops.briefing.matched
import com.lifeops.briefing.parseEstimate
import com.lifeops.briefing.spendCandidates
import com.lifeops.briefing.handBudgets
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.taskCostItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the platform gives the cost rows: the stored costs, the money figures and a way to change them. */
class CostHost(
    val values: Map<String, String>,
    val tasks: List<SyncTask>,
    /** Category balances from YNAB, empty without it. */
    val money: List<YnabCategoryBalance>,
    val change: (Map<String, String>) -> Unit,
    val today: LocalDate = LocalDate.now(),
    /** One prompt to the user's model, blocking; null without one. Only ever called on a press. */
    val ask: ((String) -> String)? = null,
    /** Money spent since a day, read from YNAB, blocking; null without a token here. */
    val spending: ((LocalDate) -> List<Spend>)? = null,
) {
    val fits: List<CostFit> by lazy { costFits(values, tasks, money, today) }
}

/** Null where there is nowhere to keep costs, and then none are shown. */
val LocalCosts = compositionLocalOf<CostHost?> { null }

/** The test tag of a budget field. */
const val BUDGET_FIELD = "budget"

private const val SAVE_PAUSE = 1_000L

fun dollars(amount: Int) = if (amount < 0) "-$${-amount}" else "$$amount"

/** A wallet: marks the budget field, and opens the rest of what is kept about the cost. */
@Composable
private fun Wallet(color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val line = Stroke(1.8.dp.toPx())
        val corner = CornerRadius(3.dp.toPx())
        drawRoundRect(color, Offset(size.width * .08f, size.height * .2f), Size(size.width * .84f, size.height * .64f), corner, line)
        drawRoundRect(color, Offset(size.width * .6f, size.height * .4f), Size(size.width * .32f, size.height * .24f), corner, line)
    }
}

/**
 * The budget of one event or task: a field that saves itself, and behind its
 * icon the category that pays, what is left there and what was spent.
 */
@Composable
fun CostRow(item: String, title: String, day: LocalDate, minute: Int? = null, endMinute: Int? = null) {
    // Its own state per item, so that leaving one saves to that one.
    key(item) { CostFields(item, title, day, minute, endMinute) }
}

@Composable
private fun CostFields(item: String, title: String, day: LocalDate, minute: Int?, endMinute: Int?) {
    val host = LocalCosts.current ?: return
    val saved = host.values[costKey(item)]?.takeIf { it.isNotEmpty() }?.let { PlannedCost.decode(item, it) }
    var open by remember { mutableStateOf(false) }
    var base by remember { mutableStateOf(saved) }
    var amount by remember { mutableStateOf(saved?.dollars?.toString().orEmpty()) }
    var category by remember { mutableStateOf(saved?.category.orEmpty()) }
    var paid by remember { mutableStateOf(saved?.paid == true) }
    var suggested by remember { mutableStateOf(saved?.suggested) }
    var budget by remember(category) { mutableStateOf("") }
    // A value arriving from elsewhere replaces only what was not edited here.
    if (saved != base) {
        if (amount == base?.dollars?.toString().orEmpty()) amount = saved?.dollars?.toString().orEmpty()
        if (category == base?.category.orEmpty()) category = saved?.category.orEmpty()
        if (paid == (base?.paid == true)) paid = saved?.paid == true
        suggested = saved?.suggested
        base = saved
    }
    var choosing by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var estimate by remember { mutableStateOf<CostGuess?>(null) }
    var status by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    val hand = handBudgets(host.values)
    val names = (host.money.map { it.name } + hand.keys).distinctBy { it.lowercase() }
    val fromYnab = host.money.any { it.name.equals(category, ignoreCase = true) }
    val typed = amount.toIntOrNull()
    // What was matched stays with the cost when the rest is edited.
    val draft = typed?.let {
        PlannedCost(item, title, it, category.trim(), day, minute, paid, saved?.spent, saved?.payee, saved?.txn, suggested,
            endMinute)
    }
    val typedBudget = budget.toIntOrNull()?.takeIf { category.isNotBlank() }
    val changes = buildMap {
        if (draft != null) put(costChange(draft).first, costChange(draft).second)
        if (typedBudget != null && !fromYnab) budgetChange(category, typedBudget).let { put(it.first, it.second) }
    }
    val edited = amount != base?.dollars?.toString().orEmpty() || category.trim() != base?.category.orEmpty() ||
        paid != (base?.paid == true) || typedBudget != null

    // What leaving would save; an emptied field removes the cost. A value, not a
    // function reference: those compare equal, and the first one would be kept.
    val pending: Map<String, String>? = when {
        !edited -> null
        draft != null -> changes
        amount.isEmpty() && saved != null -> mapOf(costKey(item) to "")
        else -> null
    }
    val latest by rememberUpdatedState(pending)
    val change by rememberUpdatedState(host.change)
    // After a pause, and on leaving. An emptied field waits for the leaving, as it may be retyped.
    LaunchedEffect(pending) { delay(SAVE_PAUSE); if (draft != null) pending?.let(change) }
    DisposableEffect(Unit) { onDispose { latest?.let(change) } }
    val past = remember(host.values, item, title) { historyEstimate(host.values, item, title) }

    /** The user's own history first; the model only where there is none. */
    fun propose() {
        status = ""
        val ask = host.ask
        if (past != null) estimate = past
        else if (ask == null) status = "No past events like this"
        else {
            status = "Asking…"
            scope.launch {
                val reply = withContext(Dispatchers.IO) { runCatching { ask(estimatePrompt(title, day, minute, names)) } }
                estimate = reply.getOrNull()?.let { parseEstimate(it, names) }
                status = if (estimate == null) reply.exceptionOrNull()?.message ?: "No estimate" else ""
            }
        }
    }

    // What it will look like once saved.
    val fit = draft?.takeIf { it.category.isNotEmpty() }?.let {
        costFits(host.values + changes, host.tasks, host.money, host.today).firstOrNull { it.cost.item == item }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { open = !open }, Modifier.semantics { contentDescription = "Budget" }) {
                Wallet(if (fit?.short == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
            OutlinedTextField(
                amount, { amount = it.filter(Char::isDigit).take(7) }, singleLine = true, prefix = { Text("$") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { pending?.let(host.change); focus.clearFocus() }),
                modifier = Modifier.width(160.dp).testTag(BUDGET_FIELD),
            )
        }
        if (!open) return@Column
        Box {
            if (typing || names.isEmpty()) {
                OutlinedTextField(category, { category = it.take(60) }, label = { Text("Category") }, singleLine = true)
            } else {
                TextButton(onClick = { choosing = true }) { Text(category.ifEmpty { "Category" }) }
                DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                    names.forEach { DropdownMenuItem(text = { Text(it) }, onClick = { category = it; choosing = false }) }
                    DropdownMenuItem(text = { Text("New") }, onClick = { category = ""; typing = true; choosing = false })
                }
            }
        }
        estimate?.let { found ->
            val range = if (found.low == found.high) dollars(found.typical) else "${dollars(found.low)}–${found.high}"
            val from = if (found.count == 0) "model" else "${found.count} past"
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull("Rough".takeIf { found.rough }, range, found.category.ifEmpty { null }, from).joinToString(" · "))
                TextButton(onClick = {
                    amount = found.typical.toString()
                    suggested = found.typical
                    if (found.category.isNotEmpty()) category = found.category
                    estimate = null
                }) { Text("Use ${dollars(found.typical)}") }
            }
        }
        if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
        saved?.let { SpentLine(it) }
        if (category.isNotBlank() && !fromYnab) {
            val current = hand.entries.firstOrNull { it.key.equals(category.trim(), ignoreCase = true) }?.value
            OutlinedTextField(
                budget, { budget = it.filter(Char::isDigit).take(7) },
                label = { Text(current?.let { "Monthly budget ${dollars(it)}" } ?: "Monthly budget") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        fit?.available?.let {
            Text("${dollars(it)} left", color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(paid, onClick = { paid = !paid }, label = { Text("Paid") })
            if (past != null || host.ask != null) TextButton(onClick = ::propose) { Text("✨ Estimate") }
            if (costHistory(host.values, host.today).isNotEmpty()) {
                TextButton(onClick = { history = true }) { Text("History") }
            }
        }
    }
    if (history) CostHistory(onClose = { history = false })
}

/** What was really spent, and the way to say it was something else. */
@Composable
private fun SpentLine(cost: PlannedCost) {
    val host = LocalCosts.current ?: return
    val spending = host.spending
    var choices by remember(cost) { mutableStateOf<List<Spend>?>(null) }
    var status by remember(cost) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    if (cost.spent == null && (spending == null || cost.day > host.today)) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        cost.spent?.let {
            Text(listOfNotNull("Spent ${dollars(it)}", cost.payee?.ifEmpty { null }).joinToString(" · "))
        }
        if (spending != null) Box {
            TextButton(onClick = {
                status = "Reading…"
                scope.launch {
                    val read = withContext(Dispatchers.IO) { runCatching { spending(cost.day) } }
                    choices = read.getOrNull()?.let { spendCandidates(cost, it) }
                    status = if (read.isFailure) "Couldn't read YNAB" else ""
                }
            }) { Text(if (cost.spent == null) "Find spend" else "Change") }
            DropdownMenu(choices != null, onDismissRequest = { choices = null }) {
                choices.orEmpty().forEach { spend ->
                    DropdownMenuItem(
                        text = { Text("${dollars(spend.dollars)} · ${spend.payee}") },
                        onClick = { host.change(mapOf(costChange(matched(cost, spend)))); choices = null },
                    )
                }
                DropdownMenuItem(text = { Text("None") }, onClick = { host.change(mapOf(costChange(matched(cost, null)))); choices = null })
            }
        }
        if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val PAST_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)

/** Everything learned from, each removable. */
@Composable
private fun CostHistory(onClose: () -> Unit) {
    val host = LocalCosts.current ?: return
    val past = costHistory(host.values, host.today)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Past costs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                past.forEach { cost ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${PAST_DAY.format(cost.day)} · ${cost.title} · ${dollars(cost.amount)}", Modifier.weight(1f))
                        TextButton(onClick = { host.change(forget(listOf(cost))) }) { Text("✕") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = { TextButton(onClick = { host.change(forget(past)); onClose() }) { Text("Clear") } },
    )
}

/** A task's own date, as its cost follows it. */
@Composable
fun TaskCostRow(task: SyncTask) {
    val host = LocalCosts.current ?: return
    val zone = ZoneId.systemDefault()
    val at = task.pinned.firstOrNull()?.start ?: task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
    CostRow(taskCostItem(task.id), task.title, at?.atZone(zone)?.toLocalDate() ?: host.today)
}

/** A day's planned spending under its date in the calendar, red when short. */
@Composable
fun DayCostMark(day: LocalDate, modifier: Modifier = Modifier) {
    val cost = LocalCosts.current?.let { dayCost(it.fits, day) } ?: return
    Text(
        dollars(cost.dollars), modifier = modifier, style = MaterialTheme.typography.labelSmall,
        color = if (cost.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

/** Today's costs, one line each; nothing when there are none. */
@Composable
fun TodayCosts(modifier: Modifier = Modifier) {
    val host = LocalCosts.current ?: return
    val today = host.fits.filter { it.cost.day == host.today }
    if (today.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        today.forEach { fit ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(fit.cost.title, Modifier.weight(1f), maxLines = 1)
                Text(dollars(fit.cost.dollars))
                when {
                    fit.cost.paid -> Text("paid", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    fit.available != null -> Text(
                        "${dollars(fit.available)} left",
                        color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

/** "Budget for tonight: $120" around a budgeted event; a tap shows each. */
@Composable
fun TonightBudget(modifier: Modifier = Modifier) {
    val host = LocalCosts.current ?: return
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = LocalDateTime.now() } }
    var each by remember { mutableStateOf(false) }
    val costs = remember(host.values, host.tasks, now.toLocalDate()) { datedCosts(host.values, host.tasks, now) }
    val shown = tonight(costs, now) ?: return
    Column(modifier.fillMaxWidth().clickable { each = !each }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${shown.title}: ${dollars(shown.dollars)}", style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary)
        if (each) shown.events.forEach {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(it.title, Modifier.weight(1f), maxLines = 1)
                Text(dollars(it.dollars))
            }
        }
    }
}
