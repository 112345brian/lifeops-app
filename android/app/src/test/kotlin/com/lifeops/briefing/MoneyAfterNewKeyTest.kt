package com.lifeops.briefing

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MoneyAfterNewKeyTest {
    private val context = RuntimeEnvironment.getApplication()
    private val gate = context.getSharedPreferences(WidgetKeys.YNAB_REFRESH_PREFS_NAME, Context.MODE_PRIVATE)

    // The old key's figures are dropped, so waiting out the interval would show no money at all.
    @Test fun aChangedKeyAsksForMoneyAtOnce() {
        gate.edit().putLong(KEY_MONEY_PULLED_AT, System.currentTimeMillis()).apply()
        assertTrue(PhoneCloud.setKey(context, null))
        assertFalse(gate.contains(KEY_MONEY_PULLED_AT))
    }
}
