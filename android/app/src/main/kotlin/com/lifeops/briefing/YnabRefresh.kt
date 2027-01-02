package com.lifeops.briefing

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal suspend fun refreshYnabCategoriesIfConfigured(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
    val gatePrefs = context.getSharedPreferences(WidgetKeys.YNAB_REFRESH_PREFS_NAME, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    gatePrefs.edit()
        .putLong(WidgetKeys.KEY_LAST_YNAB_REFRESH_ATTEMPT_AT, now)
        .apply()
    val token = WidgetConfigStore.getYnabToken(context)
    if (token == null) {
        refreshFromComputer(context, gatePrefs, now, force)
        return@withContext
    }
    val budget = WidgetConfigStore.getYnabBudget(context)

    // Self-gate like PhoneWeather's reportWeatherIfDue: category balances
    // don't change fast enough to justify hitting the YNAB API on every
    // 15-min periodic-worker tick.
    if (!force && now - gatePrefs.getLong(WidgetKeys.KEY_LAST_YNAB_REFRESH_AT, 0L) < MIN_REFRESH_INTERVAL_MS) {
        gatePrefs.edit()
            .putString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, "cached")
            .apply()
        Log.i("YnabRefresh", "skipping YNAB category refresh: cached result is still fresh")
        return@withContext
    }

    val reading = try {
        moneySource(token, budget, computer = null)!!.read()
    } catch (e: Exception) {
        gatePrefs.edit()
            .putString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, "error")
            .putString(WidgetKeys.KEY_LAST_YNAB_REFRESH_ERROR, "${e::class.java.simpleName}: ${e.message}")
            .putInt(WidgetKeys.KEY_LAST_YNAB_REFRESH_COUNT, 0)
            .apply()
        Log.e("YnabRefresh", "error fetching YNAB category balances", e)
        return@withContext
    }
    gatePrefs.edit()
        .putLong(WidgetKeys.KEY_LAST_YNAB_REFRESH_AT, now)
        .putString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, "success")
        .remove(WidgetKeys.KEY_LAST_YNAB_REFRESH_ERROR)
        .putInt(WidgetKeys.KEY_LAST_YNAB_REFRESH_COUNT, reading.categories.size)
        .apply()
    Log.i("YnabRefresh", "refreshed ${reading.categories.size} YNAB category balances")
    applyMoney(context, reading)
}

/**
 * Mirrors lifeops/gather.py's fun_money: the sum of every category whose name is
 * in the (server-mirrored, user-configurable) discretionary set -- not a single
 * hardcoded category -- so this phone-side refresh can't silently disagree with
 * the server-pushed figure for the same budget. The same for every source.
 */
private suspend fun applyMoney(context: Context, reading: MoneyReading) {
    val discretionaryNames = WidgetConfigStore.getYnabDiscretionaryCategories(context)
    BriefingStore.updateBriefing(context) { current ->
        current.withMoney(reading, discretionaryNames.toSet())
            .copy(fetchedAtEpochMillis = System.currentTimeMillis())
    }
}

/**
 * Without a token the figures are the ones the computer read through Claude, if
 * it has any. With neither, every money figure is removed.
 */
private suspend fun refreshFromComputer(context: Context, gatePrefs: SharedPreferences, now: Long, force: Boolean) {
    if (PhoneCloud.isOn(context) &&
        (force || now - gatePrefs.getLong(KEY_MONEY_PULLED_AT, 0L) >= MIN_PULL_INTERVAL_MS)
    ) {
        try {
            val outbox = PhoneCloud.remote(context)?.getSuggestion()
            outbox?.let { JSONObject(it).optJSONObject("money") }?.let { ComputerMoney.received(context, it) }
            gatePrefs.edit().putLong(KEY_MONEY_PULLED_AT, now).apply()
        } catch (e: Exception) {
            // Offline: what is already here stays, with its age.
            Log.w("YnabRefresh", "could not read the computer's money figures", e)
        }
    }
    val source = moneySource(null, "", ComputerMoney.report(context))
    gatePrefs.edit()
        .putString(WidgetKeys.KEY_LAST_YNAB_REFRESH_STATUS, if (source == null) "no_token" else "computer")
        .putInt(WidgetKeys.KEY_LAST_YNAB_REFRESH_COUNT, source?.read()?.categories?.size ?: 0)
        .remove(WidgetKeys.KEY_LAST_YNAB_REFRESH_ERROR)
        .apply()
    val current = BriefingStore.read(context).briefing
    if (source != null) {
        val reading = source.read()
        val names = WidgetConfigStore.getYnabDiscretionaryCategories(context)
        // Redraws the widgets, so only when something differs.
        if (current == null || current.withMoney(reading, names.toSet()) != current) applyMoney(context, reading)
    } else if (current != null && current.withoutMoney() != current) {
        BriefingStore.updateBriefing(context) { it.withoutMoney() }
    }
}

private const val MIN_REFRESH_INTERVAL_MS = 45 * 60 * 1000L
private const val MIN_PULL_INTERVAL_MS = 30 * 60 * 1000L
internal const val KEY_MONEY_PULLED_AT = "money_pulled_at"
