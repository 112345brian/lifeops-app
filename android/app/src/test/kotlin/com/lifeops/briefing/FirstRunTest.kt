package com.lifeops.briefing

import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.offIds
import com.lifeops.briefing.routines.RoutineLog
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class FirstRunTest {
    private val context = RuntimeEnvironment.getApplication()
    private val opened = mutableListOf<LifeOpsDatabase>()

    private fun open(name: String) = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
        .addCallback(FirstRun.databaseCallback(context)).allowMainThreadQueries().build().also { opened += it }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        forgetAppDatabase()
    }

    /** The app's one database outlives a test, so one test's hours would be another's. */
    @Before
    fun forgetAppDatabase() {
        LifeOpsDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.let { field ->
            (field.get(null) as LifeOpsDatabase?)?.close()
            field.set(null, null)
        }
    }

    private fun asks() = context.getSharedPreferences("first_run", 0).getBoolean("askSetup", false)

    @Test
    fun `a new install has every built-in off and asks for hours`() = runBlocking {
        val db = open("new.db")
        assertEquals(RoutineDefaults.ALL.map { it.id }.toSet(), db.routineDao().offIds())
        assertTrue(asks())
        // What fills in missing built-ins leaves them off, and none is shown.
        assertTrue(RoutineLog.load(db, LocalDateTime.now()).isEmpty())
        // Off, not gone: each keeps its settings for switching on.
        assertEquals(RoutineDefaults.ALL.map { it.copy(off = true) }.toSet(), db.routineDao().getAll().toSet())
    }

    @Test
    fun `an existing install is not touched`() = runBlocking {
        Room.databaseBuilder(context, LifeOpsDatabase::class.java, "old.db").allowMainThreadQueries().build().let {
            it.routineDao().insertIfAbsent(RoutineDefaults.ALL)
            it.close()
        }
        val db = open("old.db")
        assertEquals(emptySet<String>(), db.routineDao().offIds())
        assertFalse(asks())
    }

    @Test
    fun `the hours and days answered are what planning uses`() = runBlocking {
        FirstRun.save(context, 5, DayOfWeek.entries.toSet() - DayOfWeek.SUNDAY)
        val hours = planningHours(context)
        assertEquals(Duration.ofHours(5), hours.perDay)
        assertEquals(Duration.ZERO, hours.weekly[DayOfWeek.SUNDAY])
        assertFalse(asks())
    }

    @Test
    fun `the answer offered writes nothing, so synced hours survive it`() = runBlocking {
        FirstRun.save(context, 3, DayOfWeek.entries.toSet())
        assertTrue(LifeOpsDatabase.getInstance(context).hourSettingDao().getAll().none { it.key.startsWith("max") })
    }
}
