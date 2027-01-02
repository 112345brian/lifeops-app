package com.lifeops.briefing

import androidx.room.Room
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.doneDays
import com.lifeops.briefing.routines.allHistory
import com.lifeops.briefing.routines.dayOf
import com.lifeops.briefing.routines.dropRoutine
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.routines.startBuiltInsOff
import com.lifeops.briefing.routines.tickRoutine
import com.lifeops.briefing.routines.untickRoutine
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.skippedDays
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class RoutineCarryOverTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    private val zone = ZoneOffset.UTC
    private val state = File(context.noBackupFilesDir, "carry-test/task-sync.jsonl").also { it.parentFile!!.deleteRecursively() }
    private val water = RoutineEntity("water-1", "Water plants", 1, 7, "window", "notify")

    @After
    fun tearDown() = db.close()

    private fun day(n: Int) = LocalDate.of(2027, 1, n)
    private fun at(n: Int) = day(n).atTime(12, 0).toInstant(zone)
    private fun start(n: Int) = day(n).atStartOfDay(zone).toInstant().toEpochMilli()
    private fun run() = runBlocking { RoutineCarryOver.run(context, db, state, at(10), zone) }
    private fun save(routine: RoutineEntity) = runBlocking { db.routineDao().upsert(routine) }
    private fun log(domain: String, n: Int) = runBlocking {
        db.historyEventDao().insert(
            HistoryEventEntity(domain = domain, timestampEpochMillis = at(n).toEpochMilli(), eventType = "completed"),
        )
    }
    private fun tasks() = runBlocking { db.ownedTaskDao().getAll().map { it.toSync() } }
    private fun task(id: String) = tasks().find { it.id == "routine:$id" }
    private fun add(task: OwnedTaskEntity) = runBlocking { db.ownedTaskDao().insert(task) }
    private fun delete(id: String) = runBlocking { db.ownedTaskDao().deleteById(id) }

    @Test
    fun `untouched defaults make nothing`() {
        assertFalse(run())
        runBlocking { db.routineDao().insertIfAbsent(RoutineDefaults.ALL) }
        assertFalse(run())
        assertTrue(tasks().isEmpty())
    }

    @Test
    fun `a routine and its history are carried over once and the old rows stay`() {
        save(water)
        log("water-1", 8)
        log("water-1_skip", 9)
        assertTrue(run())
        val made = task("water-1")!!
        assertEquals("Water plants", made.title)
        assertEquals(setOf(day(8)), made.doneDays())
        assertEquals(setOf(day(9)), made.skippedDays())
        assertEquals(start(15), made.earliestStartEpochMillis)
        assertFalse(run())
        assertEquals(1, tasks().size)
        assertEquals(water, runBlocking { db.routineDao().getById("water-1") })
    }

    @Test
    fun `a default with history is carried over`() {
        log("partner", 5)
        run()
        assertEquals(setOf(day(5)), task("partner")!!.doneDays())
        assertNull(task("gym"))
    }

    @Test
    fun `old history joins a task a tick made before this ran, and a day taken back stays so`() {
        val gym = RoutineDefaults.ALL.single { it.id == "gym" }
        save(gym.copy(timesPerWindow = 2, constraintsJson = """{"floor":1}"""))
        log("gym", 5)
        log("gym", 7)
        log("gym_skip", 6)
        runBlocking {
            db.tickRoutine("gym", at(8).toEpochMilli())
            db.tickRoutine("gym", at(7).toEpochMilli())
            db.untickRoutine("gym", day(7))
        }

        assertTrue(run())

        val open = tasks().single { it.routine?.id == "gym" && !it.completed }
        assertEquals(setOf(day(5), day(8)), open.doneDays())
        assertEquals(setOf(day(6)), open.skippedDays())
        // The user's own figures, not the default's the tick started from.
        assertEquals(2, Recurrence.parse(open.recurrenceJson)!!.times)
        assertEquals("""{"floor":1}""", open.routine!!.constraints)
        val before = tasks()
        assertFalse(run())
        assertEquals(before, tasks())
    }

    @Test
    fun `a built-in switched off in the old table stays off after an early tick`() {
        save(RoutineDefaults.ALL.single { it.id == "partner" }.copy(off = true))
        runBlocking { db.tickRoutine("partner", at(8).toEpochMilli()) }
        run()
        assertTrue(tasks().filter { it.routine?.id == "partner" }.all { it.routine!!.off })
    }

    @Test
    fun `a task changed since the early tick keeps its own settings`() {
        val partner = RoutineDefaults.ALL.single { it.id == "partner" }
        save(partner.copy(title = "Old name"))
        runBlocking {
            db.tickRoutine("partner", at(8).toEpochMilli())
            db.saveRoutine(partner.copy(title = "New name"), day(8))
        }
        run()
        assertTrue(tasks().filter { it.routine?.id == "partner" && !it.completed }.all { it.title == "New name" })
    }

    @Test
    fun `a window from the computer leaves a new install's built-in off`() {
        startBuiltInsOff(db.openHelper.writableDatabase)
        assertTrue(line(edits = listOf(RoutineEdit.new("gym", "mon 18:00-20:00", "", at = 100))))
        assertTrue(task("gym")!!.routine!!.off)
    }

    @Test
    fun `removing a carried routine keeps its history`() {
        save(water)
        log("water-1", 8)
        run()
        runBlocking { db.dropRoutine("water-1") }
        assertEquals(listOf(day(8)), runBlocking { db.allHistory() }.map { dayOf(it.timestampEpochMillis, zone) })
        assertNull(runBlocking { db.routine("water-1") })
    }

    @Test
    fun `a deleted series is not made again`() {
        save(water)
        run()
        delete("routine:water-1")
        assertFalse(run())
        assertTrue(tasks().isEmpty())
    }

    @Test
    fun `a series deleted before a reinstall is not made again`() {
        save(water)
        TaskSyncState("phone").merge(listOf(TaskOp("desk", 5, "routine:water-1~2", null))).save(state)
        assertFalse(run())
        assertTrue(tasks().isEmpty())
    }

    @Test
    fun `one done today does not open again today`() {
        save(water.copy(timesPerWindow = 3))
        log("water-1", 10)
        run()
        assertEquals(start(11), task("water-1")!!.earliestStartEpochMillis)
    }

    @Test
    fun `an ended routine is its finished instance`() {
        save(water.copy(endAfter = 1, endCountFrom = 0))
        log("water-1", 8)
        run()
        assertTrue(task("water-1")!!.completed)
    }

    @Test
    fun `the open task a due routine made becomes its series`() {
        save(water.copy(onDue = "schedule_task"))
        add(OwnedTaskEntity("local:due", "Water plants", 1_800_000, earliestStartEpochMillis = start(9),
            deadlineEpochMillis = start(11), sourceProvider = "routine", sourceId = "water-1", notes = "Ferns too"))
        add(OwnedTaskEntity("local:after", "After", 60_000, earliestStartEpochMillis = 0,
            dependenciesJson = """["local:due"]"""))
        run()
        assertEquals(setOf("routine:water-1", "local:after"), tasks().map { it.id }.toSet())
        val adopted = task("water-1")!!
        assertEquals("Ferns too", adopted.notes)
        assertEquals(1_800_000, adopted.estimatedDurationMillis)
        assertNull(adopted.deadlineEpochMillis)
        assertNull(adopted.sourceProvider)
        assertTrue("routine:water-1" in tasks().single { it.id == "local:after" }.dependenciesJson)
    }

    private val shape = RoutineShape("Water plants", 1, 7, "window", "notify")

    private fun line(vararg defs: RoutineDef, edits: List<RoutineEdit> = emptyList()): Boolean {
        RoutineCarryOver.queue(state, defs.toList(), edits)
        return run()
    }

    @Test
    fun `a routine made on the computer arrives once and a deleted one stays deleted`() {
        val made = RoutineDef.new("water-1", null, shape, at = 5)
        assertTrue(line(made, edits = listOf(RoutineEdit.new("water-1", "mon 18:00-20:00", "", at = 6))))
        assertTrue("mon 18:00-20:00" in task("water-1")!!.routine!!.constraints!!)
        assertFalse(line(made))
        delete("routine:water-1")
        assertFalse(line(RoutineDef.new("water-1", null, shape, at = 7)))
        assertTrue(tasks().isEmpty())
    }

    @Test
    fun `a change from the computer goes to the task, not the old row`() {
        save(water)
        run()
        assertTrue(line(RoutineDef.new("water-1", shape, shape.copy(title = "Ferns", times = 2), at = 9)))
        val changed = task("water-1")!!
        assertEquals("Ferns", changed.title)
        assertEquals(2, Recurrence.parse(changed.recurrenceJson)!!.times)
        assertEquals(water, runBlocking { db.routineDao().getById("water-1") })
        // Changed since: the phone's stands.
        assertFalse(line(RoutineDef.new("water-1", shape, shape.copy(title = "Old"), at = 11)))
        assertEquals("Ferns", task("water-1")!!.title)
    }

    @Test
    fun `a window for an untouched default makes its task`() {
        assertTrue(line(edits = listOf(RoutineEdit.new("gym", "mon 18:00-20:00", "", at = 100))))
        val constraints = task("gym")!!.routine!!.constraints!!
        assertTrue("mon 18:00-20:00" in constraints && "floor" in constraints)
    }
}
