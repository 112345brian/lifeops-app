package com.lifeops.briefing

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.sync.SyncFolder
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.parseOps
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TaskSyncTest {
    private class Folder : SyncFolder {
        val files = mutableMapOf<String, String>()
        var broken = false
        override fun read(): Map<String, String> = if (broken) error("cannot list") else files.toMap()
        override fun write(name: String, content: String) {
            files[name] = content
        }
    }

    private lateinit var db: LifeOpsDatabase
    private val folder = Folder()
    private lateinit var stateFile: File
    private var desk = TaskSyncState("desk")
    private var clock = 1_000L

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        stateFile = File(context.noBackupFilesDir, "task-sync-test.jsonl").also { it.delete() }
    }

    @After
    fun tearDown() = db.close()

    private fun sync() = runBlocking { TaskSync.sync(db, folder, stateFile, ++clock * 10) }

    private fun desktop(change: (List<SyncTask>) -> List<SyncTask>) {
        desk = desk.pull(folder)
        val tasks = materialize(desk.log)
        desk = desk.merge(changes(desk.log, tasks, change(tasks), "desk", ++clock * 10))
        desk.publish(folder)
    }

    private fun phoneTasks() = runBlocking { db.ownedTaskDao().getAll() }

    private fun desktopTasks(): List<SyncTask> {
        desk = desk.pull(folder)
        return materialize(desk.log)
    }

    @Test
    fun `tasks travel both ways and every phone write is picked up`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val made = repository.create("Essay", 60_000, 0)
        sync()
        assertEquals(listOf(made.toSync()), desktopTasks())

        desktop { list -> list.map { it.copy(title = "Essay draft") } + SyncTask("local:d", "From desk", 30_000, earliestStartEpochMillis = 0) }
        sync()
        assertEquals(setOf("Essay draft", "From desk"), phoneTasks().map { it.title }.toSet())

        repository.recordProgress(made.id, 15_000)
        repository.setCompleted("local:d", true)
        sync()
        assertEquals(phoneTasks().map { it.toSync() }.toSet(), desktopTasks().toSet())
    }

    @Test
    fun `a delete propagates from either side and stays deleted`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val a = repository.create("A", 60_000, 0)
        val b = repository.create("B", 60_000, 0)
        sync()
        desktop { list -> list.filter { it.id != a.id } }
        sync()
        assertEquals(listOf(b.id), phoneTasks().map { it.id })
        db.ownedTaskDao().deleteById(b.id)
        sync()
        sync()
        assertTrue(phoneTasks().isEmpty())
        assertTrue(desktopTasks().isEmpty())
    }

    @Test
    fun `losing the sync state duplicates and deletes nothing`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val kept = repository.create("Kept", 60_000, 0)
        val gone = repository.create("Gone", 60_000, 0)
        sync()
        desktop { list -> list.filter { it.id != gone.id }.map { it.copy(title = "Renamed") } }
        stateFile.delete()
        sync()
        assertEquals(listOf(kept.id to "Renamed"), phoneTasks().map { it.id to it.title })
        assertEquals(listOf("Renamed"), desktopTasks().map { it.title })
    }

    @Test
    fun `an empty table after a reset takes the folder's tasks back`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        sync()
        // Cleared data: table and state go together.
        db.clearAllTables()
        stateFile.delete()
        sync()
        assertEquals(listOf("A"), phoneTasks().map { it.title })
    }

    @Test
    fun `a folder that cannot be read changes nothing`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        folder.broken = true
        assertTrue(runCatching { sync() }.isFailure)
        assertEquals(1, phoneTasks().size)
        assertTrue(folder.files.isEmpty())
        folder.broken = false
        sync()
        sync()
        assertEquals(1, desktopTasks().size)
        assertEquals(1, folder.files.values.sumOf { parseOps(it).size })
    }

    @Test
    fun `every column of a local task is synced`() {
        fun columns(type: Class<*>) = type.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }.filter { !it.startsWith("$") }.toSet()
        assertEquals(columns(OwnedTaskEntity::class.java), columns(SyncTask::class.java))
        val full = SyncTask("i", "t", 9, 3, 1, 2, 4, true, true, 5, "[\"a\"]", "[1]", "r", "p", "s", "j")
        assertEquals(full, full.toEntity().toSync())
        assertEquals(listOf(full), materialize(changes(emptyList(), emptyList(), listOf(full), "d", 1)))
    }
}
