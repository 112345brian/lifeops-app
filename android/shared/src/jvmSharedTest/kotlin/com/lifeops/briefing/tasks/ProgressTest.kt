package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressTest {
    private val task = SyncTask("local:e", "Essay", 4 * 3_600_000L, earliestStartEpochMillis = 0,
        completedDurationMillis = 600_000, spentJson = """{"log:1:a":600000,"timer:2":600000}""")

    @Test fun `time added is kept as its own session`() {
        val more = task.completedFor(3_600_000, now = 3)
        assertEquals(3_600_000, more.spentDurationMillis)
        assertEquals("""{"log:1:a":600000,"log:3":1800000,"timer:2":600000}""", more.spentJson)
    }

    @Test fun `time taken back comes off the newest first, then what came before`() {
        assertEquals("""{"log:1:a":600000,"timer:2":0}""", task.completedFor(1_200_000, 3).spentJson)
        val none = task.completedFor(0, 3)
        assertEquals(0, none.spentDurationMillis)
        assertEquals(0, none.completedDurationMillis)
    }
}
