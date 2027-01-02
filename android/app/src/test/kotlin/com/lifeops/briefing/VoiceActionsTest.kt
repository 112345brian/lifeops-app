package com.lifeops.briefing

import com.lifeops.briefing.routines.routineSkipTimes
import com.lifeops.briefing.routines.routineDoneTimes
import android.content.Context
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VoiceActionsTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private var now = System.currentTimeMillis()
    private var changes = 0
    private val asked = mutableListOf<String>()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        listOf("voice", "task_timers", "pomodoro").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @After
    fun tearDown() = db.close()

    private fun voice() =
        VoiceActions(context, db, changed = { changes++ }, clock = { now }, askSteps = { asked += it; null })
    private fun say(said: String) = runBlocking { voice().handle(said) }
    private fun undo() = runBlocking { voice().undo() }
    private fun tasks() = runBlocking { db.ownedTaskDao().getAll() }
    private fun task(title: String) = runBlocking { OwnedTaskRepository(db).create(title, 3_600_000, now) }
    private fun history(domain: String) = runBlocking {
        if (domain.endsWith("_skip")) db.routineSkipTimes(domain.removeSuffix("_skip")) else db.routineDoneTimes(domain)
    }

    @Test
    fun anythingElseIsOfferedAsATask() {
        val reply = say("Buy milk.")
        assertEquals(listOf("Add Buy milk"), reply.choices.map { it.label })
        assertTrue(tasks().isEmpty())
        runBlocking { reply.choices.single().run() }
        assertEquals("Buy milk", tasks().single().title)
    }

    @Test
    fun aSpokenTaskIsAddedAndCanBeTakenBack() {
        val reply = say("add task essay draft for 2 hours due tomorrow")
        val task = tasks().single()
        assertEquals("essay draft", task.title)
        assertEquals(7_200_000L, task.estimatedDurationMillis)
        assertFalse(task.estimateGuessed)
        assertTrue(task.deadlineEpochMillis!! > now)
        assertTrue(reply.canUndo)
        assertEquals(1, changes)

        assertEquals("Undone: essay draft", undo().text)
        assertTrue(tasks().isEmpty())
        assertEquals("Nothing to undo", undo().text)
    }

    @Test
    fun stepsAreAskedForOnlyWhenSaid() {
        assertEquals("Break down what?", say("break it down").text)
        val first = say("add essay").taskId
        assertTrue(asked.isEmpty())
        say("break it down")
        assertEquals(listOf(first), asked)
        val second = say("add report and break it down")
        assertTrue(second.text, second.text.endsWith("Asked the computer for steps"))
        say("break down essay")
        assertEquals(listOf(first, second.taskId, first), asked)
        now += 11 * 60_000
        assertEquals("Break down what?", say("break it down").text)
    }

    @Test
    fun aMissingDurationIsGuessedAsInTheAddForm() {
        say("add call mom")
        assertTrue(tasks().single().estimateGuessed)
    }

    @Test
    fun doneFinishesOneMatchAndUndoReopensIt() {
        task("History essay")
        assertEquals("Done: History essay", say("done essay").text)
        assertTrue(tasks().single().completed)
        say("undo")
        assertFalse(tasks().single().completed)
    }

    @Test
    fun severalMatchesAreAskedAboutAndNoneChangesNothing() = runBlocking {
        task("History essay")
        task("Essay outline")
        val reply = voice().handle("done essay")
        assertEquals("Which one?", reply.text)
        assertEquals(2, reply.choices.size)
        assertTrue(tasks().none { it.completed })
        assertEquals("No match: dishes", voice().handle("done dishes").text)
        assertEquals(0, changes)

        reply.choices.first { it.label.startsWith("Essay outline") }.run()
        assertEquals(listOf("Essay outline"), tasks().filter { it.completed }.map { it.title })
        Unit
    }

    @Test
    fun aRoutineIsDoneOrSkippedByNameAndUndone() {
        assertEquals("Done: Gym", say("done gym").text)
        assertEquals(1, history("gym").size)
        say("undo")
        assertTrue(history("gym").isEmpty())

        assertEquals("Skipped: Gym", say("skip the gym").text)
        assertEquals(1, history("gym_skip").size)
        undo()
        assertTrue(history("gym_skip").isEmpty())
    }

    @Test
    fun aTaskCannotBeSkipped() {
        task("Essay")
        assertEquals("Only routines can be skipped", say("skip essay").text)
    }

    @Test
    fun theTimerStartsAndStopsAndAnUndoneStopLosesNoTime() {
        val id = task("Essay").id
        assertEquals("Timing: Essay", say("start timer for essay").text)
        assertEquals("Already timing Essay", say("start essay").text)
        now += 600_000
        assertEquals("Stopped: Essay", say("stop").text)
        assertTrue(TaskTimers.all(context).isEmpty())
        val stoppedAt = now

        now += 60_000
        undo()
        assertEquals(mapOf(id to stoppedAt), TaskTimers.all(context))
        now += 240_000
        say("stop timer")
        // 10 minutes, then the 5 since it stopped.
        assertEquals(900_000L, spentMillis(0, tasks().single().spentJson))
    }

    @Test
    fun anUndoneStartLogsNothing() {
        task("Essay")
        say("start essay")
        now += 120_000
        undo()
        assertTrue(TaskTimers.all(context).isEmpty())
        assertEquals(0L, spentMillis(0, tasks().single().spentJson))
    }

    @Test
    fun undoExpires() {
        say("add call mom")
        now += 11 * 60_000
        assertEquals("Nothing to undo", say("undo").text)
        assertEquals(1, tasks().size)
    }

    @Test
    fun whatIsNotACommandOnlyOffersToAdd() = runBlocking {
        val reply = voice().handle("buy milk")
        assertTrue(tasks().isEmpty())
        reply.choices.single().run()
        assertEquals("buy milk", tasks().single().title)
        assertTrue(voice().handle("add task").addForm)
    }

    @Test
    fun whatMattersListsOpenTasksWithoutChangingAnything() {
        task("Essay")
        val reply = say("what matters now")
        assertTrue(reply.text, reply.text.contains("1. Essay"))
        assertFalse(reply.canUndo)
        assertEquals(0, changes)
        assertNull(context.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("last", null))
    }

    private fun source(path: String) =
        listOf(File(path), File("app/$path")).first { it.exists() }.readText()

    /** Any app may open the voice screen, so nothing it sends is acted on and nothing is returned. */
    @Test
    fun theVoiceScreenTakesNothingFromItsCallerAndAnswersNothing() {
        val code = source("src/main/kotlin/com/lifeops/briefing/ui/VoiceActivity.kt")
        val reads = Regex("intent\\??\\.(\\w+)").findAll(code).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("action"), reads)
        assertFalse(code.contains("setResult"))
        assertFalse(code.contains("onNewIntent"))
    }

    @Test
    fun voiceCommandsNeverReachFlowSavvyOrYnab() {
        val code = source("src/main/kotlin/com/lifeops/briefing/VoiceActions.kt")
        listOf("completeRemoteTask", "completeOwnedTask", "FlowSavvyClient", "YnabWrite").forEach {
            assertFalse(it, code.contains(it))
        }
    }
}
