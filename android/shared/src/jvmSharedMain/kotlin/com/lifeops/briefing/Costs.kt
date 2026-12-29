package com.lifeops.briefing

import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.sync.CostSeal
import com.lifeops.briefing.sync.HourValue
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

/*
 * What a planned event or task will cost, which category pays, and whether the
 * money is there. Only read from YNAB, never written back.
 *
 * Stored as keys and text values, each with its own change time: an item under
 * "c:<item>", a hand-entered monthly budget under "b:<category>". "" removes.
 */

private const val ITEM_PREFIX = "c:"
private const val BUDGET_PREFIX = "b:"
private const val END_OF_DAY = 24 * 60

/** Whole dollars, as every other money figure in the app. */
data class PlannedCost(
    val item: String,
    val title: String,
    val dollars: Int,
    val category: String,
    val day: LocalDate,
    /** Start, in minutes after midnight; null sorts after the timed ones. */
    val minute: Int? = null,
    /** The money is gone already, so YNAB's figure has it. */
    val paid: Boolean = false,
    /** What was actually spent, from the matched transaction. */
    val spent: Int? = null,
    val payee: String? = null,
    /** The matched transaction; "" when the user said none matches, so none is picked again. */
    val txn: String? = null,
    /** What ✨ had proposed, to compare with what the user kept. */
    val suggested: Int? = null,
    /** End, in minutes after [day]'s midnight, past 1440 when it runs into the next day. */
    val endMinute: Int? = null,
) {
    /** The best figure there is for what this cost. */
    val amount: Int get() = spent ?: dollars

    fun encode(): String = JSONObject().put("usd", dollars).put("cat", category).put("day", day.toString())
        .putOpt("min", minute).put("title", title).also { if (paid) it.put("paid", true) }
        .putOpt("spent", spent).putOpt("payee", payee).putOpt("txn", txn).putOpt("sug", suggested).putOpt("end", endMinute).toString()

    companion object {
        fun decode(item: String, value: String): PlannedCost? = try {
            val o = JSONObject(value)
            val dollars = o.getInt("usd")
            if (dollars < 0) null else PlannedCost(
                item, o.optString("title"), dollars, o.optString("cat"), LocalDate.parse(o.getString("day")),
                if (o.has("min")) o.getInt("min") else null, o.optBoolean("paid"),
                if (o.has("spent")) o.getInt("spent") else null,
                if (o.has("payee")) o.getString("payee") else null,
                if (o.has("txn")) o.getString("txn") else null,
                if (o.has("sug")) o.getInt("sug") else null,
                if (o.has("end")) o.getInt("end") else null,
            )
        } catch (e: JSONException) {
            null
        } catch (e: DateTimeParseException) {
            null
        }
    }
}

fun taskCostItem(id: String) = "t:$id"

/** So that a key, which is never sealed, does not spell out a name. */
private fun hashed(text: String) = MessageDigest.getInstance("SHA-256").digest(text.trim().lowercase().toByteArray())
    .take(8).joinToString("") { "%02x".format(it) }

/** A phone calendar event has no lasting id here, so its date and name stand for it. */
fun eventCostItem(day: LocalDate, title: String) = "e:$day:${hashed(title)}"

fun costKey(item: String) = ITEM_PREFIX + item

fun budgetKey(category: String) = BUDGET_PREFIX + hashed(category)

/** The change that records [cost]. */
fun costChange(cost: PlannedCost): Pair<String, String> = costKey(cost.item) to cost.encode()

private fun budgetValue(name: String, dollars: Int) = JSONObject().put("name", name.trim()).put("usd", dollars).toString()

fun budgetChange(category: String, dollars: Int?): Pair<String, String> =
    budgetKey(category) to (dollars?.let { budgetValue(category, it) } ?: "")

/** Hand-entered monthly budgets by name. */
fun handBudgets(values: Map<String, String>): Map<String, Int> = values.entries
    .filter { it.key.startsWith(BUDGET_PREFIX) && it.value.isNotEmpty() }
    .mapNotNull { (_, value) ->
        try {
            val o = JSONObject(value)
            o.getString("name") to o.getInt("usd")
        } catch (e: JSONException) {
            null
        }
    }.toMap()

fun storedCosts(values: Map<String, String>): List<PlannedCost> = values.entries
    .filter { it.key.startsWith(ITEM_PREFIX) && it.value.isNotEmpty() }
    .mapNotNull { (key, value) -> PlannedCost.decode(key.removePrefix(ITEM_PREFIX), value) }

/**
 * Every recorded cost as it stands now: a task's cost follows the task to its
 * new day, counts as paid once the task is done, and goes with a deleted task.
 */
