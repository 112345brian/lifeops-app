package com.lifeops.briefing

import android.content.Context
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.ui.sharedTask
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class QuickAddPartAppTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() = db.close()

    private fun say(said: String) =
        runBlocking { VoiceActions(context, db, changed = {}, clock = { now }).handle(said) }
    private fun tasks() = runBlocking { db.ownedTaskDao().getAll() }

    @Test
    fun aSpokenPartIsOneNewTaskUnderItsWhole() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val whole = repository.create("Move house", 3_600_000, now)
        val first = repository.create("Boxes", 3_600_000, now)
        repository.addPart(whole.id, first.id)

        val reply = say("add task pack +move")

        assertEquals(3, tasks().size)
        val made = tasks().single { it.id == reply.taskId }
        assertEquals("pack", made.title)
        val parts = tasks().single { it.id == whole.id }.toSync().partIds
        assertEquals(setOf(first.id, made.id), parts.toSet())
        assertTrue(reply.text, reply.text.contains("Part of Move house"))
    }

    @Test
    fun anEventIsRefusedAndNothingIsSaved() {
        val reply = say("add event dentist friday")
        assertTrue(tasks().isEmpty())
        assertTrue(reply.addForm)
        assertEquals(listOf("Add dentist friday as a task"), reply.choices.map { it.label })
    }

    @Test
    fun whatMattersSaysWhenItIsDue() {
        say("add task essay due tomorrow")
        val reply = say("what matters")
        assertTrue(reply.text, reply.text.contains("1. essay · Due "))
    }

    /** The share sheet hands the name to the form, which reads it once edited. */
    @Test
    fun sharedTextKeepsItsPlusWord() {
        assertEquals("pack +move", sharedTask("pack +move", null).name)
    }
}
