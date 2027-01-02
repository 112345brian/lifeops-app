package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.provider.CalendarContract
import androidx.room.Room
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.withOwnedTasks
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.rules.RuleEngine
import com.lifeops.briefing.rules.RuleStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.routines.setRoutineOff
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.ui.TaskView

/** A built-in switched off is kept, and nothing uses it until it is on again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoutineSwitchTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val now = LocalDateTime.parse("2027-01-04T12:00:00")
    private val instant = now.atZone(zone).toInstant()
    private val builtIns = setOf("gym", "partner", "friends", "meal")
    private lateinit var db: LifeOpsDatabase

    private val shown
        get() = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.tag }.toSet()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        Robolectric.setupContentProvider(FakeCalendars::class.java, CalendarContract.AUTHORITY)
        shadowOf(context).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        )
        for (name in listOf("reminder_outputs", "lifeops_reminders", "lifeops_calendar", "rules",
            "lifeops_routine_tasks", "lifeops_routine_removals", "lifeops_sticky_nudges", "lifeops_gym_booked")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
        runBlocking {
            // Long enough ago that all four are due.
            for (id in builtIns) done(id, "2026-12-01T12:00:00")
        }
    }

    @After fun close() = db.close()

    private suspend fun done(id: String, local: String) = db.tick(id, local)

    private suspend fun tasksOf(id: String) = db.ownedTaskDao().getAll().map { it.toSync() }.filter { it.routine?.id == id }

    private suspend fun switch(id: String, on: Boolean) =
        RoutineSwitch.set(context, db, id, on, instant, zone, changed = {})

    private suspend fun allOff() = builtIns.forEach { switch(it, false) }

    @Test fun offKeepsTheRowSettingsAndHistory_andOnRestoresThem() = runBlocking {
        db.saveRoutine(db.routine("gym")!!.copy(timesPerWindow = 2, constraintsJson = """{"floor":1}"""))
        val edited = db.routine("gym")!!
        switch("gym", false)

        assertEquals(edited.copy(off = true), db.routine("gym"))
        assertEquals(1, db.doneMillis("gym").size)
        assertTrue("gym" !in RoutineLog.load(db, now).map { it.routine.id })

        switch("gym", true)
        assertEquals(edited, db.routine("gym"))
        assertTrue("gym" in RoutineLog.load(db, now).map { it.routine.id })
    }

    @Test fun seedingAgainDoesNotTurnOneBackOn() = runBlocking {
        allOff()
        assertTrue(RoutineLog.load(db, now).isEmpty())
        assertTrue(routinesWithDefaults(db).isEmpty())
    }

    @Test fun aRoutineNeverSavedCanBeSwitchedOff() = runBlocking {
        tasksOf("meal").forEach { db.ownedTaskDao().deleteById(it.id) }
        switch("meal", false)
        assertTrue("meal" !in routinesWithDefaults(db).map { it.id })
    }

    @Test fun onlyBuiltInsCanBeSwitched() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { switch("plants", false) } }
    }

    @Test fun blankAndUnreadableConstraintsStaySwitchable() = runBlocking {
        for (constraints in listOf(null, "", "  ", "{not json")) {
            db.saveRoutine(db.routine("gym")!!.copy(constraintsJson = constraints, off = false))
            switch("gym", false)
            assertEquals(constraints, db.routine("gym")!!.constraintsJson)
            assertTrue("gym" !in routinesWithDefaults(db).map { it.id })
        }
    }

    @Test fun offRaisesNoReminder_andTakesBackTheOneShown() = runBlocking {
        runRoutineOnDue(context, db, now, gymPlanned = false)
        assertTrue("routine:partner" in shown)

        switch("partner", false)
        assertTrue("routine:partner" !in shown)
        runRoutineOnDue(context, db, now.plusHours(1), gymPlanned = false)
        assertTrue("routine:partner" !in shown)

        switch("partner", true)
        runRoutineOnDue(context, db, now.plusHours(2), gymPlanned = false)
        assertTrue("routine:partner" in shown)
    }

    @Test fun offHidesItsTaskAndTakesNoPlannedTime_andOnShowsTheSameOne() = runBlocking {
        db.saveRoutine(db.routine("meal")!!.copy(onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        runRoutineOnDue(context, db, now, gymPlanned = false)
        suspend fun open() = tasksOf("meal").single { !it.completed }
        suspend fun entity() = db.ownedTaskDao().getById(open().id)!!
        val id = open().id
        assertTrue(TaskView.All.holds(open()))
        assertTrue(open().remainingDurationMillis > 0)

        switch("meal", false)
        runRoutineOnDue(context, db, now.plusHours(1), gymPlanned = false)

        assertEquals(id, open().id)
        assertTrue(!TaskView.All.holds(open()))
        assertTrue(!TaskView.Inbox.holds(open()))
        assertEquals(0L, open().remainingDurationMillis)
        assertEquals(0L, entity().remainingDurationMillis)
        assertTrue(withOwnedTasks(emptyList(), db.ownedTaskDao().getAll()).none { it.id == id })

        switch("meal", true)
        runRoutineOnDue(context, db, now.plusHours(2), gymPlanned = false)
        assertEquals(id, open().id)
        assertTrue(TaskView.All.holds(open()))
        assertTrue(entity().remainingDurationMillis > 0)
    }

    @Test fun offForecastsNoCalendarEntry() = runBlocking {
        for (id in listOf("partner", "friends", "meal")) done(id, "2027-01-03T12:00:00")
        assertTrue(routineMoments(db, instant, zone).isNotEmpty())
        allOff()
        assertTrue(routineMoments(db, instant, zone).isEmpty())
    }

    @Test fun offNudgesNothing() = runBlocking {
        assertTrue(computeSocialNudges(db, now).isNotEmpty())
        assertTrue(computeMealNudge(db, now) != null)
        allOff()
        assertTrue(computedNudges(db, now, null).isEmpty())
    }

    @Test fun offGymPlansAndBooksNothing() = runBlocking {
        switch("gym", false)
        assertEquals(GymPlan(), computeGymPlanRespectingBlocks(db, now))
        assertNull(gymRingIfOn(db, now))
        val created = mutableListOf<Map<String, Any?>>()
        val plan = runGymPlanCycle(
            db, { GymPlanFetchResult(emptyList(), emptyList(), emptySet()) }, emptyList(),
            object : GymTaskCreator {
                override fun create(body: Map<String, Any?>) { created += body }
            },
            object : GymTaskDeleter {
                override fun delete(id: String) = Unit
            },
            now, booked = PrefsGymBookedStore(context),
        )
        assertEquals(GymPlan(), plan)
        assertTrue(created.isEmpty())
    }

    @Test fun offForgetsGymBookingsAndItsAlert() = runBlocking {
        PrefsGymBookedStore(context).addGym(now.toLocalDate().plusDays(1))
        StickyNudges.publish(context, StickyNudges.GYM, "GO", now.toLocalDate())
        switch("gym", false)
        assertTrue(PrefsGymBookedStore(context).gymDates().isEmpty())
        assertTrue(StickyNudges.active(context, now.toLocalDate()).isEmpty())
    }

    @Test fun offGymBlocksAreTakenOutOfFlowSavvy() = runBlocking {
        switch("gym", false)
        val deleted = mutableListOf<String>()
        val remote = object : RoutineTaskRemover {
            override fun openTaskIds(marker: String) = listOf("on-due")
            override fun plannedGymIds() = listOf("booked")
            override fun delete(id: String) { deleted += id }
        }
        RoutineRemoval.cleanFlowSavvy(context, db, remote)
        assertEquals(setOf("on-due", "booked"), deleted.toSet())
    }

    @Test fun theTickLeavesOffFiguresOut_andClearsStoredOnes() = runBlocking {
        BriefingStore.updateBriefing(context) {
            it.copy(gymLast7d = 1, gymTarget = 4, partnerDaysSince = 9, friendDaysSince = 9)
        }
        builtIns.forEach { db.setRoutineOff(it, true) }
        val result = runComputeTick(db, EmptyFlowSavvyFetch, null, now)
        assertNull(result.nextTasks.gymRing)
        assertNull(result.gymLast7d)
        assertNull(result.partnerDaysSince)
        assertTrue(result.attention.reasons.none { it.domain.name == "GYM" })

        applyComputeTickResult(context, result)
        val stored = BriefingStore.read(context).briefing!!
        assertNull(stored.gymLast7d)
        assertNull(stored.partnerDaysSince)
        assertNull(stored.friendDaysSince)
    }

    @Test fun screensAndWidgetsDrawNothingOfAnOffRoutine() = runBlocking {
        val stale = BriefingState.empty().copy(gymLast7d = 1, gymTarget = 4, partnerDaysSince = 9, friendDaysSince = 3)
        BriefingStore.updateBriefing(context) { stale }
        val drawn = stale.withoutRoutines(setOf("gym", "partner"))
        assertNull(drawn.gymLast7d)
        assertNull(drawn.partnerDaysSince)
        assertEquals(3, drawn.friendDaysSince)
        // Read through the app's own database, as the screens do.
        val own = LifeOpsDatabase.getInstance(context)
        own.setRoutineOff("gym", true)
        try {
            assertNull(TodayRepository.load(context).briefing.gymLast7d)
        } finally {
            own.setRoutineOff("gym", false)
        }
    }

    @Test fun aScriptNamingAnOffRoutineStillRuns() = runBlocking {
        allOff()
        val input = RoutineRules.input(context, db, now)
        assertTrue(input.routines.isEmpty())
        assertEquals(builtIns, input.removed.map { it.id }.toSet())
        RuleStore(context).script = "function rules(input) {}"
        // The script itself runs in shared's tests; QuickJS does not load in these.
        val engine = RuleEngine { _, _ -> """{"routines":{"partner":{"due":true}}}""" }
        val ruled = RoutineRules.current(context, db, now, engine)
        assertNull(RuleStore(context).error)
        assertTrue(ruled.states.isEmpty())
    }

    @Test fun theDigestSaysNothingAboutAnOffRoutine() = runBlocking {
        allOff()
        val facts = buildDigestFacts(db, now)
        for (key in listOf("gym_done", "gym_target", "saw_partner", "saw_friends")) assertTrue(key, !facts.has(key))
    }

    /** A new reader of every routine has to decide what "off" means to it, then be listed here. */
    @Test fun everyReaderOfAllRoutinesIsKnown() {
        val whole = Regex("""\.routines\(\)|\bobserveRoutines\(\)|routineDao(\(\))?\s*\.\s*(getAll|observeAll)\b|RoutineDefaults\.ALL""")
        val readers = File("src/main/kotlin/com/lifeops/briefing").walk()
            .filter { it.extension == "kt" && whole.containsMatchIn(it.readText()) }
            .map { it.name }.toSet()
        assertEquals(
            setOf(
                // The store itself, which every other reader goes through.
                "RoutineStore.kt", "RoutineDao.kt",
                // Carries an off routine over as off.
                "RoutineCarryOver.kt",
                "BriefingWidget.kt", "RoutineRemoval.kt", "RoutineRules.kt",
                // Hours names every routine that uses a set, off ones too.
                "SettingsPages.kt", "SettingsScreen.kt",
                // Offers the off built-ins while there is nothing else to show.
                "RoutineScreens.kt", "WidgetConfigActivity.kt",
            ),
            readers,
        )
    }
}
