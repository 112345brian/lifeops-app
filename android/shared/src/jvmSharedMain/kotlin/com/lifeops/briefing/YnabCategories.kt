package com.lifeops.briefing

import com.lifeops.briefing.data.YnabCategoryBalance
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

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
    val shown = (0 until categories.length()).map { categories.getJSONObject(it) }
        .filterNot { it.optBoolean("hidden", false) || it.optBoolean("deleted", false) }
    return categoryBalances(
        shown.map { it.optString("name") to it.optLong("balance") },
        shown.filter { it.has("budgeted") }.associate { it.optString("name") to it.optLong("budgeted") },
    )
}
