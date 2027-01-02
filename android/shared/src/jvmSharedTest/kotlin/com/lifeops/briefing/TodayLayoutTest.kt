package com.lifeops.briefing

import com.lifeops.briefing.board.Block
import com.lifeops.briefing.board.Board
import com.lifeops.briefing.board.BoardEvent
import com.lifeops.briefing.board.BoardResolver
import com.lifeops.briefing.board.BoardTask
import com.lifeops.briefing.board.Condition
import com.lifeops.briefing.board.Moment
import com.lifeops.briefing.board.Scene
import com.lifeops.briefing.board.TaskFilter
import com.lifeops.briefing.board.todayBoard
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.TileKind
import com.lifeops.briefing.ui.TodaySection
import com.lifeops.briefing.ui.defaultTodaySections
import com.lifeops.briefing.ui.resolveToday
import com.lifeops.briefing.ui.routineRows
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 2027-01-04 is a Monday.
private val NOW = LocalDateTime.parse("2027-01-04T09:00")

class TodayLayoutTest {
    private fun board(vararg blocks: Block) =
        Board("today", "Today", blocks.mapIndexed { i, b -> Scene("s$i", blocks = listOf(b)) }, stack = true)

    private fun sections(board: Board, moment: Moment = Moment(NOW)) = runBlocking { resolveToday(board, moment) }

    private fun cards(vararg blocks: Block, moment: Moment) = runBlocking {
        BoardResolver().resolve(board(*blocks), moment).cards
    }

    @Test
    fun theDefaultIsTheListThenTilesInOneRowThenRoutinesThenComingUp() {
        val parts = defaultTodaySections()
        assertEquals(
            listOf("Agenda", "Tiles", "Routines", "ComingUp"),
            parts.map { it::class.simpleName },
        )
        assertEquals(listOf(TileKind.MONEY, TileKind.GYM), (parts[1] as TodaySection.Tiles).tiles.map { it.kind })
    }

    @Test
    fun theNewBlocksReadBack() {
        val blocks = listOf(Block(Block.Content.Agenda(4)), Block(Block.Content.Money), Block(Block.Content.Gym),
            Block(Block.Content.ComingUp(2)))
        val saved = board(*blocks.toTypedArray())
        assertEquals(saved, Board.fromJson(saved.toJson().toString()))
        assertEquals(todayBoard(), Board.fromJson(todayBoard().toJson().toString()))
    }

    @Test
    fun aPartSwitchedOffOrOutOfItsConditionIsNotShown() {
        val off = board(Block(Block.Content.Money), Block(Block.Content.Gym,
            showIf = Condition.Time(java.time.LocalTime.of(17, 0), java.time.LocalTime.of(23, 0))))
        assertEquals(1, (sections(off).single() as TodaySection.Tiles).tiles.size)
        assertTrue(sections(off.copy(scenes = off.scenes.map { it.copy(enabled = false) })).isEmpty())
    }

    @Test
    fun aTaskListFiltersAndKeepsTheIdsToTickThemBy() {
        val moment = Moment(NOW, tasks = listOf(
            BoardTask("Essay draft", due = NOW.minusDays(1), id = "a"),
            BoardTask("Essay final", due = NOW.plusDays(3), id = "b"),
            BoardTask("Laundry", due = NOW.minusDays(2), id = "c"),
        ))
        val list = sections(board(Block(Block.Content.Tasks(TaskFilter.OVERDUE, contains = "essay"))), moment)
            .single() as TodaySection.Tasks
        assertEquals("Overdue", list.title)
        assertEquals(listOf("a"), list.rows.map { it.id })
        // Nothing to act on, nothing shown.
        assertTrue(sections(board(Block(Block.Content.Tasks(contains = "nothing"))), moment).isEmpty())
    }

    @Test
    fun aBlockWithoutRowsOfItsOwnIsDrawnAsItsCard() {
        val part = sections(board(Block(Block.Content.Text("Hello {day}")))).single() as TodaySection.Cards
        assertEquals(listOf("Hello Monday"), part.cards.single().lines)
    }

    @Test
    fun routinesListWhatThereIsSomethingToDoAbout() {
        val today = NOW.toLocalDate()
        val lanes = listOf(
            RoutineLane("meal", "Meal prep", "Late", due = true),
            RoutineLane("partner", "Partner", "On track", lastDone = today.minusDays(1)),
            RoutineLane("laundry", "Laundry", "Done today", RowActions(done = true), lastDone = today),
            RoutineLane("call", "Call", "Skipped", RowActions(onUnskip = {})),
            RoutineLane("gym", "Gym", "Due", due = true),
        )
        fun ids(filter: Block.Content.Habits, gymTiled: Boolean = true) =
            routineRows(filter, lanes, gymTiled).map { it.id }
        val due = Block.Content.Habits(dueOnly = true, count = 20)
        // Nothing done, skipped or not yet due.
        assertEquals(listOf("meal"), ids(due))
        assertEquals(listOf("meal", "gym"), ids(due, gymTiled = false))
        assertEquals(listOf("gym"), ids(due.copy(contains = "gym")))
        assertEquals(listOf("meal", "partner", "laundry", "call"), ids(due.copy(dueOnly = false)))
    }

    @Test
    fun widgetsDrawMoneyGymAndTheDaysList() {
        val moment = Moment(NOW, money = -160, gymDone = 3, gymTarget = 4,
            events = listOf(BoardEvent("Lunch", NOW.plusHours(3))),
            tasks = listOf(BoardTask("Form", start = NOW.plusHours(8))))
        val drawn = cards(Block(Block.Content.Agenda()), Block(Block.Content.Money), Block(Block.Content.Gym),
            moment = moment)
        assertEquals(listOf("agenda", "money", "gym"), drawn.map { it.kind })
        assertEquals(listOf("12:00 PM  Lunch", "5:00 PM  Form"), drawn[0].lines)
        assertEquals("3/4", drawn[2].headline)
        assertEquals(listOf("■■■□"), drawn[2].lines)
    }

    @Test
    fun widgetsShowNoCardForAFigureTheyDoNotHave() {
        val drawn = cards(Block(Block.Content.Money), Block(Block.Content.Gym), Block(Block.Content.ComingUp()),
            moment = Moment(NOW))
        assertTrue(drawn.isEmpty())
    }
}
