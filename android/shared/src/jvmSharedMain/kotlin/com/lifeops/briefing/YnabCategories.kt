package com.lifeops.briefing

import com.lifeops.briefing.data.YnabCategoryBalance
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

fun fetchYnabCategoryBalances(token: String, budget: String): List<YnabCategoryBalance> {
    val encodedBudget = URLEncoder.encode(budget, StandardCharsets.UTF_8.name())
    val url = "https://api.ynab.com/v1/budgets/$encodedBudget/months/current"
    val body = httpRequest(
        url = url,
        method = "GET",
        headers = mapOf("Authorization" to "Bearer $token"),
        connectTimeoutMs = 10_000,
        readTimeoutMs = 15_000,
        requireExactCode = HttpURLConnection.HTTP_OK,
    )
    val categories = JSONObject(body).getJSONObject("data").getJSONObject("month").getJSONArray("categories")
    return (0 until categories.length()).mapNotNull { i ->
        val category = categories.getJSONObject(i)
        if (category.optBoolean("hidden", false) || category.optBoolean("deleted", false)) return@mapNotNull null
        val name = category.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        // Matches lifeops/gather.py's round() on the same milliunit balance
        // -- truncating toward zero here would both disagree with the
        // server's figure for the same category and mask a small negative
        // (over-budget) balance as $0.
        YnabCategoryBalance(name = name, dollars = (category.optInt("balance") / 1000.0).roundToInt())
    }.sortedBy { it.name.lowercase() }
}
