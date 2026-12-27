package com.lifeops.briefing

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

    private class FakeTasks(var failures: Int = 0, var open: Boolean = false) : RoutineTaskCreator {
        val created = mutableListOf<Map<String, Any?>>()
        override fun hasOpenTask(title: String, marker: String) = open
        override fun create(body: Map<String, Any?>) {
            if (failures-- > 0) throw FlowSavvyConnectionException("down")
            created.add(body)
        }
    }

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
        val offenders = mainSources().flatMap { file ->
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
        runRoutineOnDue(context, db, now, null)
        assertEquals(listOf("Meal"), posted())

        manager.cancelAll()
        runRoutineOnDue(context, db, now.plusMinutes(15), null)
        runRoutineOnDue(context, db, now.plusDays(2), null)
        assertTrue(posted().isEmpty())
    }

    @Test
    fun blockedNotificationsArePostedOnceAllowed() = runBlocking {
        only("meal", routine("meal"))
        shadowOf(manager).setNotificationsEnabled(false)
        runRoutineOnDue(context, db, now, null)
        assertTrue(posted().isEmpty())

        shadowOf(manager).setNotificationsEnabled(true)
        runRoutineOnDue(context, db, now, null)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun skipSilencesAndItsExpiryIsANewInstance() = runBlocking {
        only("meal", routine("meal", perDays = 3))
        log("meal", now.minusDays(5))
        runRoutineOnDue(context, db, now, null)
        log("meal_skip", now)
        runRoutineOnDue(context, db, now, null)
        assertTrue(posted().isEmpty()) // the earlier one was withdrawn

        runRoutineOnDue(context, db, now.plusDays(3), null)
        assertEquals(listOf("Meal"), posted())
    }

    @Test
    fun neverLoggedSocialAndWindowRoutineDoneTodayStayQuiet() = runBlocking {
        only("partner", routine("partner"))
        runRoutineOnDue(context, db, now, null)
        db.routineDao().upsert(routine("partner", times = 4, anchor = RoutineEntity.ANCHOR_WINDOW))
        log("partner", now.minusHours(1))
        runRoutineOnDue(context, db, now, null)

        assertTrue(posted().isEmpty())
    }

    @Test
    fun unreadableRoutineDoesNotStopTheOthers() = runBlocking {
        only("meal", routine("meal"))
        db.routineDao().upsert(routine("aaa", anchor = "sometimes"))
        db.routineDao().upsert(routine("bbb", onDue = "email"))

        runRoutineOnDue(context, db, now, null)

        assertEquals(listOf("Meal"), posted())
    }

    // ---- on-due tasks ----

    @Test
    fun scheduleTaskCreatesOnceAndRetriesAfterAFailure() = runBlocking {
        only("plants", routine("plants", onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        db.routineDao().upsert(routine("meal", onDue = "none"))
        val tasks = FakeTasks(failures = 1)

        runRoutineOnDue(context, db, now, tasks)
        assertTrue(tasks.created.isEmpty())
        assertEquals(listOf("Plants"), posted()) // the failure is visible

        runRoutineOnDue(context, db, now, tasks)
        runRoutineOnDue(context, db, now.plusMinutes(15), tasks)
        assertEquals(1, tasks.created.size)
        assertEquals("Plants", tasks.created[0]["title"])
        assertEquals("[routine:plants]", tasks.created[0]["notes"])
        assertEquals("2026-08-02T20:00:00", tasks.created[0]["dueDateTime"])
    }

    @Test
    fun scheduleTaskRespectsAnOpenTaskAndLeavesGymToItsPlanner() = runBlocking {
        only("gym", routine("gym", times = 4, anchor = RoutineEntity.ANCHOR_WINDOW, onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        db.routineDao().upsert(routine("meal", onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        val tasks = FakeTasks(open = true)

        runRoutineOnDue(context, db, now, tasks)

        assertTrue(tasks.created.isEmpty())
        assertTrue(posted().isEmpty())
    }

    @Test
    fun scheduleTaskWithoutATaskAccountNotifies() = runBlocking {
        only("meal", routine("meal", onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK))
        runRoutineOnDue(context, db, now, null)
        assertEquals(listOf("Meal"), posted())
    }

    // ---- skips and saved settings in nudges ----

    @Test
    fun socialNudgesHonourSkips() = runBlocking {
        log("partner", now.minusDays(10))
        log("friends", now.minusDays(10))
        log("partner_skip", now.minusDays(1))

        val nudges = computeSocialNudges(db, now)

        assertEquals(1, nudges.size)
        assertTrue(nudges[0].contains("friend"))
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
        assertEquals(0L, db.choreCycleStateDao().get()?.lastRunEpochMillis)

        failB = false
        assertEquals(1, runChoreCycle(db, fetch, creator, now.plusMinutes(15)))
        assertEquals(listOf<Any?>("Chore a", "Chore b"), created)
    }
}
