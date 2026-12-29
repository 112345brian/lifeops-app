package com.lifeops.briefing

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SnapshotRoutine
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.sync.newRoutineId
import com.lifeops.briefing.sync.withRoutineDefs
import com.lifeops.briefing.ui.matchesSearch
import com.lifeops.briefing.ui.moneyBreakdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineDefTest {
    private val water = RoutineShape("Water plants", 2, 7, "window", "notify")

    private fun snapshot(vararg routines: SnapshotRoutine) =
        PhoneSnapshot(100, BriefingState.empty(), NextTasksState.empty(), routines.toList(), emptyList())

    @Test
    fun `a definition reads back as it was sent`() {
        val made = RoutineDef.new("r-1", water, water.copy(title = "  Plants\u0000 "), at = 5)
        assertEquals("Plants", made.shape.title)
        assertEquals(made, RoutineDef.parse(made.toLine()))
        val new = RoutineDef.new("r-2", null, water, at = 5)
        assertNull(RoutineDef.parse(new.toLine())!!.was)
    }

    @Test
    fun `what cannot be a routine is refused both ways`() {
        for (bad in listOf(water.copy(title = " "), water.copy(times = 0), water.copy(perDays = 0),
            water.copy(anchor = "x"), water.copy(onDue = ""), water.copy(title = "a".repeat(201)))) {
            assertThrows(IllegalArgumentException::class.java) { RoutineDef.new("r", null, bad) }
        }
        val line = RoutineDef.new("r", null, water, at = 5).toLine()
        assertNull(RoutineDef.parse(line.replace("\"times\":2", "\"times\":0")))
        assertNull(RoutineDef.parse("""{"v":"routine","id":"x","t":1,"routine":"r"}"""))
        assertNull(RoutineDef.parse("not json"))
    }

    @Test
    fun `an old value out of range can still be changed`() {
        val odd = water.copy(title = "")
        assertEquals(odd, RoutineDef.parse(RoutineDef.new("r", odd, water, at = 5).toLine())!!.was)
    }

    @Test
    fun `ids are words with a random end`() {
        assertEquals("water-the-plants-abc", newRoutineId(" Water: the plants! ", "abc"))
        assertEquals("routine-abc", newRoutineId("日本", "abc"))
    }

    @Test
    fun `what is still on its way shows over the snapshot`() {
        val gym = SnapshotRoutine("gym", "Gym", 4, 7, "window", window = "@w")
        val shown = snapshot(gym).withRoutineDefs(listOf(
            RoutineDef.new("new", null, water, at = 200),
            RoutineDef.new("new", water, water.copy(title = "Ferns"), at = 300),
            RoutineDef.new("gym", null, water.copy(title = "Lift"), at = 50),
            RoutineDef.new("gone", water, water, at = 400),
        ))
        assertEquals(listOf("Gym", "Ferns"), shown.routines.map { it.title })
        assertEquals("@w", shown.routines[0].window)
    }

    @Test
    fun `when due travels in the snapshot and an old one says notify`() {
        val made = snapshot(SnapshotRoutine("a", "A", 1, 7, "window", onDue = "schedule_task"))
        assertEquals("schedule_task", PhoneSnapshot.fromJson(made.toJson()).routines.single().onDue)
        val old = made.toJson().replace(",\"onDue\":\"schedule_task\"", "")
        assertEquals("notify", PhoneSnapshot.fromJson(old).routines.single().onDue)
    }

    @Test
    fun `search matches every word anywhere in the task`() {
        assertTrue(matchesSearch("essay course", "Submit essay", "Course", null))
        assertTrue(matchesSearch("PAGES", "Read", null, "pages 80 to 110"))
        assertTrue(matchesSearch("  ", "Anything", null, null))
        assertEquals(false, matchesSearch("essay gym", "Submit essay", "Course", ""))
    }

    @Test
    fun `the money categories add up to the figure`() {
        val state = BriefingState.empty().withMoney(
            MoneyReading(listOf(YnabCategoryBalance("Fun", 40), YnabCategoryBalance("Rent", 900))), setOf("fun"),
        )
        assertEquals(listOf("Fun"), BriefingState.fromJson(state.toJson()).moneyCounted)
        val same = moneyBreakdown(state, 40)
        assertEquals(listOf("Fun" to 40), same.counted)
        assertEquals(listOf("Rent" to 900), same.others)
        assertEquals(listOf("Fun" to 40, "Planned" to -15), moneyBreakdown(state, 25).counted)
        // Nothing is marked as counted: all are listed, with no made-up difference.
        val unmarked = moneyBreakdown(state.copy(moneyCounted = emptyList()), 40)
        assertEquals(emptyList<Pair<String, Int>>(), unmarked.counted)
        assertEquals(2, unmarked.others.size)
        assertEquals(emptyList<String>(), state.withoutMoney().moneyCounted)
    }
}
