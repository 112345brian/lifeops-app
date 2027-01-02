package com.lifeops.briefing

import com.lifeops.briefing.routines.setRoutineOff
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import org.robolectric.annotation.Config

/** No widget is placed in any of these: everything must work without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BriefingStoreTest {

    private lateinit var db: LifeOpsDatabase
    private val context get() = RuntimeEnvironment.getApplication()
    private val now = LocalDateTime.of(2026, 8, 2, 9, 0)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        // The app's own database is made new here, where built-ins start off; these are about one in use.
        runBlocking {
            val own = LifeOpsDatabase.getInstance(context)
            RoutineDefaults.ALL.forEach { own.setRoutineOff(it.id, false) }
        }
    }

    @After
    fun tearDown() = db.close()

    private fun tasks(vararg ids: String) = NextTasksState(tasks = ids.map { NextTask(it, "Task $it", null) })

    private suspend fun tick() =
        applyComputeTickResult(context, runComputeTick(db, EmptyFlowSavvyFetch, 500, now))

    private suspend fun load() = TodayRepository.load(context)

    @Test
    fun nothingIsComputedAtFirst() = runBlocking {
        assertFalse(load().computed)
    }

    @Test
    fun theTickIsReadBackAndCountsAsComputed() = runBlocking {
        tick()

        val today = load()
        assertTrue(today.computed)
        assertTrue(!today.briefing.attentionHeadline.isNullOrBlank())
    }

    @Test
    fun otherWritersDoNotCountAsComputed() = runBlocking {
        BriefingStore.persistBriefing(context, BriefingState(date = "2026-08-02", text = "pushed"))
        BriefingStore.persistNextTasks(context, tasks("a"))
        refreshGymStateForAllWidgets(context, db, now)
        refreshSocialStateForAllWidgets(context, db, now)

        val today = load()
        assertFalse(today.computed)
        assertEquals("pushed", today.briefing.text)
        assertEquals(listOf("a"), today.nextTasks.tasks.map { it.id })
        assertEquals(0, today.briefing.gymLast7d)
    }

    @Test
    fun aPushKeepsThePhonesOwnMoneyFigure() = runBlocking {
        BriefingStore.updateBriefing(context) { it.copy(discretionaryCurrentDollars = 42) }
        BriefingStore.persistBriefing(context, BriefingState(date = "2026-08-02", text = "pushed"))

        assertEquals(42, load().briefing.discretionaryCurrentDollars)
    }

    @Test
    fun aPublishedNudgeIsStoredAndCleared() = runBlocking {
        StickyNudges.publish(context, StickyNudges.GYM, "GO", LocalDate.now())
        assertEquals(listOf("GO"), load().briefing.nudges)

        StickyNudges.publish(context, StickyNudges.GYM, null, LocalDate.now())
        assertEquals(emptyList<String>(), load().briefing.nudges)
    }

    @Test
    fun aTickedTaskStaysHiddenThenComesBackIfNeverConfirmed() = runBlocking {
        BriefingStore.persistNextTasks(context, tasks("a", "b"))
        BriefingStore.removeTask(context, "a")
        BriefingStore.persistNextTasks(context, tasks("a", "b"))
        assertEquals(listOf("b"), load().nextTasks.tasks.map { it.id })

        BriefingStore.restoreExpired(context, System.currentTimeMillis() + 11 * 60 * 1000L)
        assertEquals(listOf("b", "a"), load().nextTasks.tasks.map { it.id })
    }

    @Test
    fun concurrentChangesAreAllKept() = runBlocking {
        (1..20).map {
            async(Dispatchers.Default) {
                BriefingStore.updateBriefing(context) { s -> s.copy(gymTarget = (s.gymTarget ?: 0) + 1) }
            }
        }.awaitAll()

        assertEquals(20, load().briefing.gymTarget)
    }

    @Test
    fun aDamagedFileReadsAsEmptyAndCanBeWritten() = runBlocking {
        context.preferencesDataStoreFile("lifeops_briefing").apply { parentFile!!.mkdirs() }
            .writeBytes(byteArrayOf(-1, -1, -1, -1))

        assertFalse(load().computed)
        tick()
        assertTrue(load().computed)
    }

    @Test
    fun unreadableJsonIsNotComputed() {
        val stored = mutablePreferencesOf(
            WidgetKeys.BRIEFING_JSON to "{not json",
            WidgetKeys.NEXT_TASKS_JSON to tasks("a").toJson(),
        ).summary()

        assertNull(stored.briefing)
        assertFalse(stored.computed)
        assertEquals(1, stored.nextTasks?.tasks?.size)
    }

    @Test
    fun widgetStateFromAnEarlierVersionIsTakenOverNewestFirst() {
        fun widget(text: String, at: Long, pending: String) = mutablePreferencesOf(
            WidgetKeys.BRIEFING_JSON to
                BriefingState(date = null, text = text, attentionState = "ok", fetchedAtEpochMillis = at).toJson(),
            WidgetKeys.NEXT_TASKS_JSON to tasks(text).copy(fetchedAtEpochMillis = at).toJson(),
            WidgetKeys.PENDING_REMOVED_JSON to pending,
        )
        val damaged = mutablePreferencesOf(
            WidgetKeys.BRIEFING_JSON to "{", WidgetKeys.NEXT_TASKS_JSON to "[", WidgetKeys.PENDING_REMOVED_JSON to "x",
        )

        val migrated = migratedFromWidgets(
            mutablePreferencesOf(),
            listOf(damaged, widget("old", 1, """{"a":{}}"""), widget("new", 2, """{"b":{}}""")),
        )

        val stored = migrated.summary()
        assertEquals("new", stored.briefing?.text)
        assertEquals(listOf("new"), stored.nextTasks?.tasks?.map { it.id })
        assertTrue(stored.computed)
        val pending = JSONObject(migrated[WidgetKeys.PENDING_REMOVED_JSON]!!)
        assertTrue(pending.has("a") && pending.has("b"))
    }

    @Test
    fun migratingNeverReplacesWhatTheStoreHas() {
        val current = mutablePreferencesOf(WidgetKeys.NEXT_TASKS_JSON to tasks("kept").toJson())
        val widget = mutablePreferencesOf(WidgetKeys.NEXT_TASKS_JSON to tasks("stale").toJson())

        val stored = migratedFromWidgets(current, listOf(widget)).summary()

        assertEquals(listOf("kept"), stored.nextTasks?.tasks?.map { it.id })
        assertFalse(stored.computed)
    }

    /** A second writer would fork the widgets from the app again. */
    @Test
    fun onlyTheStoreTouchesTheSummaryKeys() {
        val allowed = setOf("BriefingStore.kt", "WidgetKeys.kt", "PendingRemovals.kt")
        val viewState = setOf("WidgetConfigActivity.kt", "CompleteTaskAction.kt")
        val keys = Regex(
            """\b(BRIEFING_JSON|NEXT_TASKS_JSON|PENDING_REMOVED_JSON|LAST_FETCHED_AT)\b""" +
                """|"(briefing_json|next_tasks_json|pending_removed_json|last_fetched_at)"""",
        )
        val sources = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.any { it.name == "BriefingStore.kt" })
        val offenders = sources.flatMap { file ->
            val code = file.readLines().map { it.trim() }.filterNot { it.startsWith("*") || it.startsWith("/") }
            code.filter {
                (file.name !in allowed && keys.containsMatchIn(it)) ||
                    // Widget state holds what one widget shows: display settings, and ticks that can still be undone.
                    (file.name !in viewState && "updateAppWidgetState" in it)
            }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }
}
