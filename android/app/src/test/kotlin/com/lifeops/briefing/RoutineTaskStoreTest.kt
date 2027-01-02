package com.lifeops.briefing

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.allHistory
import com.lifeops.briefing.routines.offRoutineIds
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.routines.routineDoneTimes
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.routines.setRoutineOff
import com.lifeops.briefing.tasks.DONE_DAY
import com.lifeops.briefing.tasks.marked
import com.lifeops.briefing.tasks.routine
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Each reader of routines, fed by what is written on the routine's task. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoutineTaskStoreTest {
    private lateinit var db: LifeOpsDatabase
    private val now = LocalDateTime.of(2027, 1, 6, 12, 0)

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private suspend fun tasks(id: String) = db.ownedTaskDao().getAll().map { it.toSync() }.filter { it.routine?.id == id }

    private suspend fun tick(id: String, at: LocalDateTime = now) = RoutineLog.record(db, id, false, millis(at))

    private suspend fun view(id: String) = RoutineLog.load(db, now).single { it.routine.id == id }

    @Test fun aTickFinishesTheTaskAndOpensTheNext() = runBlocking {
        tick("partner")

        assertEquals(listOf(false, true), tasks("partner").map { it.completed }.sorted())
        assertEquals(1, db.routineDoneTimes("partner").size)
        assertTrue(now.toLocalDate() in view("partner").doneDays)
        assertTrue(db.historyEventDao().getAll().isEmpty())
    }

    /* As a tick on the computer arrives: only the task changed. */
    @Test fun aDayMarkedOnTheTaskIsSeenByEveryReader() = runBlocking {
        db.saveRoutine(
            RoutineEntity("meal", "Meal prep", 1, 6, RoutineEntity.ANCHOR_SINCE_LAST, RoutineEntity.ON_DUE_NOTIFY),
            now.toLocalDate(),
        )
        assertEquals("Meal prep due", computeMealNudge(db, now))
        val task = tasks("meal").single().marked(now.toLocalDate(), DONE_DAY)
        OwnedTaskRepository(db).save(task.toEntity())

        assertEquals(null, computeMealNudge(db, now))
        assertTrue(db.allHistory().any { it.domain == "meal" })
    }

    @Test fun theGymRingAndPlanCountTaskDays() = runBlocking {
        tick("gym", now.minusDays(1))
        tick("gym")

        assertEquals(2, computeGymRing(db, now).gymLast7d)
        assertEquals(2, gymCompletedInTrailingWindow(db, now.toLocalDate()).size)
    }

    @Test fun undoTakesBackTheTickAndLeavesOneOpenTask() = runBlocking {
        val mark = tick("friends")

        RoutineLog.undo(db, "friends", mark)

        assertEquals(listOf(false), tasks("friends").map { it.completed })
        assertTrue(db.routineDoneTimes("friends").isEmpty())
    }

    @Test fun aSecondTickOfADayRecordsNothingAndItsUndoTakesNothingBack() = runBlocking {
        tick("partner")
        val again = tick("partner", now.plusHours(1))

        RoutineLog.undo(db, "partner", again)

        assertEquals(RoutineLog.NOTHING, again)
        assertEquals(1, db.routineDoneTimes("partner").size)
    }

    @Test fun aRoutineCanBeDoneBeforeItsTaskOpens() = runBlocking {
        tick("partner", now.minusDays(1))
        tick("partner")

        assertEquals(2, db.routineDoneTimes("partner").size)
    }

    @Test fun skipAndUnskip() = runBlocking {
        RoutineLog.record(db, "gym", true, millis(now))
        assertTrue(view("gym").skipped)

        RoutineLog.unskip(db, "gym", now)

        assertFalse(view("gym").skipped)
    }

    @Test fun aMoveIsAppliedOnce() = runBlocking {
        val mark = tick("partner")
        val to = millis(now.minusDays(2))

        assertTrue(RoutineLog.moveTo(db, "partner", mark, to))
        assertFalse(RoutineLog.moveTo(db, "partner", mark, to))
        assertEquals(listOf(now.minusDays(2).toString().take(10)), db.routineDoneTimes("partner").map { it.take(10) })
    }

    @Test fun gymRulesComeFromTheSettings() = runBlocking {
        db.saveRoutine(
            RoutineEntity("gym", "Gym", 5, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_NOTIFY,
                """{"floor":2,"max_consecutive":3}"""),
        )

        val rules = gymRulesFrom(db.routine("gym"))

        assertEquals(listOf(5, 2, 3), listOf(rules.target, rules.floor, rules.maxConsecutive))
    }

    @Test fun switchingOffReachesEveryReader() = runBlocking {
        tick("gym")

        db.setRoutineOff("gym", true)

        assertTrue("gym" in db.offRoutineIds())
        assertTrue(RoutineLog.load(db, now).none { it.routine.id == "gym" })
        assertEquals(null, gymRingIfOn(db, now))
    }

    @Test fun deletingKeepsTheFinishedTasks() = runBlocking {
        db.saveRoutine(RoutineEntity("car", "Car", 1, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_NOTIFY))
        tick("car", LocalDateTime.now())

        RoutineLog.delete(db, "car")

        assertEquals(null, db.routine("car"))
        assertEquals(listOf(true), db.ownedTaskDao().getAll().map { it.completed })
    }

    /*
     * Nothing else touches the old tables. Allowed: the DAOs and their database,
     * the history read for other domains, and the migration.
     */
    @Test fun nothingReadsOrWritesRoutinesInTheOldTables() {
        val root = listOf("src/main/kotlin", "app/src/main/kotlin").map(::File).first { it.isDirectory }
        val allowed = setOf(
            "LifeOpsDatabase.kt", "RoutineDao.kt", "HistoryEventDao.kt",
            // The migration, which only reads them.
            "RoutineCarryOver.kt",
        )
        val old = Regex(
            """\b(routineDao|historyEventDao)\b|\beveryRoutine\b|\b(FROM|INTO|UPDATE)\s+"?\s*(routines|history_events)\b""",
        )
        val otherDomains = Regex("""historyEventDao\(\)\.getAll\(\)""")
        val found = root.walk().filter { it.extension == "kt" }
            .filter { it.name !in allowed && !it.name.contains("Migrat") }
            .flatMap { file ->
                file.readLines().mapIndexed { i, line -> Triple(file.name, i + 1, line) }.filter { (name, _, line) ->
                    old.containsMatchIn(line) && !(name == "RoutineStore.kt" && otherDomains.containsMatchIn(line))
                }
            }
            .map { (name, number, line) -> "$name:$number ${line.trim()}" }.toList()

        assertEquals(emptyList<String>(), found)
    }
}
