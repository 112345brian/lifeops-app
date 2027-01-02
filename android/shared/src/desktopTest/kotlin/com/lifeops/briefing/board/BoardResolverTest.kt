package com.lifeops.briefing.board

import com.lifeops.briefing.rules.JavaScriptRuntime
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun at(text: String) = LocalDateTime.parse("2027-01-$text")

class BoardResolverTest {
    private val resolver = BoardResolver(JavaScriptRuntime())
    private val home = Place("Home", GeoPoint(40.0, -75.0))
    private val moment = Moment(
        at("04T07:30"),
        events = listOf(BoardEvent("Standup", at("04T09:00"), at("04T09:15")), BoardEvent("Dinner", at("04T19:00"))),
        tasks = listOf(BoardTask("Essay", due = at("03T23:00")), BoardTask("Lab", start = at("04T14:00"))),
        habits = listOf(BoardHabit("Gym", due = true, doneToday = false), BoardHabit("Read", due = false, doneToday = true)),
        weather = BoardWeather(41, 50, 33, "Light Rain"),
        location = home.point,
        places = listOf(home),
    )

    private fun view(moment: Moment, board: Board = exampleBoard(), fetched: Fetched = Fetched()) =
        // The "Next" card has its own tests, in BoardResolverNextTest.
        runBlocking { resolver.resolve(board, moment, fetched) }
            .let { it.copy(cards = it.cards.filterNot { card -> card.kind == "next" }) }

    @Test
    fun theMorningShowsTheWeather() {
        val view = view(moment)
        assertEquals(listOf("Morning"), view.scenes)
        assertEquals("41°F", view.cards.first().headline)
        assertEquals(listOf("Light Rain", "High 50° · Low 33°"), view.cards.first().lines)
    }

    @Test
    fun fivePmOnAWeekdayShowsTheWayHome() {
        val commute = exampleBoard().scenes[1].blocks.first().content as Block.Content.Commute
        val fetched = Fetched(commutes = mapOf(commuteKey(commute) to CommuteReading(24, 6, 16093)))
        val view = view(moment.copy(now = at("04T17:00")), fetched = fetched)
        assertEquals(listOf("Going home"), view.scenes)
        val card = view.cards.first()
        assertEquals("To Home", card.title)
        assertEquals("24 min", card.headline)
        assertEquals(listOf("6 min of traffic · 10.0 mi", "Arrive about 5:24 PM"), card.lines)
    }

    @Test
    fun theWeekendHasNoCommute() {
        assertEquals(listOf("The rest of the day"), view(moment.copy(now = at("09T17:30"))).scenes)
    }

    @Test
    fun conditionsReadWhatIsTrueNow() {
        fun holds(condition: Condition, m: Moment = moment) =
            view(m, Board("a", "a", listOf(Scene("yes", condition)))).scenes == listOf("yes")
        assertTrue(holds(Condition.Near("home")))
        assertTrue(!holds(Condition.Near("Home"), moment.copy(location = null)))
        assertTrue(!holds(Condition.Near("Home"), moment.copy(location = GeoPoint(41.0, -75.0))))
        assertTrue(holds(Condition.Tasks(TaskFilter.OVERDUE, 1)))
        assertTrue(!holds(Condition.Tasks(TaskFilter.TODAY, 2)))
        assertTrue(holds(Condition.Habit("gym", done = false)))
        assertTrue(holds(Condition.HabitsDue(1)))
        assertTrue(holds(Condition.Weather("rain", below = 45)))
        assertTrue(!holds(Condition.Weather("rain"), moment.copy(weather = null)))
        assertTrue(holds(Condition.Event(90, "stand")))
        assertTrue(!holds(Condition.Event(60, "stand")))
        assertTrue(holds(Condition.Not(Condition.Any(emptyList()))))
        assertTrue(holds(Condition.Script("function show(input) { return input.near.includes('Home') && eventsOn(input.today).length === 2 }")))
    }

    @Test
    fun aStackShowsEveryMatchingSceneAndABlockCanHideItself() {
        val board = Board("a", "a", stack = true, scenes = listOf(
            Scene("one", blocks = listOf(Block(Block.Content.Text("Hi {day}, {temp}")),
                Block(Block.Content.Weather, showIf = Condition.Weather("snow")))),
            Scene("off", blocks = listOf(Block(Block.Content.Weather)), enabled = false),
            Scene("two", blocks = listOf(Block(Block.Content.Habits()))),
        ))
        val view = view(moment, board)
        assertEquals(listOf("one", "two"), view.scenes)
        assertEquals(listOf("Hi Monday, 41°"), view.cards[0].lines)
        assertEquals(listOf("○ Gym"), view.cards[1].lines)
    }

    @Test
    fun aScriptWritesItsOwnBlockAndABrokenOneIsNamed() {
        fun cards(code: String) = view(moment, Board("a", "a", listOf(Scene("s", blocks = listOf(Block(Block.Content.Script(code)))))))
        assertEquals(listOf(Card("script", "Open", "2", listOf("Essay", "Lab"))), cards(
            "function show(input) { return { title: 'Open', headline: String(input.tasks.length), lines: input.tasks.map(t => t.title) } }").cards)
        assertEquals(emptyList<Card>(), cards("function show(input) { }").cards)
        assertEquals(listOf("a", "b"), cards("function show() { return ['a', 'b'] }").cards.single().lines)
        assertTrue(cards("function show( {").errors.single().startsWith("Script"))
        assertTrue(cards("const x = 1;").errors.isNotEmpty())
        assertTrue(cards("function show() { while (true) {} }").errors.isNotEmpty())
    }

    @Test
    fun whatTheServerPushedShowsAndCanPickTheScene() {
        val board = Board("a", "a", listOf(
            Scene("Alert", Condition.Pushed("door"), listOf(Block(Block.Content.Pushed("door")))),
            Scene("Normal", blocks = listOf(Block(Block.Content.Pushed()))),
        ))
        assertEquals(listOf("Normal"), view(moment, board).scenes)
        assertEquals(emptyList<Card>(), view(moment, board).cards)
        val pushed = moment.copy(pushed = mapOf("door" to PushedCard("Door", "Open", listOf("since 7:20"))))
        val shown = view(pushed, board)
        assertEquals(listOf("Alert"), shown.scenes)
        assertEquals(listOf(Card("pushed", "Door", "Open", listOf("since 7:20"))), shown.cards)
        val script = Board("a", "a", listOf(Scene("s", Condition.Script("function show(input) { return input.pushed.door.headline === 'Open' }"))))
        assertEquals(listOf("s"), view(pushed, script).scenes)
    }

    @Test
    fun aMissingReadingSaysSo() {
        val view = view(moment.copy(now = at("04T17:00"), weather = null))
        assertEquals(listOf("Waiting for a travel time"), view.cards[0].lines)
        assertTrue(view.cards[1].lines.single().startsWith("No weather yet"))
    }
}
