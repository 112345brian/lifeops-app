package com.lifeops.briefing.taste

import com.lifeops.briefing.ai.orderStamp
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.parseOps
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteTest {
    private val now = Instant.parse("2027-01-04T09:00:00Z")
    private val at = now.toEpochMilli()
    private val day = 86_400_000L

    private fun task(id: String, list: String? = null, minutes: Long = 60, due: Int? = null, priority: Int = 0) =
        SyncTask(id, "Secret $id", minutes * 60_000, earliestStartEpochMillis = 0, listName = list,
            deadlineEpochMillis = due?.let { at + it * day }, priority = priority)

    /** The user drags the course task over the home one, [times] on different tasks. */
    private fun dragged(times: Int) = (1..times).map { n ->
        val before = listOf(task("home$n"), task("course$n", "Course"))
        choiceFrom(Decided.MOVED, "course$n", before, listOf("course$n", "home$n"), at + n * 600_000L)!!
    }

    private fun stored(choices: List<Choice>) = remembering(emptyMap(), choices)

    private fun said(choices: List<Choice>) = profile(choices, at)

    @Test fun `a few choices claim nothing`() {
        for (times in 1..4) assertEquals(emptyList<String>(), said(dragged(times)))
        assertEquals("", tasteNote(stored(dragged(4)), at))
    }

    @Test fun `enough choices say what goes first`() {
        assertEquals(listOf("Puts Course first (10 of 10)"), said(dragged(10)))
        assertTrue("Puts Course first" in tasteNote(stored(dragged(10)), at))
    }

    @Test fun `two lists that only ever oppose share the credit`() {
        val opposed = dragged(6).map { c -> c.copy(over = c.over.map { it.copy(list = "Home") }) }
        assertEquals(emptyList<String>(), said(opposed))
    }

    @Test fun `old choices fade`() {
        assertEquals(emptyList<String>(), profile(dragged(10), at + 500 * day))
    }

    @Test fun `mixed choices say nothing`() {
        val back = dragged(10).mapIndexed { n, c -> if (n % 2 == 0) c.copy(first = c.over, over = c.first) else c }
        assertEquals(emptyList<String>(), said(back))
    }

    @Test fun `coin-flip choices rarely claim anything`() {
        val claimed = (1..200).count { seed ->
            val random = java.util.Random(seed.toLong())
            said(dragged(8).map { if (random.nextBoolean()) it else it.copy(first = it.over, over = it.first) }).isNotEmpty()
        }
        assertTrue("$claimed of 200", claimed < 30)
    }

    @Test fun `moving one task over and over is not a rule`() {
        val same = (1..9).map { n -> dragged(1).single().copy(at = at + n * 600_000L) }
        assertEquals(emptyList<String>(), said(same))
    }

    @Test fun `one decision that moved many tasks counts once`() {
        assertEquals(emptyList<String>(), said(dragged(10).map { it.copy(at = at) }))
    }

    @Test fun `a drag undone at once leaves no lean`() {
        val undone = dragged(10).flatMap { listOf(it, it.copy(at = it.at + 1000, first = it.over, over = it.first)) }
        assertEquals(emptyList<String>(), said(undone))
    }

    @Test fun `accepting what the profile itself suggested changes nothing`() {
        val echoed = dragged(10).map { it.copy(how = Decided.ACCEPTED, noteShown = true) }
        assertEquals(emptyList<String>(), said(echoed))
        assertEquals(said(dragged(10)), said(dragged(10) + echoed.map { it.copy(at = it.at + 1) }))
    }

    @Test fun `a proposal is weaker evidence than a drag`() {
        assertEquals(emptyList<String>(), said(dragged(10).map { it.copy(how = Decided.DENIED) }))
    }

    @Test fun `a choice saved without the note mark still reads`() {
        val old = stored(dragged(1)).mapValues { it.value.replace(",\"note\":false", "") }
        assertEquals(dragged(1), choices(old))
    }

    @Test fun `what is kept has no titles, and survives a save`() {
        val saved = stored(dragged(5))
        assertTrue(saved.values.none { "Secret" in it })
        assertEquals(dragged(5), choices(saved))
    }

    @Test fun `a down move says the passed task went first`() {
        val before = listOf(task("a", "Home"), task("b", "Course"), task("c"))
        val choice = choiceFrom(Decided.MOVED, "a", before, listOf("b", "a", "c"), at)!!
        assertEquals(listOf("b"), choice.first.map { it.id })
        assertEquals(listOf("a"), choice.over.map { it.id })
        assertNull(choiceFrom(Decided.MOVED, "a", before, listOf("a", "b", "c"), at))
    }

    @Test fun `only the newest are kept, and clearing blanks them all`() {
        var saved = emptyMap<String, String>()
        (1..210).forEach { n -> saved = saved + remembering(saved, listOf(dragged(1).single().copy(at = at + n))) }
        assertEquals(200, choices(saved).size)
        assertEquals(at + 11, choices(saved).first().at)
        assertEquals(emptyList<Choice>(), choices(saved + forgetting(saved)))
    }

    @Test fun `choices and clearing travel like other settings`() {
        fun ops(values: Map<String, String>, time: Long) = values.map { (k, v) -> hourOp("phone", time, k, v) }
        val saved = stored(dragged(5))
        val there = parseOps(ops(saved, 1000).joinToString("\n") { it.toLine() })
        val values = hourValues(there).mapValues { it.value.value }
        assertEquals(dragged(5), choices(values))
        // They make no task of their own.
        assertTrue(materialize(there).isEmpty())
        val cleared = hourValues(there + ops(forgetting(values), 2000)).mapValues { it.value.value }
        assertTrue(choices(cleared).isEmpty())
    }

    private val hours = WorkHours(Duration.ofHours(2))
    // "c" is new, so it is not lingering and takes time.
    private val listed = listOf(task("a", minutes = 240, due = 2), task("b", minutes = 60, due = 3),
        task("c", minutes = 60).copy(earliestStartEpochMillis = at))

    private fun order(tasks: List<SyncTask>) =
        inTaskOrder(tasks, syncFits(tasks, hours, now, ZoneOffset.UTC)).map { it.id }

    private fun propose(answer: String, tasks: List<SyncTask> = listed) =
        proposeOrder(answer, tasks, tasks, emptyList(), hours, now, ZoneOffset.UTC, false)

    @Test fun `an accepted order is the order, and nothing changes before that`() {
        val offered = propose("3, 1, 2")!!
        assertEquals(listOf("c", "a", "b"), offered.order)
        assertEquals(listOf("a", "b", "c"), order(listed))
        assertEquals(offered.order, order(listed.map { offered.changes[it.id]?.invoke(it) ?: it }))
    }

    @Test fun `the app's planner says what does not fit`() {
        // Put last, "a" would be late, so the planner still does it first.
        assertEquals(emptyList<String>(), propose("3, 2, 1")!!.cannotFit)
        val tooBig = listed.map { if (it.id == "a") it.copy(estimatedDurationMillis = 60_000 * 600) else it }
        assertEquals(listOf("Can't fit Secret a by Wed"), propose("3, 2, 1", tooBig)!!.cannotFit)
        assertEquals(emptyList<String>(), propose("2", listed.map { it.copy(estimatedDurationMillis = 60_000 * 30) })!!.cannotFit)
    }

    @Test fun `headings are not crossed and left out tasks keep their order`() {
        val tasks = listOf(task("urgent", priority = 2), task("a"), task("b"))
        assertEquals(listOf("urgent", "b", "a"), propose("3", tasks)!!.order)
    }

    @Test fun `an answer with no numbers is no proposal`() {
        assertNull(propose("I cannot help with that"))
        assertNull(propose("99"))
    }

    @Test fun `later changes make a proposal stale`() {
        val offered = propose("3, 1, 2")!!
        assertEquals(offered.stamp, orderStamp(listed))
        assertNotEquals(offered.stamp, orderStamp(listed.drop(1)))
        assertNotEquals(offered.stamp, orderStamp(listed.map { it.copy(priority = 1) }))
    }

    @Test fun `refusing puts the user's order ahead of the proposed`() {
        val offered = propose("3, 1, 2")!!
        val accepted = offered.choices(true).single()
        val denied = offered.choices(false).single()
        assertEquals(listOf("c"), accepted.first.map { it.id })
        assertEquals(listOf("c"), denied.over.map { it.id })
        assertEquals(Decided.DENIED, denied.how)
    }
}
