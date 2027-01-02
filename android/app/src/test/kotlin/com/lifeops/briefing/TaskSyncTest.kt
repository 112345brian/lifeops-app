package com.lifeops.briefing

import com.lifeops.briefing.routines.tickRoutine
import com.lifeops.briefing.routines.dayOf
import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.daily.NewsFile
import com.lifeops.briefing.daily.NewsSettings
import com.lifeops.briefing.sync.newsOp
import com.lifeops.briefing.sync.newsValues
import com.lifeops.briefing.sync.costOp
import com.lifeops.briefing.sync.costValues
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.Firestore
import com.lifeops.briefing.sync.newSyncKey
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.CompletionMove
import com.lifeops.briefing.data.HistoryEventEntity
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
        var routineEdits = emptyList<RoutineEdit>()
        var moves = emptyList<CompletionMove>()
        var defs = emptyList<com.lifeops.briefing.sync.RoutineDef>()
        override val id = "cloud"
        override fun paired(): Boolean = if (offline) throw SyncException("Offline") else computerSeen
        override fun fetch(since: String?): Fetched {
            if (offline) throw SyncException("Offline")
            val ops = docs.mapValues { TaskOp.parse(it.value)!! }
            return Fetched(ops.values.toList(), ops.keys.toSet(), since, routineEdits = routineEdits, completionMoves = moves,
                routineDefs = defs)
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
        db = emptyDatabase()
        stateFile = File(context.noBackupFilesDir, "task-sync-test.jsonl").also { it.delete() }
    }

    private fun emptyDatabase() =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()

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
    fun `scheduling hours go both ways and the later change wins`() = runBlocking {
        db.setHourSettings(nameChange("w", "Work"), now = 100)
        assertEquals(false, sync())
        assertEquals("Work", hourValues(cloud.ops).getValue("set:w:name").value)
        cloud.create(listOf(hourOp("desk", 200, "set:w:name", "Job"), hourOp("desk", 200, "default", "w")))
        assertEquals(true, sync())
        assertEquals("Job", db.hourSets().sets.single().name)
        assertEquals("w", db.hourSets().defaultId)
        db.setHourSettings(defaultChange(null), now = 150)
        sync()
        assertEquals("", hourValues(cloud.ops).getValue("default").value)
        assertEquals(false, sync())
        assertTrue(phoneTasks().isEmpty())
    }

    @Test
    fun `planned costs go both ways and the later change wins`() = runBlocking {
        val costs = CostFile(File(stateFile.parentFile, "costs-test.json").also { it.delete() })
        fun sync() = runBlocking { TaskSync.sync(db, cloud, stateFile, ++clock * 10, costs = costs) }
        costs.change(mapOf("c:e:a" to "mine"), now = 100)
        assertEquals(false, sync())
        assertEquals("mine", costValues(cloud.ops).getValue("c:e:a").value)
        cloud.create(listOf(costOp("desk", 200, "c:e:a", "theirs")))
        assertEquals(true, sync())
        assertEquals("theirs", costs.values()["c:e:a"])
        costs.change(mapOf("c:e:a" to ""), now = 300)
        sync()
        assertEquals("", costValues(cloud.ops).getValue("c:e:a").value)
        assertEquals(false, sync())
        assertTrue(phoneTasks().isEmpty())
    }

    @Test
    fun `news settings go both ways`() = runBlocking {
        var settings = NewsSettings().mute("golf")
        val news = object : NewsFile {
            override fun update(change: (NewsSettings) -> NewsSettings) {
                settings = change(settings)
            }
        }
        fun sync() = runBlocking { TaskSync.sync(db, cloud, stateFile, ++clock * 10, news = news) }
        assertEquals(false, sync())
        assertEquals("1", newsValues(cloud.ops).getValue("mute:golf").value)
        cloud.create(listOf(newsOp("desk", 200, "mute:crypto", "1")))
        assertEquals(true, sync())
        assertEquals(setOf("golf", "crypto"), settings.muted)
        assertEquals(false, sync())
        assertTrue(phoneTasks().isEmpty())
    }

    private suspend fun routine(id: String) =
        db.ownedTaskDao().getById("routine:$id")?.routineJson.orEmpty()

    private suspend fun carry() = RoutineCarryOver.run(RuntimeEnvironment.getApplication(), db, stateFile)

    @Test
    fun `a window changed on the computer reaches the routine's task once`() = runBlocking {
        File(stateFile.parentFile, "routine-lines-pending").delete()
        cloud.routineEdits = listOf(RoutineEdit.new("gym", "mon 18:00-20:00", "", at = 100))
        sync()
        assertEquals(true, carry())
        assertTrue("mon 18:00-20:00" in routine("gym"))
        sync()
        assertEquals(false, carry())
    }

    @Test
    fun `a routine added on the computer arrives with its window`() = runBlocking {
        File(stateFile.parentFile, "routine-defs-applied").delete()
        File(stateFile.parentFile, "routine-lines-pending").delete()
        cloud.defs = listOf(com.lifeops.briefing.sync.RoutineDef.new(
            "water-1", null, com.lifeops.briefing.sync.RoutineShape("Water", 1, 3, "since_last", "notify"), at = 50,
        ))
        cloud.routineEdits = listOf(RoutineEdit.new("water-1", "mon 18:00-20:00", "", at = 100))
        sync()
        assertEquals(true, carry())
        assertTrue("mon 18:00-20:00" in routine("water-1"))
        sync()
        assertEquals(false, carry())
    }

    @Test
    fun `a completion moved on the computer moves once`() = runBlocking {
        db.tickRoutine("partner", 5_000)
        cloud.moves = listOf(CompletionMove.new("partner", 5_000, 3_000, at = 6_000))
        assertEquals(true, sync())
        assertEquals(false, sync())
        assertEquals(listOf(3_000L), db.doneMillis("partner"))
    }

    @Test
    fun `a completion moved before its routine was carried over moves afterwards`() = runBlocking {
        File(stateFile.parentFile, "routine-lines-pending").delete()
        db.historyEventDao().insert(HistoryEventEntity(domain = "partner", timestampEpochMillis = 200_000_000, eventType = "completed"))
        cloud.moves = listOf(CompletionMove.new("partner", 200_000_000, 50_000_000, at = 300_000_000))
        sync()
        carry()
        assertEquals(listOf(dayOf(50_000_000)), db.doneMillis("partner").map { dayOf(it) })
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

    /** The result is easy to drop, and dropping it leaves widgets stale, so the app
     * syncs only through syncAndTell, which cannot drop it. */
    @Test
    fun `the app syncs only in the way that tells the widgets`() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
        assertEquals(1, sources.sumOf { Regex("TaskSync\\.sync\\(|(?<![\\w.])sync\\(db,").findAll(it).count() })
        assertTrue(sources.any { Regex("syncAndTell\\(LifeOpsDatabase[^{]*\\{\\s*localTasksChanged").containsMatchIn(it) })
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
    fun `a lost database takes its tasks back and deletes nothing`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        repository.create("A", 60_000, 0)
        repository.create("B", 60_000, 0)
        sync()
        for (offlineFirst in listOf(true, false)) {
            db.close()
            db = emptyDatabase()
            if (offlineFirst) {
                cloud.offline = true
                assertTrue(runCatching { sync() }.isFailure)
                cloud.offline = false
            }
            sync()
            assertEquals(setOf("A", "B"), phoneTasks().map { it.title }.toSet())
            assertEquals(2, desktopTasks().size)
        }
        // Deleting everything on purpose still counts.
        phoneTasks().forEach { db.ownedTaskDao().deleteById(it.id) }
        sync()
        assertTrue(desktopTasks().isEmpty())
    }

    @Test
    fun `a sync cut off after writing the table does not claim the computer's changes`() = runBlocking {
        val repository = OwnedTaskRepository(db)
        repository.create("A", 60_000, 0)
        val gone = repository.create("Gone", 60_000, 0)
        sync()
        val base = TaskSyncState.load(stateFile).base
        desktop { list -> list.filter { it.id != gone.id }.map { it.copy(title = "first") } }
        sync()
        // As left by a crash before the last save: log merged, base from before.
        TaskSyncState.load(stateFile).copy(base = base).save(stateFile)
        desktop { list -> list.map { it.copy(title = "second") } }
        val deletes = cloud.ops.count { it.set == null }
        clock += 1_000
        sync()
        assertEquals("second", phoneTasks().single().title)
        assertEquals("second", desktopTasks().single().title)
        assertEquals(deletes, cloud.ops.count { it.set == null })
    }

    @Test
    fun `revoking turns sync off only when it worked`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals("Sync is off", PhoneCloud.revoke(context, null))
        val unreachable = Firestore(FirebaseProject("demo", "k"), newSyncKey(), "http://127.0.0.1:1")
        assertEquals("Offline", PhoneCloud.revoke(context, unreachable))
        assertEquals("Offline", PhoneCloud.problem(context))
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
