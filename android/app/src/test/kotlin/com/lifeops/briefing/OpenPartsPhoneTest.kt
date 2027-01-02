package com.lifeops.briefing

import android.app.Application
import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.ownedWaiting
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenPartsPhoneTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    private val repository = OwnedTaskRepository(db)

    @After fun close() = db.close()

    @Test
    fun `what the phone makes and finishes is stamped`() = runBlocking {
        val made = repository.create("Move", 60_000, 0)
        assertNotNull(made.createdAtEpochMillis)
        assertNull(made.completedAtEpochMillis)
        assertNotNull(repository.duplicate(made.id).createdAtEpochMillis)
        assertEquals(500L, repository.setCompleted(made.id, true, 500).completedAtEpochMillis)
        assertNull(repository.setCompleted(made.id, false, 600).completedAtEpochMillis)
    }

    @Test
    fun `a loop through parts holds nothing back`() = runBlocking {
        val whole = repository.create("Move", 60_000, 0)
        val part = repository.create("Pack", 60_000, 0)
        repository.addPart(whole.id, part.id)
        repository.change(part.id) { it.copy(dependenciesJson = "[\"${whole.id}\"]") }
        assertFalse(part.id in ownedWaiting(db.ownedTaskDao().getAll()))
    }

    @Test
    fun `a rule's notification waits out quiet hours`() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val now = Instant.now().atZone(ZoneId.systemDefault())
        val minute = now.hour * 60 + now.minute
        ReminderSettings.setQuietHours(context, (minute + 1440 - 60) % 1440, (minute + 60) % 1440)
        ReminderSettings.setQuiet(context, true)
        assertFalse(postRuleNotification(context, "k", "t", "x"))
        ReminderSettings.setQuiet(context, false)
        assertEquals(true, postRuleNotification(context, "k", "t", "x"))
    }

    /** A new way to finish or delete a task has to ask about its open parts, or say why not. */
    @Test
    fun `every finishing and deleting screen asks about open parts`() {
        val sources = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .walk().filter { it.extension == "kt" }.toList()
        // The two writers themselves, the undo of a task only just added, and a routine's own tasks:
        // removing one, or carrying an old one over into its series.
        val exempt = setOf(
            "TaskCompletion.kt", "TaskDeletion.kt", "AddedNotice.kt", "RoutineRemoval.kt", "RoutineCarryOver.kt",
        )
        val calls = Regex("""TaskCompletion\.set\(|TaskDeletion\.delete\(|completeOwnedTask\(""")
        val silent = sources.filter { it.name !in exempt }.filter { file ->
            val code = file.readText()
            calls.containsMatchIn(code) && "PartsAsk" !in code && "openPartsQuestion" !in code
        }.map { it.name }
        assertEquals(emptyList<String>(), silent)
    }
}
