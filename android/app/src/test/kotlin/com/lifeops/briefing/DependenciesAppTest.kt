package com.lifeops.briefing

import com.lifeops.briefing.scheduling.bufferChange
import androidx.room.Room
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.data.shortOfTime
import com.lifeops.briefing.data.undatedDue
import com.lifeops.briefing.data.withOwnedTasks
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DependenciesAppTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private lateinit var repository: OwnedTaskRepository
    private val hours = WorkHours(Duration.ofHours(3))
    private val hour = 3_600_000L

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        repository = OwnedTaskRepository(db)
    }

    @After fun close() = db.close()

    private suspend fun task(title: String, deadline: Long? = null) = repository.create(title, hour, 0, deadline)

    @Test fun aWaitingTaskIsHiddenAndCannotBeFinishedByAnyPath() = runBlocking {
        val first = task("First")
        val second = task("Second")
        repository.setDependencies(second.id, listOf(first.id))

        val board = withLocalTasks(NextTasksState(tasks = emptyList()), db.ownedTaskDao().getAll(), hours)
        assertEquals(listOf(first.id), board.tasks.map { it.id })
        assertThrows(NotAvailableException::class.java) { runBlocking { repository.setCompleted(second.id, true) } }
        assertThrows(NotAvailableException::class.java) { runBlocking { TaskCompletion.set(context, db, second.id, true) } }
        // The widget's tick swallows the refusal and leaves the task open.
        assertTrue(completeOwnedTask(context, db, second.id))
        assertTrue(!db.ownedTaskDao().getById(second.id)!!.completed)

        TaskCompletion.set(context, db, first.id, true)
        assertTrue(TaskCompletion.set(context, db, second.id, true).completed)
    }

    @Test fun aLoopIsRejectedAndADeletedTaskReleases() = runBlocking {
        val first = task("First")
        val second = task("Second")
        repository.setDependencies(second.id, listOf(first.id))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository.setDependencies(first.id, listOf(second.id)) }
        }
        db.ownedTaskDao().deleteById(first.id)
        assertTrue(repository.setCompleted(second.id, true).completed)
    }

    @Test fun aMissedRepeatKeepsItsWaiters() = runBlocking {
        val first = repository.create("Laundry", hour, 0, 1_000, recurrence = Recurrence(1, Recurrence.Unit.WEEK),
            options = TaskOptions(dropIfMissed = true))
        val second = task("Fold")
        repository.setDependencies(second.id, listOf(first.id))
        assertEquals(1, repository.rollMissed(System.currentTimeMillis()))
        assertEquals("[\"${first.id}~1\"]", db.ownedTaskDao().getById(second.id)!!.dependenciesJson)
    }

    @Test fun anUndatedPredecessorCountsInTheShortChecks() = runBlocking {
        val now = System.currentTimeMillis()
        val first = repository.create("Read", 40 * hour, 0)
        val second = task("Write", now + 24 * hour)
        repository.setDependencies(second.id, listOf(first.id))
        val owned = db.ownedTaskDao().getAll()

        val verdicts = ownedFits(owned, hours, Instant.ofEpochMilli(now), ZoneId.systemDefault())
        assertTrue(verdicts.getValue(first.id).short)
        assertTrue(verdicts.getValue(second.id).short)
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault())
        val assignments = assignmentsFromTasks(withOwnedTasks(emptyList(), owned), at)
        val short = shortOfTime(assignments, at, hours, undated = undatedDue(owned))
        assertEquals(listOf("Write"), short.map { it.title })
    }

    @Test fun aNewTaskTakesTheDefaultBufferUnlessAFormSendsOne() = runBlocking {
        db.setHourSettings(bufferChange(5))
        val plain = task("Plain")
        assertEquals(5 to 5, plain.bufferBeforeMinutes to plain.bufferAfterMinutes)
        val started = repository.create("Later", hour, 0, options = TaskOptions(availableFrom = 9_000_000_000_000))
        assertEquals(5, started.bufferAfterMinutes)
        assertEquals(9_000_000_000_000, started.earliestStartEpochMillis)
        val form = repository.create("Form", hour, 0, options = TaskOptions(details = TaskDetails()))
        assertEquals(0 to 0, form.bufferBeforeMinutes to form.bufferAfterMinutes)
    }
}
