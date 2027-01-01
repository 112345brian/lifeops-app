package com.lifeops.briefing

import android.content.Context

/**
 * What may ask the model without being asked to. The first two ran whenever a
 * key was there, so they start on; the briefing sends headlines out only once
 * switched on.
 */
internal data class AiUses(val digest: Boolean = true, val payees: Boolean = true, val briefing: Boolean = false) {
    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("lifeops_ai_uses", Context.MODE_PRIVATE)

        fun load(context: Context) = AiUses(
            prefs(context).getBoolean("digest", true), prefs(context).getBoolean("payees", true),
            prefs(context).getBoolean("briefing", false),
        )

        fun save(context: Context, value: AiUses) {
            prefs(context).edit().putBoolean("digest", value.digest).putBoolean("payees", value.payees)
                .putBoolean("briefing", value.briefing).apply()
        }
    }
}
