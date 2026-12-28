package com.lifeops.briefing

import android.content.Context

/** What the daily YNAB run may change on its own. */
internal data class YnabAutomation(val categorize: Boolean, val cover: Boolean) {
    companion object {
        private fun prefs(context: Context) =
            context.getSharedPreferences("lifeops_ynab_automation", Context.MODE_PRIVATE)

        /**
         * Decides the switches once, the first time the app looks: on for a
         * phone already connected to YNAB, which has had both running, off
         * for one that connects later.
         */
        fun seed(context: Context, connected: Boolean) {
            if (!prefs(context).contains("categorize")) save(context, YnabAutomation(connected, connected))
        }

        fun load(context: Context) = YnabAutomation(
            prefs(context).getBoolean("categorize", false),
            prefs(context).getBoolean("cover", false),
        )

        fun save(context: Context, value: YnabAutomation) {
            prefs(context).edit().putBoolean("categorize", value.categorize).putBoolean("cover", value.cover).apply()
        }
    }
}
