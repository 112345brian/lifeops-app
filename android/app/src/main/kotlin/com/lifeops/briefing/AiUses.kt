package com.lifeops.briefing

import android.content.Context

/** What may ask the model without being asked to. Both ran whenever a key was there, so both start on. */
internal data class AiUses(val digest: Boolean = true, val payees: Boolean = true) {
    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("lifeops_ai_uses", Context.MODE_PRIVATE)

        fun load(context: Context) =
            AiUses(prefs(context).getBoolean("digest", true), prefs(context).getBoolean("payees", true))

        fun save(context: Context, value: AiUses) {
            prefs(context).edit().putBoolean("digest", value.digest).putBoolean("payees", value.payees).apply()
        }
    }
}
