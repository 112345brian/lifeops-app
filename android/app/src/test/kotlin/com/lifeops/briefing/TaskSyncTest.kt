package com.lifeops.briefing

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.opId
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
    private class Cloud : OpsRemote {
        val docs = mutableMapOf<String, String>()
        var offline = false
        var computerSeen = true
        var refuseSends = false
        override val id = "cloud"
        override fun paired(): Boolean = if (offline) throw SyncException("Offline") else computerSeen
        override fun fetch(since: String?): Fetched {
            if (offline) throw SyncException("Offline")
            val ops = docs.mapValues { TaskOp.parse(it.value)!! }
            return Fetched(ops.values.toList(), ops.keys.toSet(), since)
        }
        override fun create(ops: List<TaskOp>) {
            if (offline || refuseSends) throw SyncException("Offline")
            ops.forEach { docs[opId(it)] = it.toLine() }
        }
        val ops get() = docs.values.map { TaskOp.parse(it)!! }
    }

    private lateinit var db: LifeOpsDatabase
    private val cloud = Cloud()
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

    private fun sync() = runBlocking { TaskSync.sync(db, cloud, stateFile, ++clock * 10) }

    private fun desktop(change: (List<SyncTask>) -> List<SyncTask>) {
        desk = desk.merge(cloud.ops)
        val tasks = materialize(desk.log)
        desk = desk.merge(changes(desk.log, tasks, change(tasks), "desk", ++clock * 10))
        cloud.create(desk.log.toList())
    }

    private fun phoneTasks() = runBlocking { db.ownedTaskDao().getAll() }

    private fun desktopTasks(): List<SyncTask> {
        desk = desk.merge(cloud.ops)
        return materialize(desk.log)
    }

    @Test
    fun `a sync says whether the phone's tasks changed`() = runBlocking {
        OwnedTaskRepository(db).create("Mine", 60_000, 0)
        assertEquals(false, sync())
        desktop { list -> list + SyncTask("local:d", "From desk", 30_000, earliestStartEpochMillis = 0) }
        assertEquals(true, sync())
        assertEquals(false, sync())
        desktop { list -> list.filter { it.id != "local:d" } }
        assertEquals(true, sync())
    }

    /** The result is easy to drop, and dropping it leaves widgets stale. */
    @Test
    fun `every caller of sync uses its result`() {
        val calls = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            Regex("(TaskSync\\.sync|(?<![\\w.])sync)\\(\\s*LifeOpsDatabase").findAll(text)
                .map { text.substring(0, it.range.first) }.toList()
        }.toList()
        assertEquals(1, calls.size)
        assertTrue(calls.all { "val changed = withContext" in it })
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
    fun `an empty table after a reset takes the computer's tasks back`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        sync()
        // Cleared data: table and state go together.
        db.clearAllTables()
        stateFile.delete()
        sync()
        assertEquals(listOf("A"), phoneTasks().map { it.title })
    }

    @Test
    fun `before the first contact nothing changes, and it catches up later`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        cloud.offline = true
        assertTrue(runCatching { sync() }.isFailure)
        assertEquals(1, phoneTasks().size)
        assertTrue(!stateFile.exists())
        cloud.offline = false
        sync()
        sync()
        assertEquals(1, desktopTasks().size)
        assertEquals(1, cloud.docs.size)
    }

    @Test
    fun `a key no computer has used is refused`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        cloud.computerSeen = false
        assertEquals(
            "Wrong sync key, or the computer has not synced yet",
            runCatching { sync() }.exceptionOrNull()?.message,
        )
        assertTrue(cloud.docs.isEmpty())
        assertEquals(1, phoneTasks().size)
    }

    @Test
    fun `an offline edit is timed when made, so a later one elsewhere wins`() = runBlocking {
        val made = OwnedTaskRepository(db).create("A", 60_000, 0)
        sync()
        cloud.offline = true
        db.ownedTaskDao().update(db.ownedTaskDao().getById(made.id)!!.copy(title = "phone, offline"))
        assertTrue(runCatching { sync() }.isFailure)
        cloud.offline = false
        desktop { list -> list.map { it.copy(title = "desk, later") } }
        sync()
        assertEquals("desk, later", phoneTasks().single().title)
        assertEquals("desk, later", desktopTasks().single().title)
    }

    @Test
    fun `a delete made offline is sent later`() = runBlocking {
        val made = OwnedTaskRepository(db).create("A", 60_000, 0)
        sync()
        cloud.offline = true
        db.ownedTaskDao().deleteById(made.id)
        assertTrue(runCatching { sync() }.isFailure)
        cloud.offline = false
        sync()
        assertTrue(phoneTasks().isEmpty())
        assertTrue(desktopTasks().isEmpty())
    }

    @Test
    fun `a send that fails is made again`() = runBlocking {
        OwnedTaskRepository(db).create("A", 60_000, 0)
        cloud.refuseSends = true
        assertTrue(runCatching { sync() }.isFailure)
        assertEquals(1, phoneTasks().size)
        cloud.refuseSends = false
        sync()
        assertEquals(1, desktopTasks().size)
        assertEquals(1, cloud.docs.size)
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

    @Test
    fun timeLoggedOnBothSidesAddsUp() {
        val repository = OwnedTaskRepository(db)
        val task = runBlocking { repository.create("Essay", 3_600_000, 0) }
        sync()
        desktop { tasks -> tasks.map { it.copy(spentJson = "{\"desk\":600000}") } }
        runBlocking { repository.recordProgress(task.id, 900_000) }
        sync()
        sync()
        assertEquals(1_500_000L, phoneTasks().single().spentDurationMillis)
        assertEquals(1_500_000L, desktopTasks().single().spentDurationMillis)
    }
}
