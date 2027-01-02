package com.lifeops.briefing

import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.routines.offRoutineIds
import com.lifeops.briefing.routines.routines
import com.lifeops.briefing.routines.setRoutineOff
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
        assertEquals(RoutineDefaults.ALL.map { it.id }.toSet(), db.offRoutineIds())
        assertTrue(asks())
        // What fills in missing built-ins leaves them off, and none is shown.
        assertTrue(RoutineLog.load(db, LocalDateTime.now()).isEmpty())
        // Off, not gone: each keeps its settings for switching on.
        assertEquals(RoutineDefaults.ALL.map { it.copy(off = true) }.toSet(), db.routines().toSet())
    }

    @Test
    fun `an existing install is not touched`() = runBlocking {
        Room.databaseBuilder(context, LifeOpsDatabase::class.java, "old.db").allowMainThreadQueries().build().let {
            it.routineDao().insertIfAbsent(RoutineDefaults.ALL)
            it.close()
        }
        val db = open("old.db")
        assertEquals(emptySet<String>(), db.offRoutineIds())
        assertFalse(asks())
    }

    private val week = DayOfWeek.entries.toSet()

    /** A new install's database, made as a first start makes it. */
    private fun newInstall(): LifeOpsDatabase {
        context.deleteDatabase(LifeOpsDatabase.DATABASE_NAME)
        context.getSharedPreferences("first_run", 0).edit().clear().commit()
        FirstRun.pending(context)
        return LifeOpsDatabase.getInstance(context)
    }

    private suspend fun answer(vararg picks: Pick, hours: Int = 3, days: Set<DayOfWeek> = week) {
        val before = FirstRun.current(context)
        FirstRun.save(context, before, SetupAnswers(picks.toSet(), hours, days), changed = {})
    }

    private suspend fun wroteHours() =
        LifeOpsDatabase.getInstance(context).hourSettingDao().getAll().any { it.key.startsWith("max") }

    @Test
    fun `a new install starts with nothing picked`() = runBlocking {
        newInstall()
        assertEquals(SetupAnswers(emptySet(), 3, week), FirstRun.current(context))
        assertFalse(FirstRun.wantsTasks(context))
    }

    @Test
    fun `each pick turns on only its own part`() = runBlocking {
        val builtIns = RoutineDefaults.ALL.map { it.id }.toSet()
        for (pick in Pick.entries) {
            val db = newInstall()
            answer(pick)
            assertEquals(pick.name, builtIns - setOfNotNull(pick.routine), db.offRoutineIds())
            assertEquals(pick.name, pick == Pick.TASKS, FirstRun.wantsTasks(context))
            assertFalse(pick.name, wroteHours())
            assertFalse(pick.name, asks())
            db.close()
            forgetAppDatabase()
        }
        // Every built-in routine has a pick.
        assertEquals(builtIns, Pick.entries.mapNotNull { it.routine }.toSet())
    }

    @Test
    fun `nothing picked is a plain task app`() = runBlocking {
        val db = newInstall()
        answer()
        assertEquals(RoutineDefaults.ALL.size, db.offRoutineIds().size)
        assertFalse(wroteHours())
    }

    @Test
    fun `hours are asked for tasks only`() = runBlocking {
        newInstall()
        answer(Pick.GYM, hours = 9)
        assertFalse(wroteHours())
    }

    @Test
    fun `the hours and days answered are what planning uses`() = runBlocking {
        newInstall()
        answer(Pick.TASKS, hours = 5, days = week - DayOfWeek.SUNDAY)
        val hours = planningHours(context)
        assertEquals(Duration.ofHours(5), hours.perDay)
        assertEquals(Duration.ZERO, hours.weekly[DayOfWeek.SUNDAY])
    }

    @Test
    fun `running it again starts from what is in use and can change it`() = runBlocking {
        val db = newInstall()
        answer(Pick.TASKS, Pick.GYM, hours = 5, days = week - DayOfWeek.SUNDAY)
        assertEquals(SetupAnswers(setOf(Pick.TASKS, Pick.GYM), 5, week - DayOfWeek.SUNDAY), FirstRun.current(context))
        answer(Pick.TASKS, Pick.MEALS, hours = 5, days = week - DayOfWeek.SUNDAY)
        assertEquals(setOf("gym", "partner", "friends"), db.offRoutineIds())
        assertEquals(Duration.ZERO, planningHours(context).weekly[DayOfWeek.SUNDAY])
    }

    @Test
    fun `an existing install run again with no change keeps everything`() = runBlocking {
        // Made before setup existed: routines on, and never asked.
        val db = newInstall()
        context.getSharedPreferences("first_run", 0).edit().clear().commit()
        RoutineDefaults.ALL.forEach { db.setRoutineOff(it.id, false) }
        val before = FirstRun.current(context)
        assertTrue(Pick.TASKS in before.picks)
        FirstRun.save(context, before, before, changed = {})
        assertEquals(emptySet<String>(), db.offRoutineIds())
        assertFalse(wroteHours())
    }
}
