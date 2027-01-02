package com.lifeops.briefing.board

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTextTest {
    private fun read(text: String) = ScheduleText.parse(text, "b")
    private fun at(hour: Int, minute: Int = 0) = LocalTime.of(hour, minute)
    private fun block(line: String) = read("always\n  $line").scenes[0].blocks[0]
    private fun condition(header: String) = read(header).scenes[0].condition
    private val weekdays = Condition.Days(DayOfWeek.entries.filter { it < DayOfWeek.SATURDAY }.toSet())

    @Test
    fun hoursSayWhatToShow() {
        val board = read(
            """
            name: My day
            # the commute
            "Going home" weekdays 17:00-19:00
              commute Home
              weather

            otherwise
              calendar 12h
              tasks today 3
            """.trimIndent(),
        )
        assertEquals("My day", board.name)
        assertEquals("b", board.id)
        assertEquals("Going home", board.scenes[0].name)
        assertEquals(Condition.All(listOf(weekdays, Condition.Time(at(17), at(19)))), board.scenes[0].condition)
        assertEquals(listOf(Block(Block.Content.Commute(to = "Home")), Block(Block.Content.Weather)),
            board.scenes[0].blocks)
        assertNull(board.scenes[1].condition)
        assertEquals(listOf(Block(Block.Content.Calendar(hours = 12)),
            Block(Block.Content.Tasks(TaskFilter.TODAY, 3))), board.scenes[1].blocks)
    }

    @Test
    fun aSceneWithoutANameIsCalledByItsHours() {
        assertEquals("weekdays 5-11", read("weekdays 5-11").scenes[0].name)
    }

    @Test
    fun timesDaysAndDates() {
        assertEquals(Condition.Time(at(5), at(11)), condition("5-11"))
        assertEquals(Condition.Time(at(17, 30), at(19)), condition("5:30pm-7pm"))
        assertEquals(Condition.Time(at(0), at(12)), condition("12am-12pm"))
        assertEquals(Condition.Time(at(22), at(0)), condition("22-24"))
        assertEquals(weekdays, condition("mon-fri"))
        assertEquals(Condition.Days(setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY)),
            condition("fri-Monday"))
        assertEquals(Condition.Days(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)), condition("weekends"))
        assertEquals(Condition.Days(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY)), condition("mon,wed"))
        assertEquals(Condition.Dates(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 9)),
            condition("2027-01-01..2027-01-09"))
    }

    @Test
    fun severalStretchesAndExceptions() {
        assertEquals(Condition.Any(listOf(Condition.Time(at(9), at(12)), Condition.Time(at(13), at(17)))),
            condition("9-12 13-17"))
        assertEquals(Condition.All(listOf(weekdays, Condition.Not(Condition.Days(setOf(DayOfWeek.FRIDAY))))),
            condition("weekdays except fri"))
        val board = read("9-12 13-17 weekdays except 2027-01-18")
        assertEquals(board, read(ScheduleText.format(board)).copy())
        assertEquals(Block(Block.Content.Habits(contains = "gym")), block("habits matching gym"))
    }

    @Test
    fun everyKindOfBlock() {
        assertEquals(Block(Block.Content.Commute("Work", "Mom's house", TravelMode.TRANSIT, 20)),
            block("commute Work to Mom's house by transit 20min"))
        assertEquals(Block(Block.Content.Calendar(48, 5)), block("calendar 48h 5"))
        assertEquals(Block(Block.Content.Tasks(TaskFilter.OVERDUE, 2, "lab report")),
            block("tasks overdue 2 matching lab report"))
        assertEquals(Block(Block.Content.Habits(dueOnly = false, count = 4)), block("habits all 4"))
        assertEquals(Block(Block.Content.News(listOf("https://example.com/a"), 2)),
            block("news 2 https://example.com/a"))
        assertEquals(Block(Block.Content.Text("It is {time}"), "Now"), block("""text It is {time} as "Now""""))
        assertEquals(Block(Block.Content.Pushed("door")), block("server door"))
    }

    @Test
    fun aHandWrittenMistakeNamesItsLine() {
        fun why(text: String) = runCatching { read(text) }.exceptionOrNull().let {
            assertTrue("$text gave $it", it is IllegalArgumentException)
            it!!.message!!
        }
        assertTrue(why("always\n  stocks").startsWith("Line 2"))
        assertTrue(why("always\n  stocks").contains("stocks"))
        assertTrue(why("  weather").startsWith("Line 1"))
        assertTrue(why("someday").contains("someday"))
        assertTrue(why("25-26").contains("25"))
        assertTrue(why("5-7pm").contains("both"))
        assertTrue(why("13pm-2pm").contains("13"))
        assertTrue(why("except 9-12").contains("left out"))
        assertTrue(why("show: every match\notherwise").startsWith("Line 2"))
        assertTrue(why("2027-02-30").contains("2027-02-30"))
        assertTrue(why("\"open name").startsWith("Line 1"))
        assertTrue(why("always if {nonsense").startsWith("Line 1"))
        assertTrue(why("always\n  commute").startsWith("Line 2"))
        assertTrue(why("always\n  calendar soon").contains("soon"))
        assertTrue(why("always\n  news 3").startsWith("Line 2"))
        assertTrue(why("always\n  tasks 99999999999999999999").startsWith("Line 2"))
        assertTrue(why("show: sometimes").contains("sometimes"))
    }

    @Test
    fun anEmptyTextIsABoardWithNoScenes() {
        val board = ScheduleText.parse(" \n\n", "b", "Kept")
        assertEquals(emptyList<Scene>(), board.scenes)
        assertEquals("Kept", board.name)
    }

    @Test
    fun theExampleBoardIsWrittenWithoutJson() {
        val board = exampleBoard()
        val text = ScheduleText.format(board)
        assertTrue(text, '{' !in text)
        assertEquals(board, ScheduleText.parse(text, board.id))
    }

    /** What has no words is kept as JSON, so editing as text never loses anything. */
    @Test
    fun anyBoardSurvivesTheTripThroughText() {
        val hard = Condition.Any(listOf(Condition.Near("Home"),
            Condition.Not(Condition.Script("function show(input) {\n  return 1\n}"))))
        val conditions = listOf(null, hard, Condition.All(emptyList()), Condition.Days(emptySet()),
            Condition.All(listOf(weekdays)), Condition.All(listOf(Condition.All(listOf(weekdays, weekdays)), weekdays)),
            Condition.All(listOf(Condition.Time(at(9), at(12)), Condition.Time(at(13), at(17)))),
            Condition.Days(DayOfWeek.entries.toSet()))
        val blocks = listOf(
            Block(Block.Content.Weather, showIf = hard),
            Block(Block.Content.Commute("A to B", "C by car", TravelMode.BIKE)),
            Block(Block.Content.Commute(to = " Home ")),
            Block(Block.Content.Tasks(contains = "x as \"y\"")),
            Block(Block.Content.Tasks(contains = "  ")),
            Block(Block.Content.Text("two\nlines")),
            Block(Block.Content.Text("ends as \"quoted\"")),
            Block(Block.Content.Text("")),
            Block(Block.Content.News(listOf("https://example.com/a b"))),
            Block(Block.Content.News(emptyList())),
            Block(Block.Content.Pushed("two words")),
            Block(Block.Content.Script("function show(input) { return 'x' }")),
            Block(Block.Content.Habits(), "Heading \"quoted\"\nand more"),
        )
        val board = Board("b", " odd \"name\"\n", conditions.mapIndexed { i, condition ->
            Scene(" \"scene\" if {$i}", condition, blocks, enabled = i % 2 == 0)
        }, stack = true)
        assertEquals(board, ScheduleText.parse(ScheduleText.format(board), "b"))
    }

    @Test
    fun aConditionMayBeWrittenAsJson() {
        assertEquals(Condition.All(listOf(Condition.Time(at(5), at(9)), Condition.Near("Home"))),
            condition("""5-9 if {"type":"near","place":"Home"}"""))
        assertEquals(Block.fromJson(JSONObject("""{"type":"weather"}""")), block("""{"type":"weather"}"""))
    }
}
