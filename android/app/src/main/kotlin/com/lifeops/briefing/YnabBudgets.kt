package com.lifeops.briefing

import java.net.HttpURLConnection
import org.json.JSONObject

/** The budgets this token can see, as id to name. */
internal fun fetchYnabBudgets(token: String): List<Pair<String, String>> {
    val body = httpRequest(
        url = "https://api.ynab.com/v1/budgets",
        method = "GET",
        headers = mapOf("Authorization" to "Bearer $token"),
        connectTimeoutMs = 10_000,
        readTimeoutMs = 15_000,
        requireExactCode = HttpURLConnection.HTTP_OK,
    )
    val budgets = JSONObject(body).getJSONObject("data").getJSONArray("budgets")
    return (0 until budgets.length()).map { budgets.getJSONObject(it).let { b -> b.getString("id") to b.getString("name") } }
}
