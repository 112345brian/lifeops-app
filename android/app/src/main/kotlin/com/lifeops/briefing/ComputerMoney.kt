package com.lifeops.briefing

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/** The money figures the computer last sent, kept until it sends others. */
internal object ComputerMoney {
    private fun prefs(context: Context) = context.getSharedPreferences("computer_money", Context.MODE_PRIVATE)

    fun received(context: Context, money: JSONObject) {
        val report = MoneyReport.fromJson(money) ?: return
        prefs(context).edit().putString("report", report.toJson().toString()).apply()
    }

    /** Null while sync is off. */
    fun report(context: Context): MoneyReport? {
        if (!PhoneCloud.isOn(context)) return null
        val stored = prefs(context).getString("report", null) ?: return null
        return try {
            MoneyReport.fromJson(JSONObject(stored))
        } catch (e: JSONException) {
            null
        }
    }

    fun forget(context: Context) = prefs(context).edit().clear().apply()

    /** Whether money is shown at all: a token here, or figures from the computer. */
    fun available(context: Context): Boolean =
        WidgetConfigStore.getYnabToken(context) != null || report(context)?.reading != null
}
