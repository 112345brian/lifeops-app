package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.provider.CalendarContract
import androidx.room.Room
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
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
            db.routineDao().insertIfAbsent(RoutineDefaults.ALL)
            // Long enough ago that all four are due.
            for (id in builtIns) done(id, "2026-12-01T12:00:00")
        }
    }

    @After fun close() = db.close()

    private suspend fun done(id: String, local: String) {
        db.historyEventDao().insert(
            HistoryEventEntity(
                domain = id, timestampEpochMillis = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli(),
                eventType = HistoryEventEntity.EVENT_COMPLETED,
            ),
        )
    }

    private suspend fun switch(id: String, on: Boolean) =
        RoutineSwitch.set(context, db, id, on, instant, zone, changed = {})

    private suspend fun allOff() = builtIns.forEach { switch(it, false) }

    @Test fun offKeepsTheRowSettingsAndHistory_andOnRestoresThem() = runBlocking {
        val edited = db.routineDao().getById("gym")!!.copy(timesPerWindow = 2, constraintsJson = """{"floor":1}""")
        db.routineDao().upsert(edited)
        switch("gym", false)

        assertEquals(edited.copy(off = true), db.routineDao().getById("gym"))
        assertEquals(1, db.historyEventDao().getTimestampsIsoForDomain("gym").size)
        assertTrue("gym" !in RoutineLog.load(db, now).map { it.routine.id })

        switch("gym", true)
        assertEquals(edited, db.routineDao().getById("gym"))
        assertTrue("gym" in RoutineLog.load(db, now).map { it.routine.id })
    }

    @Test fun seedingAgainDoesNotTurnOneBackOn() = runBlocking {
        allOff()
        assertTrue(RoutineLog.load(db, now).isEmpty())
        assertTrue(routinesWithDefaults(db).isEmpty())
    }

    @Test fun aRoutineNeverSavedCanBeSwitchedOff() = runBlocking {
        db.routineDao().deleteById("meal")
        switch("meal", false)
        assertTrue("meal" !in routinesWithDefaults(db).map { it.id })
    }

    @Test fun onlyBuiltInsCanBeSwitched() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { switch("plants", false) } }
    }

    @Test fun blankAndUnreadableConstraintsStaySwitchable() = runBlocking {
        for (constraints in listOf(null, "", "  ", "{not json")) {
            db.routineDao().upsert(db.routineDao().getById("gym")!!.copy(constraintsJson = constraints, off = false))
            switch("gym", false)
            assertEquals(constraints, db.routineDao().getById("gym")!!.constraintsJson)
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

    @Test fun offDeletesItsOpenTask_andOnMakesItAgain() = runBlocking {
        db.routineDao().upsert(db.routineDao().getById("meal")!!.copy(onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        runRoutineOnDue(context, db, now, gymPlanned = false)
        assertEquals(listOf("meal"), db.ownedTaskDao().getAll().map { it.sourceId })

        switch("meal", false)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
        runRoutineOnDue(context, db, now.plusHours(1), gymPlanned = false)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())

        switch("meal", true)
        runRoutineOnDue(context, db, now.plusHours(2), gymPlanned = false)
        assertEquals(listOf("meal"), db.ownedTaskDao().getAll().map { it.sourceId })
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
        builtIns.forEach { db.routineDao().setOff(it, true) }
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
        own.routineDao().insertIfAbsent(RoutineDefaults.ALL)
        own.routineDao().setOff("gym", true)
        try {
            assertNull(TodayRepository.load(context).briefing.gymLast7d)
        } finally {
            own.routineDao().setOff("gym", false)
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

    /** A new reader of the routine table has to decide what "off" means to it, then be listed here. */
    @Test fun everyReaderOfTheWholeRoutineTableIsKnown() {
        val whole = Regex("""routineDao(\(\))?\s*\.\s*(getAll|observeAll)\b|RoutineDefaults\.ALL""")
        val readers = File("src/main/kotlin/com/lifeops/briefing").walk()
            .filter { it.extension == "kt" && whole.containsMatchIn(it.readText()) }
            .map { it.name }.toSet()
        assertEquals(
            setOf(
                "BriefingWidget.kt", "RoutineDao.kt", "RoutineRemoval.kt", "RoutineRules.kt",
                // Hours names every routine that uses a set, off ones too.
                "RoutineSwitch.kt", "RoutineLog.kt", "SettingsPages.kt",
                // Puts every built-in in off on a new install.
                "FirstRun.kt", "SettingsScreen.kt",
                // Tells a model the routines that are on.
                "PhonePerson.kt",
                // Offers the off built-ins while there is nothing else to show.
                "RoutineScreens.kt", "SnapshotExport.kt", "WidgetConfigActivity.kt",
            ),
            readers,
        )
    }
}
