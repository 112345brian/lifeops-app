package com.lifeops.briefing

import com.lifeops.briefing.data.LifeOpsDatabase
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiUsesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val sunday = LocalDateTime.of(2026, 8, 2, 18, 0)

    @Before fun clear() {
        context.getSharedPreferences(DIGEST_GATE_PREFS_NAME, 0).edit().clear().apply()
        ShadowLog.clear()
    }

    /** How often the digest got as far as asking for a model. */
    private fun asked(): Int = runBlocking {
        runWeeklyDigestIfDue(context, LifeOpsDatabase.getInstance(context), sunday)
        ShadowLog.getLogsForTag("WeeklyDigest").size
    }

    @Test fun bothAreOnUntilSwitchedOff() = assertEquals(AiUses(digest = true, payees = true), AiUses.load(context))

    @Test fun theDigestAsksWhenOn() = assertEquals(1, asked())

    @Test fun theDigestStopsBeforeTheModelWhenOff() {
        AiUses.save(context, AiUses(digest = false))
        assertEquals(0, asked())
    }
}
