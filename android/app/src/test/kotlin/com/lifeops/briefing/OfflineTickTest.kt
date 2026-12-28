package com.lifeops.briefing

import android.content.Context
import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.scheduling.WorkHours
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/** A tick that cannot reach FlowSavvy still works, from the last good fetch. */
@RunWith(RobolectricTestRunner::class)
class OfflineTickTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private val fetchedAt = LocalDateTime.of(2026, 8, 2, 9, 0)
    private val now = fetchedAt.plusHours(1)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private val fetch = FlowSavvyFetchResult(
        listOf(RawScheduleItem("s1", "task", "Essay", "2026-08-02T15:00:00", endTime = "2026-08-02T16:00:00")),
        listOf(RawTaskItem("a1", "Late reading", "2026-08-01T07:00:00", 60, null, priority = 2, after = listOf("a0"))),
    )

    private fun tick() = runBlocking {
        runOfflineTick(context, db, null, now, null, null, WorkHours(Duration.ofHours(3)), emptyList())
    }

    @Test
    fun theCacheReturnsWhatWasSaved() {
        assertNull(FlowSavvyCache.load(context))
        FlowSavvyCache.save(context, fetch, fetchedAt)
        assertEquals(fetch, FlowSavvyCache.load(context)!!.result)
    }

    @Test
    fun warningsAndScheduleComeFromTheLastGoodFetch(): Unit = runBlocking {
        FlowSavvyCache.save(context, fetch, fetchedAt)
        tick()
        val stored = BriefingStore.read(context)
        assertTrue(stored.briefing!!.reasons.any { "Late reading" in it.title.orEmpty() })
        assertEquals(listOf("Essay"), stored.nextTasks!!.tasks.map { it.title })
        assertEquals(fetchedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), stored.nextTasks!!.fetchedAtEpochMillis)
    }

    @Test
    fun withNothingFetchedTheShownScheduleStays() = runBlocking {
        val before = runComputeTick(db, FlowSavvyFetch { fetch }, null, fetchedAt)
        applyComputeTickResult(context, before)
        tick()
        assertEquals(listOf("Essay"), BriefingStore.read(context).nextTasks!!.tasks.map { it.title })
    }
}
