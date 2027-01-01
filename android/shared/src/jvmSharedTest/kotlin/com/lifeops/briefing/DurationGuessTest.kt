package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DurationGuessTest : PlatformTest() {
    private val min = 60_000L

    private fun minutes(title: String, past: List<PastTask> = emptyList(), kind: String? = null) =
        suggestDuration(title, kind, past).millis / min

    private fun gave(title: String, minutes: Long, kind: String? = null) =
        PastTask(title, kind, minutes * min, 0, completed = false)

    private fun timed(title: String, minutes: Long, kind: String? = null) = PastTask(
        title, kind, 30 * min, minutes * min, completed = true, spentJson = "{\"a\":${minutes * min}}", given = false,
    )

    @Test
    fun `common tasks and the amounts a title names`() {
        val expected = mapOf(
            "take out the trash" to 5L, "essay due friday" to 180L, "15 page essay" to 900L,
            "read 30 pages" to 90L, "20 practice problems" to 200L, "read chapters 3-5" to 135L,
            "write 2,000 words" to 240L, "submit 15 page essay" to 10L, "email prof about essay" to 10L,
            "buy groceries" to 60L, "walk 45 min" to 45L,
        )
        expected.forEach { (title, want) -> assertEquals(title, want, minutes(title)) }
    }

    @Test
    fun `an unknown title gets the default and no mark`() {
        listOf("xyzzy", "", "   ", "\u0000", "pages", "0 page zz").forEach {
            val guess = suggestDuration(it, null, emptyList())
            assertEquals(it, DEFAULT_ESTIMATE_MILLIS, guess.millis)
            assertNull(it, guess.why)
        }
        assertTrue(suggestDuration("15 page essay ".repeat(10_000), null, emptyList()).millis > 0)
        assertEquals(6_000L, minutes("999999 page essay"))
    }

    @Test
    fun `the user's own times and figures come first`() {
        assertEquals(40, minutes("water garden", listOf(timed("water the garden", 40))))
        assertEquals(15, minutes("take out the trash", listOf(gave("trash night", 15))))
        // A corrected rate carries to another amount.
        val corrected = listOf(gave("3 page essay", 135))
        assertEquals(675, minutes("15 page essay", corrected))
        assertTrue(suggestDuration("15 page essay", null, corrected).why!!.contains("your pace"))
        // Reading pages says nothing about writing them.
        assertEquals(900, minutes("15 page essay", listOf(gave("read 10 pages", 100))))
        // The app's own guesses teach nothing.
        assertEquals(5, minutes("take out the trash", listOf(gave("take out the trash", 30).copy(given = false))))
    }

    @Test
    fun `the kind's times beat a common figure but not a named amount`() {
        val past = List(3) { timed("Rivers $it", 100, "essay") }
        assertEquals(100, minutes("term paper", past, "essay"))
        assertEquals(900, minutes("15 page essay", past, "essay"))
    }

    @Test
    fun `replanning keeps a guess made from the title`() {
        val history = List(3) { n ->
            SyncTask("h$n", "Rivers $n", 30 * min, earliestStartEpochMillis = 0, kind = "essay", completed = true,
                spentJson = "{\"log:$n:x\":${100 * min}}", estimateGuessed = true)
        }
        val new = SyncTask("new", "15 page essay", 900 * min, earliestStartEpochMillis = 0, kind = "essay",
            estimateGuessed = true)
        // One added before there were title guesses is not rewritten.
        val old = new.copy(id = "old", estimatedDurationMillis = 30 * min)
        val after = replan(history + new + old).associateBy { it.id }
        assertEquals(900 * min, after.getValue("new").estimatedDurationMillis)
        assertEquals(30 * min, after.getValue("old").estimatedDurationMillis)
        val learning = Learning(history + new + old)
        assertTrue(learning.plan(new).estimate.why!!.startsWith("Guess: "))
        assertNull(learning.plan(old).estimate.why)
    }
}
