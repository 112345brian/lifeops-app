package com.lifeops.briefing

import com.lifeops.briefing.data.ChoreCycleStateEntity
import android.app.NotificationManager
import androidx.room.Room
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundFixesTest {

    private lateinit var db: LifeOpsDatabase
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val now = LocalDateTime.of(2026, 8, 2, 9, 0)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun log(domain: String, at: LocalDateTime) {
        db.historyEventDao().insert(
            HistoryEventEntity(
                domain = domain,
                timestampEpochMillis = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                eventType = HistoryEventEntity.EVENT_COMPLETED,
            ),
        )
    }

    private fun routine(
        id: String,
        times: Int = 1,
        perDays: Int = 7,
        anchor: String = RoutineEntity.ANCHOR_SINCE_LAST,
        onDue: String = RoutineEntity.ON_DUE_NOTIFY,
        constraints: String? = null,
    ) = RoutineEntity(id, id.replaceFirstChar { it.uppercase() }, times, perDays, anchor, onDue, constraints)

    /** Saves every default as not due so only [id] can act. */
    private suspend fun only(id: String, entity: RoutineEntity) {
        RoutineDefaults.ALL.filter { it.id != id }.forEach { db.routineDao().upsert(it.copy(onDue = "none")) }
        db.routineDao().upsert(entity)
    }

    private fun posted(): List<String> =
        shadowOf(manager).allNotifications.map { it.extras.getCharSequence("android.title").toString() }

    // ---- nudges survive the tick ----

    @Test
    fun publishedDigestAndAlertStayActiveUntilTheirLastDay() = runBlocking {
        publishDigest(context, "Good week.", now)
        publishGymPlanAlert(context, GymAlert(AlertLevel.URGENT, "GO TODAY"), now.toLocalDate())

        assertEquals(listOf("GO TODAY", "Good week."), StickyNudges.active(context, now.toLocalDate()))
        assertEquals(listOf("Good week."), StickyNudges.active(context, now.toLocalDate().plusDays(1)))
        assertTrue(StickyNudges.active(context, now.toLocalDate().plusDays(2)).isEmpty())
        assertEquals(listOf("Gym", "Your week"), posted().sorted())
    }

    @Test
    fun clearedOrBlankAlertDisappears() = runBlocking {
        val today = now.toLocalDate()
        publishGymPlanAlert(context, GymAlert(AlertLevel.HIGH, "Behind"), today)
        publishGymPlanAlert(context, GymAlert(AlertLevel.NONE), today)
        StickyNudges.set(context, StickyNudges.DIGEST, "  ", today)

        assertTrue(StickyNudges.active(context, today).isEmpty())
        assertTrue(posted().isEmpty())
    }

    @Test
    fun everyNudgeWriterKeepsStickyOnes() {
        // These two hold screen and script values; neither writes BriefingState.
        val notWriters = setOf("TodayScreen.kt", "RoutineRules.kt")
        val offenders = mainSources().filterNot { it.name in notWriters }.flatMap { file ->
            file.readLines().filter { Regex("""(?<!val )\bnudges = """).containsMatchIn(it) }
                .filterNot { "StickyNudges" in it || "nudges = nudges" in it }
                .map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun everyGymPlanCallerUsesItsAlert() {
        val calls = Regex("""(?<!fun )\b(runGymPlanCycle|computeGymPlanRespectingBlocks)\(""")
        for (file in mainSources()) {
            val code = file.readLines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("/") }
            code.forEachIndexed { i, line ->
                if (!calls.containsMatchIn(line)) return@forEachIndexed
                val name = Regex("""val (\w+) = """).find(line)?.groupValues?.get(1)
                val used = if (name != null) code.any { "$name.alert" in it } else ".alert" in line
                assertTrue("${file.name} discards the gym alert: ${line.trim()}", used)
            }
        }
    }

    private fun mainSources(): List<File> =
        listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .walk().filter { it.extension == "kt" }.toList()

    // ---- on-due notifications ----

    @Test
    fun notifiesOnceForTheSameDueInstance() = runBlocking {
        only("meal", routine("meal", perDays = 6))
        runRoutineOnDue(context, db, now, false)
        assertEquals(listOf("Meal"), posted())

        manager.cancelAll()
        runRoutineOnDue(context, db, now.plusMinutes(15), false)
        runRoutineOnDue(context, db, now.plusDays(2), false)
        assertTrue(posted().isEmpty())
    }

    @Test
    fun aRoutineDueAtMidnightWaitsForTheMorning() = runBlocking {
        only("meal", routine("meal", perDays = 7))
        // Done at 21:00, so due from the first minute of the 8th day.
        log("meal", now.minusDays(7).withHour(21))
        val midnight = now.toLocalDate().atStartOfDay()
        runRoutineOnDue(context, db, midnight.plusMinutes(1), false)
        runRoutineOnDue(context, db, midnight.withHour(7).withMinute(59), false)
        assertTrue(posted().isEmpty())
        runRoutineOnDue(context, db, midnight.withHour(8), false)
        assertEquals(listOf("Meal"), posted())
        // One already showing stays through the next night.
        runRoutineOnDue(context, db, midnight.plusDays(1).plusMinutes(1), false)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun anAllDayWindowWaitsForTheMorningButAChosenTimeDoesNot() = runBlocking {
        val day = now.dayOfWeek.name.take(3).lowercase()
        fun windowed(hours: String) = routine("meal").copy(constraintsJson = """{"window":"$day $hours"}""")
        only("meal", windowed("00:00-00:00"))
        val midnight = now.toLocalDate().atStartOfDay()
        runRoutineOnDue(context, db, midnight.plusMinutes(5), false)
        assertTrue(posted().isEmpty())
        runRoutineOnDue(context, db, midnight.withHour(8), false)
        assertEquals(listOf("Meal"), posted())

        manager.cancelAll()
        db.routineDao().upsert(windowed("06:00-07:00"))
        runRoutineOnDue(context, db, midnight.withHour(6), false)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun blockedNotificationsArePostedOnceAllowed() = runBlocking {
        only("meal", routine("meal"))
        shadowOf(manager).setNotificationsEnabled(false)
        runRoutineOnDue(context, db, now, false)
        assertTrue(posted().isEmpty())

        shadowOf(manager).setNotificationsEnabled(true)
        runRoutineOnDue(context, db, now, false)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun skipSilencesAndItsExpiryIsANewInstance() = runBlocking {
        only("meal", routine("meal", perDays = 3))
        log("meal", now.minusDays(5))
        runRoutineOnDue(context, db, now, false)
        log("meal_skip", now)
        runRoutineOnDue(context, db, now, false)
        assertTrue(posted().isEmpty()) // the earlier one was withdrawn

        runRoutineOnDue(context, db, now.plusDays(3), false)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun neverLoggedSocialAndWindowRoutineDoneTodayStayQuiet() = runBlocking {
        only("partner", routine("partner"))
        runRoutineOnDue(context, db, now, false)
        db.routineDao().upsert(routine("partner", times = 4, anchor = RoutineEntity.ANCHOR_WINDOW))
        log("partner", now.minusHours(1))
        runRoutineOnDue(context, db, now, false)

        assertTrue(posted().isEmpty())
    }

    @Test
    fun unreadableRoutineDoesNotStopTheOthers() = runBlocking {
        only("meal", routine("meal"))
        db.routineDao().upsert(routine("aaa", anchor = "sometimes"))
        db.routineDao().upsert(routine("bbb", onDue = "email"))

        runRoutineOnDue(context, db, now, false)

        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun aRoutineTheScriptSilencesIsNeitherAnnouncedNorScheduled() = runBlocking {
        only("meal", routine("meal", perDays = 6))
        db.routineDao().upsert(routine("plants", onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))

        runRoutineOnDue(context, db, now, true, silenced = setOf("meal", "plants"))

        assertTrue(posted().isEmpty())
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
    }

    // ---- on-due tasks ----

    private fun scheduled(id: String) = routine(id, onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK)

    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun scheduleTaskCreatesOneLocalTaskPerDueInstance() = runBlocking {
        only("plants", scheduled("plants"))
        db.routineDao().upsert(routine("meal", onDue = "none"))

        runRoutineOnDue(context, db, now, true)
        runRoutineOnDue(context, db, now.plusMinutes(15), true)

        val task = db.ownedTaskDao().getAll().single()
        assertEquals("Plants", task.title)
        assertEquals("plants", task.sourceId)
        assertEquals(millis(now.withHour(20)), task.deadlineEpochMillis)
        assertTrue(posted().isEmpty())

        // Deleting it does not bring it back for the same instance.
        db.ownedTaskDao().deleteById(task.id)
        runRoutineOnDue(context, db, now.plusMinutes(30), true)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
    }

    @Test
    fun scheduleTaskSkipsAnOpenOneAndReplacesAFinishedOneNextTime() = runBlocking {
        only("plants", scheduled("plants"))
        db.routineDao().upsert(routine("meal", onDue = "none"))
        runRoutineOnDue(context, db, now, true)
        val first = db.ownedTaskDao().getAll().single()

        log("plants", now) // a new instance, while the first task is still open
        runRoutineOnDue(context, db, now.plusDays(7), true)
        assertEquals(1, db.ownedTaskDao().getAll().size)

        db.ownedTaskDao().update(first.copy(completed = true))
        runRoutineOnDue(context, db, now.plusDays(7), true)
        assertEquals(1, db.ownedTaskDao().getAll().size) // that instance was already covered

        log("plants", now.plusDays(7))
        runRoutineOnDue(context, db, now.plusDays(14), true)
        assertEquals(2, db.ownedTaskDao().getAll().size)
    }

    @Test
    fun gymTaskIsLeftToThePlannerOnlyWhenItRuns() = runBlocking {
        only("gym", routine("gym", times = 4, anchor = RoutineEntity.ANCHOR_WINDOW, onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        db.routineDao().upsert(routine("meal", onDue = "none"))

        runRoutineOnDue(context, db, now, true)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())

        runRoutineOnDue(context, db, now, false)
        assertEquals("Gym", db.ownedTaskDao().getAll().single().title)
    }

    private class FakeTasks(var failures: Int = 0, var open: Boolean = false) : RoutineTaskCreator {
        val created = mutableListOf<Map<String, Any?>>()
        override fun hasOpenTask(title: String, marker: String) = open
        override fun create(body: Map<String, Any?>) {
            if (failures-- > 0) throw FlowSavvyConnectionException("down")
            created.add(body)
        }
    }

    @Test
    fun flowSavvyIsUsedOnlyWhenTurnedOn() {
        assertNull(routineTaskCreator(context, "https://example.test", "t"))
        ScheduledTaskSetting.setInFlowSavvy(context, true)
        assertNull(routineTaskCreator(context, null, "t"))
        assertTrue(routineTaskCreator(context, "https://example.test", "t") != null)
    }

    @Test
    fun flowSavvyTaskIsCreatedOnceAndRetriedAfterAFailure() = runBlocking {
        only("plants", scheduled("plants"))
        db.routineDao().upsert(routine("meal", onDue = "none"))
        val tasks = FakeTasks(failures = 1)

        runRoutineOnDue(context, db, now, true, tasks)
        assertTrue(tasks.created.isEmpty())
        assertEquals(listOf("Plants"), posted())

        runRoutineOnDue(context, db, now, true, tasks)
        runRoutineOnDue(context, db, now.plusMinutes(15), true, tasks)
        assertEquals("[routine:plants]", tasks.created.single()["notes"])
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
    }

    /** Writing to FlowSavvy is the user's choice, so the only way there is the setting. */
    @Test
    fun onDueReachesFlowSavvyOnlyThroughTheSetting() {
        val sources = mainSources()
        val onDue = sources.single { it.name == "RoutineOnDue.kt" }.readText()
        val hook = sources.single { it.name == "LifeOpsComputeWorker.kt" }.readText()
            .substringAfter("internal suspend fun runRoutinesOnDue")
            .substringBefore("\n}")
        val writes = Regex("""FlowSavvyClient\(|RealRoutineTaskCreator|\b(createTask|createEvent|updateTask|completeTask|deleteItem)\b""")

        assertTrue("runRoutineOnDue(" in hook)
        val outsideTheGate = onDue.substringBefore("internal class RealRoutineTaskCreator") +
            onDue.substringAfter("private suspend fun runOnDue")
        assertNull(writes.find(outsideTheGate)?.value)
        assertNull(writes.find(hook)?.value)
    }

    // ---- skips and saved settings in nudges ----

    @Test
    fun socialNudgesHonourSkips() = runBlocking {
        log("partner", now.minusDays(10))
        log("friends", now.minusDays(10))
        log("partner_skip", now.minusDays(1))

        val nudges = computeSocialNudges(db, now)

        assertEquals(1, nudges.size)
        assertTrue(nudges[0].startsWith("Friends"))
    }

    @Test
    fun mealNudgeHonoursSkipsAndTheSavedCadence() = runBlocking {
        log("meal", now.minusDays(8))
        assertNotNull(computeMealNudge(db, now))
        db.routineDao().upsert(routine("meal", perDays = 14))
        assertNull(computeMealNudge(db, now))
        db.routineDao().upsert(routine("meal", perDays = 6))
        log("meal_skip", now)
        assertNull(computeMealNudge(db, now))
    }

    @Test
    fun mealNudgeCountsAWindowRoutine() = runBlocking {
        db.routineDao().upsert(routine("meal", times = 2, anchor = RoutineEntity.ANCHOR_WINDOW))
        log("meal", now.minusDays(1))
        assertNotNull(computeMealNudge(db, now))
        log("meal", now.minusDays(3))
        assertNull(computeMealNudge(db, now))
    }

    // ---- gym constraints and digest target ----

    @Test
    fun gymRulesReadTheStoredOverrides() {
        val rules = gymRulesFrom(
            routine(
                "gym", times = 5,
                constraints = """{"floor":2,"max_consecutive":1,"allow_morning":false,
                    "evening_start":"18:00","evening_end":"19:30","wind_down_exempt_weekdays":["Mon"]}""",
            ),
        )
        assertEquals(GymRules(5, 2, 1, false, "18:00", "19:30", setOf("Mon")), rules)
    }

    @Test
    fun unusableGymConstraintsKeepTheDefaults() {
        assertEquals(GymRules(), gymRulesFrom(null))
        for (bad in listOf(null, "", "  ", "nope", "[1]", "{}", "{\"floor\":null}", "\u0000",
            """{"floor":-1,"max_consecutive":0,"evening_start":"7pm","allow_morning":"no"}""",
            """{"floor":"3","max_consecutive":1.5}""")) {
            assertEquals(bad, GymRules(), gymRulesFrom(routine("gym", times = 4, constraints = bad)))
        }
    }

    @Test
    fun gymPlanUsesTheStoredFloor() = runBlocking {
        db.routineDao().upsert(routine("gym", times = 20, anchor = RoutineEntity.ANCHOR_WINDOW, constraints = """{"floor":20}"""))
        assertEquals(AlertLevel.HIGH, computeGymPlanRespectingBlocks(db, now).alert.level)
    }

    @Test
    fun digestUsesTheSavedGymTarget() = runBlocking {
        db.routineDao().upsert(routine("gym", times = 2, anchor = RoutineEntity.ANCHOR_WINDOW))
        assertEquals(2, buildDigestFacts(db, now).getInt("gym_target"))
    }

    // ---- chore ledger ----

    @Test
    fun aFailedSecondCreateDoesNotRepeatTheFirst() = runBlocking {
        fun chore(id: String) = RawCompletedChoreTask(id, "Chore $id", "[cycle:7d]", "2026-08-01", 30, 30, null, "low", null, "20:00")
        val fetch = ChoreCompletedFetch { _, _ -> listOf(chore("a"), chore("b")) }
        val created = mutableListOf<Any?>()
        var failB = true
        db.choreCycleStateDao().upsert(ChoreCycleStateEntity(processedIdsJoined = "[]", lastRunEpochMillis = SEEDED))
        val creator = ChoreTaskCreator { body ->
            if (failB && body["title"] == "Chore b") throw FlowSavvyConnectionException("down")
            created.add(body["title"])
        }

        try {
            runChoreCycle(db, fetch, creator, now)
            fail("the failure must still reach the caller")
        } catch (e: FlowSavvyConnectionException) {
            // expected
        }
        assertEquals(SEEDED, db.choreCycleStateDao().get()?.lastRunEpochMillis)

        failB = false
        assertEquals(1, runChoreCycle(db, fetch, creator, now.plusMinutes(15)))
        assertEquals(listOf<Any?>("Chore a", "Chore b"), created)
    }

    private val SEEDED = now.minusDays(3).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
}
