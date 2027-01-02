package com.lifeops.briefing

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.YnabCategoryBalance
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import kotlin.math.roundToInt

/*
 * Where the money figures come from. A source only hands over category balances;
 * everything after that (which categories count, the sum, the projection, what
 * is shown) is the same for all of them.
 */

/** [asOfEpochMillis] is null for figures fetched just now, which show no age. */
data class MoneyReading(val categories: List<YnabCategoryBalance>, val asOfEpochMillis: Long? = null)

fun interface MoneySource {
    /** Throws when the figures cannot be read. */
    fun read(): MoneyReading
}

/**
 * The phone's own token when it has one, else what the computer read through
 * Claude. Null when there is neither, and then money is shown nowhere.
 */
fun moneySource(
    token: String?,
    budget: String,
    computer: MoneyReport?,
    fetch: (String, String) -> List<YnabCategoryBalance> = ::fetchYnabCategoryBalances,
): MoneySource? {
    if (token != null) return MoneySource { MoneyReading(fetch(token, budget)) }
    val reading = computer?.reading ?: return null
    return MoneySource { reading }
}

/** What the computer last found; [reading] is null when it has no way to YNAB. */
data class MoneyReport(val atEpochMillis: Long, val reading: MoneyReading?) {
    fun toJson(): JSONObject = JSONObject().put("at", atEpochMillis).also { o ->
        val categories = reading?.categories ?: return@also
        o.put("categories", JSONArray(categories.map { JSONObject().put("name", it.name).put("dollars", it.dollars).putOpt("budgeted", it.budgeted) }))
    }

    companion object {
        fun fromJson(o: JSONObject): MoneyReport? = try {
            val at = o.getLong("at")
            val categories = o.optJSONArray("categories")?.let { all ->
                (0 until all.length()).map { all.getJSONObject(it) }
                    .map {
                        YnabCategoryBalance(it.getString("name"), it.getInt("dollars"),
                            if (it.has("budgeted")) it.getInt("budgeted") else null)
                    }
            }
            MoneyReport(at, categories?.let { MoneyReading(it, at) })
        } catch (e: JSONException) {
            null
        }
    }
}

/** Both sources round and order alike. */
fun categoryBalances(
    milliunits: List<Pair<String, Long>>, budgeted: Map<String, Long> = emptyMap(),
): List<YnabCategoryBalance> =
    milliunits.filter { it.first.isNotBlank() }
        // Truncating would hide a small overspend as $0.
        .map { (name, amount) ->
            YnabCategoryBalance(name, (amount / 1000.0).roundToInt(), budgeted[name]?.let { (it / 1000.0).roundToInt() })
        }
        .sortedBy { it.name.lowercase() }

// "$1,234.56", "-$5.00" or "-5.00": anything else is refused rather than guessed.
private val AMOUNT = Regex("""(-?)[^\d,.\s-]{0,3}(-?)(\d{1,3}(?:,\d{3})*|\d+)(\.\d{1,3})?""")

private fun milliunits(text: String): Long? {
    val (sign, inner, whole, fraction) = AMOUNT.matchEntire(text.trim())?.destructured ?: return null
    val value = BigDecimal(whole.replace(",", "") + fraction).movePointRight(3).toLong()
    return if (sign == "-" || inner == "-") -value else value
}

/** The YNAB connector's `list_current_month` result. Null unless every category reads. */
fun parseConnectorMonth(text: String): List<YnabCategoryBalance>? {
    return try {
        val groups = JSONObject(text).getJSONArray("categories")
        val amounts = (0 until groups.length()).flatMap { g ->
            val categories = groups.getJSONObject(g).getJSONArray("categories")
            (0 until categories.length()).map { categories.getJSONObject(it) }
        }
        val available = amounts.map { it.getString("category_name") to (milliunits(it.getString("available")) ?: return null) }
        val assigned = amounts
            .mapNotNull { c -> milliunits(c.optString("assigned"))?.let { c.getString("category_name") to it } }.toMap()
        categoryBalances(available, assigned).takeIf { it.isNotEmpty() }
    } catch (e: JSONException) {
        null
    }
}

/** The spending money: the categories named in [discretionary] (lower case), added up. */
fun BriefingState.withMoney(reading: MoneyReading, discretionary: Set<String>): BriefingState = copy(
    ynabCategoryBalances = reading.categories,
    discretionaryCurrentDollars = if (discretionary.isEmpty()) {
        discretionaryCurrentDollars
    } else {
        reading.categories.filter { it.name.lowercase() in discretionary }.sumOf { it.dollars }
    },
    moneyAsOfEpochMillis = reading.asOfEpochMillis,
    moneyCounted = reading.categories.filter { it.name.lowercase() in discretionary }.map { it.name },
)

/** Every money figure gone, so that nothing draws a money tile or line. */
fun BriefingState.withoutMoney(): BriefingState = copy(
    ynabCategoryBalances = emptyList(),
    discretionaryDollars = null,
    discretionaryCurrentDollars = null,
    discretionaryTodayDollars = null,
    moneyAsOfEpochMillis = null,
    moneyCounted = emptyList(),
    reasons = reasons.filterNot { it.domain == "money" },
)

/** "5m", "3h", "2d". */
fun moneyAge(asOfEpochMillis: Long, now: Long): String {
    val minutes = (now - asOfEpochMillis).coerceAtLeast(0) / 60_000
    return when {
        minutes < 60 -> "${minutes}m"
        minutes < 24 * 60 -> "${minutes / 60}h"
        else -> "${minutes / (24 * 60)}d"
    }
}

/** A snapshot or figure this old is stale, on the widgets and on Today. */
const val STALE_THRESHOLD_MINUTES = 120L

/** The figure's age, only once it is stale. */
fun staleMoneyAge(asOfEpochMillis: Long, now: Long): String? =
    if ((now - asOfEpochMillis) / 60_000 < STALE_THRESHOLD_MINUTES) null else "${moneyAge(asOfEpochMillis, now)} ago"
