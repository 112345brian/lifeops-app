package com.lifeops.briefing

import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineShape
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class RoutineDefsTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
        .allowMainThreadQueries().build()
    private val done = File(RuntimeEnvironment.getApplication().noBackupFilesDir, "defs-test").also { it.delete() }
    private val water = RoutineShape("Water plants", 2, 7, "window", "notify")

    @After
    fun tearDown() = db.close()

    private fun apply(vararg defs: RoutineDef) = runBlocking { applyRoutineDefs(db, defs.toList(), done) }
    private fun saved(id: String) = runBlocking { db.routineDao().getById(id) }

    @Test
    fun `a new routine arrives once and a removed one stays removed`() {
        val made = RoutineDef.new("water-1", null, water, at = 5)
        assertEquals(true, apply(made))
        assertEquals("Water plants", saved("water-1")!!.title)
        assertEquals(false, apply(made))
        runBlocking { db.routineDao().deleteById("water-1") }
        assertEquals(false, apply(made))
        assertNull(saved("water-1"))
    }

    @Test
    fun `changes apply in order and keep what the computer does not edit`() {
        val gym = runBlocking {
            db.routineDao().upsert(
                com.lifeops.briefing.data.RoutineDefaults.ALL.first { it.id == "gym" }.copy(off = true),
            )
            db.routineDao().getById("gym")!!
        }
        val was = RoutineShape(gym.title, gym.timesPerWindow, gym.perDays, gym.anchor, gym.onDue)
        val first = was.copy(title = "Lift")
        assertEquals(true, apply(
            RoutineDef.new("gym", first, first.copy(times = 3), at = 20),
            RoutineDef.new("gym", was, first, at = 10),
        ))
        assertEquals(gym.copy(title = "Lift", timesPerWindow = 3), saved("gym"))
    }

    @Test
    fun `a later change on the phone is not written over`() {
        apply(RoutineDef.new("water-1", null, water, at = 5))
        runBlocking { db.routineDao().upsert(saved("water-1")!!.copy(title = "Ferns")) }
        assertEquals(false, apply(RoutineDef.new("water-1", water, water.copy(perDays = 3), at = 9)))
        assertEquals("Ferns", saved("water-1")!!.title)
        assertEquals(7, saved("water-1")!!.perDays)
    }

    @Test
    fun `a change to a routine that is gone does not make one`() {
        assertEquals(false, apply(RoutineDef.new("gone", water, water.copy(title = "Back"), at = 9)))
        assertNull(saved("gone"))
    }
}