fun plannedCosts(
    values: Map<String, String>, tasks: List<SyncTask>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(),
): List<PlannedCost> {
    val byId = tasks.associateBy { it.id }
    return storedCosts(values).mapNotNull { cost ->
        if (!cost.item.startsWith("t:")) return@mapNotNull cost
        val task = byId[cost.item.removePrefix("t:")] ?: return@mapNotNull null
        val pin = task.pinned.firstOrNull()
        val day = (pin?.start ?: task.deadlineEpochMillis?.let(java.time.Instant::ofEpochMilli))?.atZone(zone)?.toLocalDate()
        // A locked block gives the task's hours.
        val minute = pin?.start?.atZone(zone)?.let { it.hour * 60 + it.minute }
        // A task with no date of its own that was not done yesterday is still ahead.
        cost.copy(
            title = task.title,
            day = day ?: if (task.completed) cost.day else maxOf(cost.day, today),
            paid = cost.paid || task.completed,
            minute = minute,
            endMinute = if (minute == null) null else minute + pin!!.duration.toMinutes().toInt(),
        )
    }.sortedWith(compareBy<PlannedCost> { it.day }.thenBy { it.minute ?: END_OF_DAY }.thenBy { it.item })
}

/** [available] is what is left for this one after those before it; null when nothing says. */
data class CostFit(val cost: PlannedCost, val budgeted: Int?, val available: Int?) {
    val short: Boolean get() = available != null && !cost.paid && available < cost.dollars
}

private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

/**
 * A YNAB category: its available figure already reflects what was spent, so
 * only unpaid costs from today on come out of it first. A hand-entered budget
 * is a month's money, and nothing else records spending, so every cost earlier
 * in the month comes out.
 */
fun costFit(
    cost: PlannedCost, all: List<PlannedCost>, ynab: List<YnabCategoryBalance>, hand: Map<String, Int>,
    today: LocalDate,
): CostFit {
    val before = all.takeWhile { it.item != cost.item }.filter { same(it.category, cost.category) }
    val category = ynab.firstOrNull { same(it.name, cost.category) }
    if (category != null) {
        val available = if (cost.day < today) null else {
            category.dollars - before.filter { !it.paid && it.day >= today }.sumOf { it.dollars }
        }
        return CostFit(cost, category.budgeted, available)
    }
    val budget = hand.entries.firstOrNull { same(it.key, cost.category) }?.value
    val month = java.time.YearMonth.from(cost.day)
    return CostFit(cost, budget, budget?.minus(before.filter { java.time.YearMonth.from(it.day) == month }.sumOf { it.amount }))
}

fun costFits(
    values: Map<String, String>, tasks: List<SyncTask>, ynab: List<YnabCategoryBalance>, today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
): List<CostFit> {
    val all = plannedCosts(values, tasks, today, zone)
    val hand = handBudgets(values)
    return all.map { costFit(it, all, ynab, hand, today) }
}

/** A day's total and whether any of it is short. */
data class DayCost(val dollars: Int, val short: Boolean)

fun dayCost(fits: List<CostFit>, day: LocalDate): DayCost? {
    val of = fits.filter { it.cost.day == day }
    return if (of.isEmpty()) null else DayCost(of.sumOf { it.cost.dollars }, of.any { it.short })
}

/** The costs on this device. The sync adds them to the change log and takes others' back. */
class CostFile(private val file: File) {
    fun load(): Map<String, HourValue> = try {
        val o = JSONObject(file.readText())
        o.keys().asSequence().mapNotNull { key ->
            val value = o.getJSONObject(key)
            CostSeal.open(value.getString("v"))?.let { key to HourValue(it, value.getLong("at")) }
        }.toMap()
    } catch (e: IOException) {
        emptyMap()
    } catch (e: JSONException) {
        emptyMap()
    }

    fun values(): Map<String, String> = load().mapValues { it.value.value }

    /** A change made here, stamped later than what it replaces. */
    fun change(changes: Map<String, String>, now: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        val all = load()
        save(all + changes.mapValues { (key, value) -> HourValue(value, maxOf(now, (all[key]?.at ?: 0) + 1)) })
    }

    /** Takes what is newer in [theirs]; true when a value changed. */
    fun take(theirs: Map<String, HourValue>): Boolean = synchronized(LOCK) {
        val all = load()
        val newer = theirs.filter { (key, it) -> all[key].let { mine -> mine == null || it.at >= mine.at && it != mine } }
        if (newer.isEmpty()) return@synchronized false
        save(all + newer)
        newer.any { (key, it) -> it.value != (all[key]?.value ?: "") }
    }

    private fun save(values: Map<String, HourValue>) {
        file.parentFile?.mkdirs()
        val o = JSONObject()
        values.forEach { (key, it) -> o.put(key, JSONObject().put("v", CostSeal.seal(it.value)).put("at", it.at)) }
        writeAtomically(file, o.toString())
    }

    private companion object {
        val LOCK = Any()
    }
}
