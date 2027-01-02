package com.lifeops.briefing.board

import com.lifeops.briefing.rules.JavaScriptRuntime
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

private fun at(text: String) = LocalDateTime.parse("2027-01-$text")

/** Every board shows an upcoming event and task, and a night's hours keep the day they began. */
class BoardResolverNextTest {
    private val resolver = BoardResolver(JavaScriptRuntime())
    private val moment = Moment(
        at("04T12:00"),
        events = listOf(BoardEvent("Over", at("04T08:00"), at("04T09:00")), BoardEvent("Dinner", at("04T19:00"))),
        tasks = listOf(BoardTask("Soon", start = at("04T13:00")), BoardTask("Big", start = at("04T18:00"), priority = 3)),
    )

    private fun cards(vararg blocks: Block.Content) = runBlocking {
        resolver.resolve(Board("a", "a", listOf(Scene("s", blocks = blocks.map { Block(it) }))), moment).cards
    }

    @Test
    fun aBoardWithNeitherGetsBothFirst() {
        val cards = cards(Block.Content.Text("Hi"))
        assertEquals(listOf("next", "text"), cards.map { it.kind })
        assertEquals(listOf("7:00 PM  Dinner", "6:00 PM  Big"), cards[0].lines)
    }

    @Test
    fun onlyTheMissingKindIsAdded() {
        val cards = cards(Block.Content.Calendar())
        assertEquals(listOf("calendar", "next"), cards.map { it.kind })
        assertEquals(listOf("6:00 PM  Big"), cards[1].lines)
        assertEquals(listOf("tasks", "calendar"), cards(Block.Content.Tasks(), Block.Content.Calendar()).map { it.kind })
    }

    @Test
    fun anOverdueTaskComesBeforeAnImportantOne() {
        val late = moment.copy(tasks = moment.tasks + BoardTask("Late", due = at("03T10:00")))
        val cards = runBlocking { resolver.resolve(Board("a", "a", emptyList()), late).cards }
        assertEquals("Sun 10:00 AM  Late", cards.single().lines[1])
    }

    @Test
    fun fridayNightLastsPastMidnight() {
        val night = Condition.All(listOf(
            Condition.Days(setOf(DayOfWeek.FRIDAY)),
            Condition.Time(LocalTime.of(22, 0), LocalTime.of(2, 0)),
        ))
        val board = Board("a", "a", listOf(Scene("out", night)))
        fun shows(time: String) =
            runBlocking { resolver.resolve(board, Moment(at(time))).scenes.isNotEmpty() }
        // 2027-01-08 is a Friday.
        assertEquals(listOf(false, true, true, false),
            listOf(shows("08T01:00"), shows("08T23:00"), shows("09T01:00"), shows("09T23:00")))
    }
}
