package com.lifeops.briefing.rules

import androidx.room.Room
import com.lifeops.briefing.EmptyFlowSavvyFetch
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.runComputeTick
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.TaskTimers

/**
 * The app's side of rule scripts. QuickJS has no native library on this JVM, so
 * a fake runtime stands in for the script; shared's RuleScriptTest runs real ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoutineRulesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)
    private lateinit var db: LifeOpsDatabase
    private val notified = mutableListOf<String>()
    private var input = JSONObject()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        RuleStore(context).script = "a script"
    }

    @After fun tearDown() = db.close()

    private fun answering(json: String) = RuleEngine { _, given -> input = JSONObject(given); json }

    private fun tick(json: String, allowNotify: Boolean = true) = runBlocking {
        RoutineRules.tick(context, db, now, answering(json)) { key, _, text ->
            if (allowNotify) notified.add("$key $text")
            allowNotify
        }
    }

    private fun actions(vararg actions: String) = """{"actions":[${actions.joinToString(",")}]}"""

    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun history(domain: String, daysAgo: Long) = runBlocking {
        db.historyEventDao().insert(
            HistoryEventEntity(domain = domain, timestampEpochMillis = millis(now.minusDays(daysAgo)), eventType = "completed"),
        )
    }

    @Test fun `an action runs once per key however often the tick repeats`() = runBlocking {
        val json = actions(
            """{"key":"n","type":"notify","args":{"text":"Call home"}}""",
            """{"key":"t","type":"create_task","args":{"title":"Sheets","minutes":20,"due":"2026-12-28"}}""",
            """{"key":"s","type":"set_state","args":{"count":1}}""",
        )
        tick(json)
        db.ownedTaskDao().deleteById("rule:t")
        tick(json)

        assertEquals(listOf("n Call home"), notified)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
        assertEquals(1, RuleStore(context).state.getInt("count"))
        assertEquals(1, input.getJSONObject("state").getInt("count"))
        assertNull(RuleStore(context).problem)
    }

    @Test fun `tasks made on this phone can be created, changed and deleted`() = runBlocking {
        tick(actions("""{"key":"t","type":"create_task","args":{"title":"Sheets"}}"""))
        val made = db.ownedTaskDao().getById("rule:t")!!
        assertEquals(30 * 60_000L, made.estimatedDurationMillis)

        tick(actions("""{"key":"u","type":"update_task","args":{"id":"rule:t","due":"2027-01-04","done":true}}"""))
        val changed = db.ownedTaskDao().getById("rule:t")!!
        assertTrue(changed.completed)
        assertEquals(millis(LocalDateTime.of(2027, 1, 4, 23, 59)), changed.deadlineEpochMillis)

        tick(actions("""{"key":"d","type":"delete_task","args":{"id":"rule:t"}}"""))
        assertNull(db.ownedTaskDao().getById("rule:t"))
    }

    @Test fun `a rule deleting a task drops its running timer`() = runBlocking {
        db.ownedTaskDao().insert(OwnedTaskEntity("timed", "Timed", 60_000, earliestStartEpochMillis = 0))
        TaskTimers.start(context, "timed", 0)
        tick(actions("""{"key":"d","type":"delete_task","args":{"id":"timed"}}"""))
        assertNull(db.ownedTaskDao().getById("timed"))
        assertEquals(emptyMap<String, Long>(), TaskTimers.all(context))
    }

    @Test fun `moving a monthly task's due date moves its day of the month`() = runBlocking {
        db.ownedTaskDao().insert(
            OwnedTaskEntity("rent", "Rent", 60_000, earliestStartEpochMillis = 0,
                deadlineEpochMillis = millis(LocalDateTime.of(2027, 1, 31, 17, 0)),
                recurrenceJson = "{\"every\":1,\"unit\":\"month\",\"day\":31}"),
        )
        tick(actions("""{"key":"m","type":"update_task","args":{"id":"rent","due":"2027-01-15","done":true}}"""))
        assertEquals(millis(LocalDateTime.of(2027, 2, 15, 23, 59)), db.ownedTaskDao().getById("rent~1")!!.deadlineEpochMillis)
    }

    @Test fun `FlowSavvy copies are never changed, and bad arguments are reported`() = runBlocking {
        val copy = OwnedTaskEntity("flowsavvy:1", "Essay", 60_000, earliestStartEpochMillis = 0,
            sourceProvider = "flowsavvy", sourceId = "1")
        db.ownedTaskDao().insert(copy)
        tick(
            actions(
                """{"key":"u","type":"update_task","args":{"id":"flowsavvy:1","title":"Mine"}}""",
                """{"key":"d","type":"delete_task","args":{"id":"flowsavvy:1"}}""",
                """{"key":"a","type":"create_task","args":{"title":"   "}}""",
                """{"key":"b","type":"create_task","args":{"title":"x","minutes":-5}}""",
                """{"key":"c","type":"create_task","args":{"title":"x","due":"soon"}}""",
                """{"key":"n","type":"notify","args":{}}""",
            ),
        )
        assertEquals(listOf(copy), db.ownedTaskDao().getAll())
        val problem = RuleStore(context).problem!!
        listOf("u:", "d:", "a:", "b:", "c:", "n:").forEach { assertTrue(it, it in problem) }
        assertTrue(RuleStore(context).ran.isEmpty())
    }

    @Test fun `a notification the phone refused is tried again`() = runBlocking {
        val json = actions("""{"key":"n","type":"notify","args":{"text":"Hi"}}""")
        tick(json, allowNotify = false)
        assertNotNull(RuleStore(context).problem)
        tick(json)
        assertEquals(listOf("n Hi"), notified)
        assertNull(RuleStore(context).problem)
    }

    @Test fun `reading the rules carries out nothing`() = runBlocking {
        val engine = answering(actions("""{"key":"t","type":"create_task","args":{"title":"x"}}"""))
        RoutineRules.current(context, db, now, engine)
        RoutineRules.load(context, db, now, engine)
        RoutineRules.preview(context, db, "a script", now, engine)
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
    }

    @Test fun `the script's answer reaches the screens, the widget data and the nudges`() = runBlocking {
        history("partner", daysAgo = 20)
        history("gym_skip", daysAgo = 0)
        val engine = answering(
            """{"routines":{"partner":{"due":false,"label":"Away","next":"2027-01-02"},"gym":{"due":false,"skipped":false}},
                "nudges":[{"key":"k","text":"Water plants"}]}""",
        )
        val (views, nudges) = RoutineRules.load(context, db, now, engine)
        val partner = views.first { it.routine.id == "partner" }
        assertFalse(partner.status.due)
        assertEquals("Away", partner.label)
        assertEquals("2027-01-02", partner.next.toString())
        val gym = views.first { it.routine.id == "gym" }
        assertFalse(gym.skipped)
        assertTrue(gym.loggedSkip)
        assertEquals(listOf("Water plants"), nudges)
        assertEquals("skip", input.getJSONArray("history").getJSONObject(1).getString("kind"))

        val ruled = RoutineRules.current(context, db, now, engine)
        val result = runComputeTick(db, EmptyFlowSavvyFetch, null, now, rules = ruled)
        assertEquals("green", result.nextTasks.gymRing!!.color)
        assertTrue(result.nudges.none { "Partner" in it })
        assertTrue("Water plants" in result.nudges)
        assertTrue(result.attention.reasons.none { it.domain.name == "GYM" })

        val without = runComputeTick(db, EmptyFlowSavvyFetch, null, now)
        assertTrue(without.nudges.any { "Partner" in it })
    }

    @Test fun `an old Lua script stays stored, and Today says it is not running`() = runBlocking {
        val lua = "function gym.check() gym.skip() end"
        RuleStore(context).script = lua
        val engine = RuleEngine { _, _ -> error(NOT_JAVASCRIPT) }
        val (views, nudges) = RoutineRules.load(context, db, now, engine)
        assertEquals(RoutineLog.load(db, now), views)
        assertTrue(nudges.single().contains("not running"))
        assertEquals(NOT_JAVASCRIPT, RuleStore(context).error)
        assertEquals(lua, RuleStore(context).script)
    }

    @Test fun `a failing script leaves the built-in rules and records why`() = runBlocking {
        RuleStore(context).script = "function rules(input) {}"
        val engine = RuleEngine { _, _ -> error("boom") }
        val (views, nudges) = RoutineRules.load(context, db, now, engine)
        assertEquals(RoutineLog.load(db, now), views)
        assertTrue(nudges.isEmpty())
        assertEquals("boom", RuleStore(context).error)
    }

    @Test fun `without a script nothing changes and nothing runs`() = runBlocking {
        RuleStore(context).script = "  "
        val engine = RuleEngine { _, _ -> error("must not run") }
        assertEquals(RuledRoutines(), RoutineRules.current(context, db, now, engine))
        assertNull(RuleStore(context).error)
    }

    /** Actions are lost if something else runs the script and keeps only the states. */
    @Test fun `only RoutineRules runs scripts, and the compute tick carries out their actions`() {
        val main = File("src/main/kotlin")
        assertTrue(main.isDirectory)
        val sources = main.walk().filter { it.extension == "kt" }.toList()
        val runners = sources.filter { file ->
            val code = file.readText()
            "RuleEngine" in code || "RuleOutput" in code || "JavaScriptRuntime" in code
        }.map { it.name }
        assertEquals(listOf("RoutineRules.kt"), runners)
        val desktop = File("../desktop/src/main/kotlin").walk().filter { it.extension == "kt" }
        assertTrue(desktop.none { "RuleEngine" in it.readText() })

        val rules = sources.first { it.name == "RoutineRules.kt" }.readText()
        assertTrue("RuleActions(db, RuleStore(context), notify, {" in rules)
        val worker = sources.first { it.name == "LifeOpsComputeWorker.kt" }.readText()
        // Both compute paths, and a FlowSavvy failure.
        assertEquals(3, Regex("RoutineRules\\.tick\\(").findAll(worker).count())
    }
}
