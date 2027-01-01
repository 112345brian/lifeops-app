package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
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

fun dollars(amount: Int) = if (amount < 0) "-$${-amount}" else "$$amount"

/** "Budgeted $80 · Fun": what is set aside for this one, not for its whole category. */
fun budgetedText(fit: CostFit): String = listOfNotNull(
    "Budgeted ${dollars(fit.cost.dollars)}",
    fit.cost.category.ifBlank { null },
    if (fit.cost.paid) "paid" else "short".takeIf { fit.short },
).joinToString(" · ")

/** The amount budgeted for one event or task, to be read without looking for it; nothing when none is. */
@Composable
fun BudgetedLine(item: String, modifier: Modifier = Modifier) {
    val fit = LocalCosts.current?.fits?.firstOrNull { it.cost.item == item } ?: return
    Text(
        budgetedText(fit), modifier, style = MaterialTheme.typography.titleMedium,
        color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

/** "Category budget $100 · Available $35", the last red when short. */
@Composable
private fun Figures(fit: CostFit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        fit.budgeted?.let { Text("Category budget ${dollars(it)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        fit.available?.let {
            Text("Available ${dollars(it)}", color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }
}

/** The cost of one event or task: its amount, the category that pays, and whether that is enough. */
@Composable
fun CostRow(item: String, title: String, day: LocalDate, minute: Int? = null, endMinute: Int? = null) {
    val host = LocalCosts.current ?: return
    val saved = host.values[costKey(item)]?.takeIf { it.isNotEmpty() }?.let { PlannedCost.decode(item, it) }
    var open by remember(item) { mutableStateOf(false) }
    var amount by remember(item, saved) { mutableStateOf(saved?.dollars?.toString().orEmpty()) }
    var category by remember(item, saved) { mutableStateOf(saved?.category.orEmpty()) }
    var paid by remember(item, saved) { mutableStateOf(saved?.paid == true) }
    var budget by remember(item, category) { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }
    var typing by remember(item) { mutableStateOf(false) }
    var estimate by remember(item) { mutableStateOf<CostGuess?>(null) }
    var suggested by remember(item, saved) { mutableStateOf(saved?.suggested) }
    var status by remember(item) { mutableStateOf("") }
    var history by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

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
    val past = remember(host.values, item, title) { historyEstimate(host.values, item, title) }

    /** The user's own history first; the model only where there is none. */
    fun propose() {
        open = true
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

    @Composable
    fun Sparkle() {
        if (past == null && host.ask == null) return
        TextButton(onClick = ::propose) { Text("✨ Estimate") }
    }

    if (saved == null && !open) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { open = true }) { Text("Add cost") }
            Sparkle()
        }
        return
    }
    // What it will look like once saved.
    val fit = draft?.takeIf { it.category.isNotEmpty() }?.let {
        costFits(host.values + changes, host.tasks, host.money, host.today).firstOrNull { it.cost.item == item }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                amount, { amount = it.filter(Char::isDigit).take(7) }, label = { Text("Cost $") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
            Box(Modifier.weight(1f)) {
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
        if (past == null && host.ask != null) {
            Text("✨ sends name, date, categories", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        saved?.let { SpentLine(it) }
        if (category.isNotBlank() && !fromYnab) {
            val current = hand.entries.firstOrNull { it.key.equals(category.trim(), ignoreCase = true) }?.value
            OutlinedTextField(
                budget, { budget = it.filter(Char::isDigit).take(7) },
                label = { Text(current?.let { "Monthly budget ${dollars(it)}" } ?: "Monthly budget") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        fit?.let { Figures(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(paid, onClick = { paid = !paid }, label = { Text("Paid") })
            TextButton(
                enabled = draft != null && category.isNotBlank() && (saved != draft || typedBudget != null),
                onClick = { host.change(changes) },
            ) { Text("Save cost") }
            if (saved != null) TextButton(onClick = { host.change(mapOf(costKey(item) to "")); open = false }) { Text("Remove") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Sparkle()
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
