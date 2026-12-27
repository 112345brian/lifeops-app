package com.lifeops.briefing

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

/** The group YNAB keeps for itself (Ready to Assign, Uncategorized). */
internal const val YNAB_INTERNAL_GROUP = "Internal Master Category"

/** One category's budgeted amount, as it was and as it should become (milliunits). */
internal data class CoverMove(val categoryId: String, val from: Int, val to: Int)

internal const val KEY_PENDING_COVER = "pending_cover"

internal fun coverMoves(cover: List<YnabCoverAction>, month: YnabMonth): List<CoverMove> {
    val budgeted = month.categories.associate { it.id to it.budgeted }
    return cover.mapNotNull { mv -> budgeted[mv.categoryId]?.let { CoverMove(mv.categoryId, it, mv.budgeted) } }
}

/**
 * Makes the writes of [moves] that are still to do, judged against [month] as
 * it is now: done ones are left alone, and so is anything changed since. Debits
 * go first. If a source was changed, nothing is credited.
 */
internal fun applyCoverMoves(budgetWrite: YnabBudgetWriteClient, moves: List<CoverMove>, month: YnabMonth) {
    val now = month.categories.associate { it.id to it.budgeted }
    val (debits, credits) = moves.filter { it.from != it.to }.partition { it.to < it.from }
    var sourceChanged = false
    for (mv in debits) {
        when (now[mv.categoryId]) {
            mv.to -> Unit
            mv.from -> budgetWrite.setBudgeted(mv.categoryId, mv.to)
            else -> sourceChanged = true
        }
    }
    if (sourceChanged) return
    var failure: Exception? = null
    for (mv in credits) {
        if (now[mv.categoryId] != mv.from) continue
        // One category YNAB refuses must not keep the others waiting.
        try {
            budgetWrite.setBudgeted(mv.categoryId, mv.to)
        } catch (e: Exception) {
            failure = failure ?: e
        }
    }
    failure?.let { throw it }
}

/**
 * Covers overspending without ever taking the money twice. The moves are saved
 * before the first write; while some are unfinished, only those are retried and
 * no new cover is worked out. A new month drops them.
 */
internal fun coverOnce(
    prefs: SharedPreferences,
    budgetWrite: YnabBudgetWriteClient,
    cover: List<YnabCoverAction>,
    month: YnabMonth,
    now: LocalDateTime,
) {
    // YNAB's current month follows UTC.
    val period = YearMonth.from(now.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC)).toString()
    val moves = pendingCover(prefs, period) ?: coverMoves(cover, month).also { fresh ->
        if (fresh.isEmpty()) return
        val json = JSONArray(fresh.map { JSONObject().put("id", it.categoryId).put("from", it.from).put("to", it.to) })
        val saved = prefs.edit()
            .putString(KEY_PENDING_COVER, JSONObject().put("month", period).put("moves", json).toString())
            .commit()
        check(saved) { "could not record the cover moves" }
    }
    applyCoverMoves(budgetWrite, moves, month)
    prefs.edit().remove(KEY_PENDING_COVER).commit()
}

/** Null when nothing is unfinished this month. An unreadable record counts as nothing left to write. */
private fun pendingCover(prefs: SharedPreferences, period: String): List<CoverMove>? {
    val text = prefs.getString(KEY_PENDING_COVER, null) ?: return null
    return runCatching {
        val saved = JSONObject(text)
        if (saved.getString("month") != period) return null
        val moves = saved.getJSONArray("moves")
        (0 until moves.length()).map(moves::getJSONObject).map { CoverMove(it.getString("id"), it.getInt("from"), it.getInt("to")) }
    }.getOrDefault(emptyList())
}
