package com.lifeops.briefing

import android.app.Application
import java.time.ZoneId
import org.junit.Assert.assertThrows
import org.json.JSONArray
import com.lifeops.briefing.ui.openedForm
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.data.importFromFlowSavvy
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.nextInstanceId
import com.lifeops.briefing.rules.RuleActions
import com.lifeops.briefing.rules.RuleStore
import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.rules.RuleAction
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.opId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/** The data and sync findings of the review, each as the failure it described. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataReviewTest {
    private val context = RuntimeEnvironment.getApplication()

    private class Cloud : OpsRemote {
        val docs = mutableMapOf<String, String>()
        var refuseSends = false
        override val id = "cloud"
        override fun paired() = true
        override fun fetch(since: String?) =
            docs.mapValues { TaskOp.parse(it.value)!! }.let { Fetched(it.values.toList(), it.keys.toSet(), since) }
        override fun create(ops: List<TaskOp>) {
            if (refuseSends) throw SyncException("Offline")
            ops.forEach { docs[opId(it)] = it.toLine() }
        }
    }

    private var onSql: (String) -> Unit = {}
    private lateinit var db: LifeOpsDatabase
    private val cloud = Cloud()
    private val stateFile = File(context.noBackupFilesDir, "data-review.jsonl")

    @Before fun setUp() {
        stateFile.delete()
        for (name in listOf("task_timers", "pomodoro", "lifeops_reminders")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> onSql(sql) }, Executor { it.run() }).build()
    }

    @After fun close() = db.close()

    private fun sync(now: Long) = runBlocking { TaskSync.sync(db, cloud, stateFile, now) }

    private fun task(id: String) = runBlocking { db.ownedTaskDao().getById(id) }

    /** What the computer does with the shared log. */
    private fun desktop(now: Long, change: (List<SyncTask>) -> List<SyncTask>) {
        val log = cloud.fetch(null).ops
        val tasks = materialize(log)
        cloud.create(changes(log, tasks, change(tasks), "desk", now))
    }

    @Test fun `rolling a missed repeat keeps a completion the phone had not seen`() = runBlocking {
        val now = System.currentTimeMillis()
        val repository = OwnedTaskRepository(db)
        val made = repository.create("Stretch", 600_000, 0, now + 60_000, recurrence = Recurrence(1, Recurrence.Unit.DAY),
            options = TaskOptions(dropIfMissed = true))
        sync(now)
        // Done on the computer before the deadline; the phone does not fetch it.
        desktop(now + 1_000) { tasks ->
            val done = tasks.single().copy(completed = true, spentJson = """{"timer:1":300000}""")
            listOf(done, nextInstance(done, now + 1_000)!!)
        }
        assertEquals(1, repository.rollMissed(now + 120_000))
        sync(now + 130_000)

        val there = materialize(cloud.fetch(null).ops).associateBy { it.id }
        assertTrue("the completed instance is gone", made.id in there)
        assertTrue(there.getValue(made.id).completed)
        assertEquals(300_000L, there.getValue(made.id).spentDurationMillis)
        assertEquals(300_000L, task(made.id)!!.spentDurationMillis)
        assertTrue(nextInstanceId(made.id) in there)
    }

    @Test fun `a missed habit is not rolled on as if it were done`() = runBlocking {
        val now = System.currentTimeMillis()
        val repository = OwnedTaskRepository(db)
        val habit = repository.create("Stretch", 600_000, 0, now + 60_000,
            recurrence = Recurrence(2, Recurrence.Unit.DAY, afterDone = true),
            options = TaskOptions(dropIfMissed = true))
        assertEquals(0, repository.rollMissed(now + 120_000))
        assertEquals(habit.deadlineEpochMillis, task(habit.id)!!.deadlineEpochMillis)
        assertNull(task(nextInstanceId(habit.id)))
    }

    @Test fun `a rolled repeat nobody touched stays gone`() = runBlocking {
        val now = System.currentTimeMillis()
        val repository = OwnedTaskRepository(db)
        val made = repository.create("Stretch", 600_000, 0, now + 60_000, recurrence = Recurrence(1, Recurrence.Unit.DAY),
            options = TaskOptions(dropIfMissed = true))
        repository.recordProgress(made.id, 120_000)
        sync(now)
        repository.rollMissed(now + 120_000)
        sync(now + 130_000)
        sync(now + 140_000)

        assertNull(task(made.id))
        assertEquals(listOf(nextInstanceId(made.id)), materialize(cloud.fetch(null).ops).map { it.id })
    }

    private val ruleNow = LocalDateTime.parse("2027-01-04T09:00")

    private fun rules(vararg actions: Pair<String, String>) = runBlocking {
        RuleActions(db, RuleStore(context), { _, _, _ -> true }, { id, done -> TaskCompletion.set(context, db, id, done) }) { }
            .run(actions.map { RuleAction(it.first, "update_task", JSONObject(it.second)) }, ruleNow)
    }

    @Test fun `a refused done does not rewrite the user's edits on every tick`() = runBlocking {
        db.ownedTaskDao().insert(OwnedTaskEntity("rule:later", "Rent", 600_000,
            earliestStartEpochMillis = System.currentTimeMillis() + 86_400_000))
        val action = "u" to """{"id":"rule:later","title":"Rule's title","done":true}"""
        rules(action)
        db.ownedTaskDao().update(task("rule:later")!!.copy(title = "Mine", priority = 2))
        rules(action)

        assertEquals("Mine", task("rule:later")!!.title)
        assertEquals(2, task("rule:later")!!.priority)
        assertTrue(RuleStore(context).problem != null)
    }

    @Test fun `a rule's update does not undo a change that lands meanwhile`() = runBlocking {
        db.ownedTaskDao().insert(OwnedTaskEntity("rule:t", "Rent", 600_000, earliestStartEpochMillis = 0))
        var other: Thread? = null
        onSql = { sql ->
            // Just before the rule writes, something else (a sync) changes the same row.
            if (other == null && sql.startsWith("UPDATE")) {
                onSql = {}
                other = thread {
                    runBlocking(Dispatchers.IO) {
                        db.openHelper.writableDatabase.execSQL("UPDATE owned_tasks SET notes = 'synced' WHERE id = 'rule:t'")
                    }
                }.also { it.join(1_000) }
            }
        }
        rules("u" to """{"id":"rule:t","title":"Rule's title"}""")
        other!!.join(5_000)

        assertEquals("Rule's title", task("rule:t")!!.title)
        assertEquals("synced", task("rule:t")!!.notes)
    }

    @Test fun `a deleted task's timer and pomodoro go with it`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val gone = repository.create("Essay", 3_600_000, 0)
        Pomodoro.save(context, PomodoroSettings(on = true))
        TaskTimers.start(context, gone.id)
        Pomodoro.started(context, repository, gone.id)
        db.ownedTaskDao().deleteById(gone.id)

        ReminderOutputs.sync(context, db)

        assertTrue(TaskTimers.all(context).isEmpty())
        assertNull(Pomodoro.current(context))
    }

    @Test fun `no break is announced for a task deleted under the pomodoro`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val gone = repository.create("Essay", 3_600_000, 0)
        Pomodoro.save(context, PomodoroSettings(on = true))
        TaskTimers.start(context, gone.id, 1_000)
        Pomodoro.started(context, repository, gone.id, 1_000)
        db.ownedTaskDao().deleteById(gone.id)

        Pomodoro.end(context, repository, 1_000 + 24 * 3_600_000)

        assertNull(Pomodoro.current(context))
        assertTrue(TaskTimers.all(context).isEmpty())
    }

    @Test fun `a failed upload still says the phone's tasks changed`() = runBlocking {
        val now = System.currentTimeMillis()
        sync(now)
        desktop(now + 10) { listOf(SyncTask("local:desk", "From the computer", 600_000, earliestStartEpochMillis = 0)) }
        OwnedTaskRepository(db).create("Mine", 600_000, 0)
        cloud.refuseSends = true
        var told = 0

        assertThrows(SyncException::class.java) {
            runBlocking { TaskSync.syncAndTell(db, cloud, stateFile, now + 20) { told++ } }
        }

        assertEquals(1, told)
        assertEquals("From the computer", task("local:desk")!!.title)
    }

    private fun realState() = File(context.noBackupFilesDir, "task-sync.jsonl")

    @Test fun `an edit made while sync is off is stamped when noticed then`() = runBlocking {
        realState().delete()
        val data = LifeOpsDatabase.getInstance(context)
        data.ownedTaskDao().insert(OwnedTaskEntity("local:off", "Before", 600_000, earliestStartEpochMillis = 0))
        TaskSync.sync(data, cloud, realState(), 1_000)
        data.ownedTaskDao().update(data.ownedTaskDao().getById("local:off")!!.copy(title = "Phone"))

        TaskSync.syncIfConfigured(context)

        val op = TaskSyncState.load(realState()).log.single { it.set?.get("title") == "Phone" }
        assertTrue(op.at <= System.currentTimeMillis())
        // The computer's later word is later than that, and wins.
        desktop(System.currentTimeMillis() + 1_000) { tasks -> tasks.map { it.copy(title = "Computer") } }
        TaskSync.sync(data, cloud, realState(), System.currentTimeMillis() + 5_000)
        assertEquals("Computer", data.ownedTaskDao().getById("local:off")!!.title)
        data.ownedTaskDao().deleteById("local:off")
        realState().delete()
        Unit
    }

    @Test fun `a deleted FlowSavvy task is not reported as imported again`() = runBlocking {
        realState().delete()
        val list = { done: Boolean ->
            JSONObject().put("items", JSONArray(if (done) emptyList() else listOf(JSONObject("""{"id":"1","title":"A"}"""))))
        }
        assertEquals(1, importFromFlowSavvy(db, list).added)
        TaskSync.sync(db, cloud, realState(), 1_000)
        db.ownedTaskDao().deleteById("flowsavvy:1")

        val again = importFromFlowSavvy(db, list, deleted = TaskSync.deletedIds(context, db))

        assertEquals(0, again.added)
        assertNull(task("flowsavvy:1"))
        realState().delete()
        Unit
    }

    @Test fun `saving the phone form keeps what synced in while it was open`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val opened = repository.create("Essay", 3_600_000, 0, 5_000_000_000_000, priority = 1)
        val untouched = openedForm(opened, ZoneId.systemDefault())
        // The computer moves it while the form is open.
        db.ownedTaskDao().update(opened.copy(deadlineEpochMillis = 6_000_000_000_000, priority = 2, tags = listOf("Home")))

        // Only the title is typed into.
        val saved = repository.edit(opened.id, "Essay draft", untouched.durationMillis, untouched.deadlineEpochMillis,
            untouched.priority, untouched.recurrence, untouched.kind, untouched.estimateGuessed, untouched.options,
            opened = untouched)

        assertEquals("Essay draft", saved.title)
        assertEquals(6_000_000_000_000, saved.deadlineEpochMillis)
        assertEquals(2, saved.priority)
        assertEquals("Home", saved.tags.firstOrNull())
    }
}
