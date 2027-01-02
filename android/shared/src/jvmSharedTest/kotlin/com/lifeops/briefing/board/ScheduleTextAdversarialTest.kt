package com.lifeops.briefing.board

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-written input that [ScheduleText] misreads, refuses or chokes on. */
class ScheduleTextAdversarialTest {
    private fun read(text: String) = ScheduleText.parse(text, "b")
    private fun at(hour: Int, minute: Int = 0) = LocalTime.of(hour, minute)
    private fun block(line: String) = read("always\n  $line").scenes[0].blocks[0]
    private fun condition(header: String) = read(header).scenes[0].condition
    private val mwf = Condition.Days(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY))
    private val weekdays = Condition.Days(DayOfWeek.entries.filter { it < DayOfWeek.SATURDAY }.toSet())

    /** A line may be refused (with its number) but, if taken, must mean [meant]. */
    private fun <T> meansOrIsRefused(meant: T, input: String, line: Int, value: () -> T) {
        val result = runCatching(value)
        val error = result.exceptionOrNull()
        if (error == null) {
            assertEquals(input, meant, result.getOrNull())
        } else {
            assertTrue("$input gave $error", error is IllegalArgumentException)
            assertTrue("$input gave ${error.message}", error.message.orEmpty().startsWith("Line $line:"))
        }
    }

    private fun blockMeans(meant: Block, written: String) =
        meansOrIsRefused(meant, written, 2) { block(written) }

    private fun refused(text: String, line: Int) {
        val result = runCatching { read(text) }
        val error = result.exceptionOrNull()
        assertTrue("$text was read as ${result.getOrNull()?.scenes}", error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().startsWith("Line $line:"))
    }

    // --- silently misread ---

    @Test
    fun aHeadingAfterAJsonBlockIsNotDropped() {
        blockMeans(Block(Block.Content.Weather, "Now"), "{\"type\":\"weather\"} as \"Now\"")
    }

    @Test
    fun wordsAfterAJsonConditionAreNotDropped() {
        val header = "always if {\"type\":\"near\",\"place\":\"Home\"} 5-9"
        meansOrIsRefused<Condition?>(
            Condition.All(listOf(Condition.Time(at(5), at(9)), Condition.Near("Home"))), header, 1,
        ) { condition(header) }
    }

    @Test
    fun textAfterAQuotedBoardNameIsNotDropped() {
        meansOrIsRefused("\"My\" day", "name: \"My\" day", 1) { read("name: \"My\" day").name }
    }

    @Test
    fun daysSeparatedBySpacesDoNotMakeASceneThatNeverShows() {
        meansOrIsRefused<Condition?>(mwf, "mon wed fri", 1) { condition("mon wed fri") }
    }

    @Test
    fun twoDatesDoNotMakeASceneThatNeverShows() {
        refused("2027-01-01 2027-01-05", 1)
    }

    @Test
    fun aDateRangeWrittenBackwardsIsRefused() {
        refused("2027-01-09..2027-01-01", 1)
    }

    @Test
    fun minutesSpelledOtherWaysAreNotPartOfThePlace() {
        val meant = Block(Block.Content.Commute(to = "Home", minutes = 25))
        listOf("commute Home 25 mins", "commute Home 25m", "commute Home 25 minutes", "commute Home 25MIN")
            .forEach { blockMeans(meant, it) }
    }

    @Test
    fun minutesBeforeTheModeAreNotPartOfThePlace() {
        blockMeans(Block(Block.Content.Commute(to = "Home", mode = TravelMode.TRANSIT, minutes = 20)),
            "commute Home 20min by transit")
    }

    @Test
    fun anUnknownTravelModeIsNotPartOfThePlace() {
        listOf("commute Home by bus", "commute Home by train", "commute Home by bicycle")
            .forEach { refused("always\n  $it", 2) }
    }

    @Test
    fun aModeOrTimeWithNoPlaceIsRefused() {
        listOf("commute by bike", "commute 20min").forEach { refused("always\n  $it", 2) }
    }

    @Test
    fun fromIsNotPartOfThePlace() {
        blockMeans(Block(Block.Content.Commute("Work", "Home")), "commute from Work to Home")
    }

    @Test
    fun aHeadingInPhoneQuotesIsAHeading() {
        blockMeans(Block(Block.Content.Text("Hi"), "Now"), "text Hi as \u201cNow\u201d")
    }

    @Test
    fun anUnquotedHeadingIsNotPartOfThePlace() {
        // Judgement call: a place could contain " as ".
        blockMeans(Block(Block.Content.Commute(to = "Home"), "Trip"), "commute Home as Trip")
    }

    @Test
    fun commasBetweenFeedsAreNotPartOfTheAddress() {
        blockMeans(Block(Block.Content.News(listOf("https://example.com/a", "https://example.com/b"), 3)),
            "news https://example.com/a, https://example.com/b")
    }

    @Test
    fun aCountAfterTheFeedIsNotAFeed() {
        blockMeans(Block(Block.Content.News(listOf("https://example.com/a"), 5)), "news https://example.com/a 5")
    }

    @Test
    fun quotesAroundMatchingWordsAreNotSearchedFor() {
        // Judgement call: every other quoted thing in the format is unquoted.
        blockMeans(Block(Block.Content.Tasks(contains = "lab report")), "tasks matching \"lab report\"")
    }

    // --- errors other than a numbered IllegalArgumentException ---

    @Test
    fun aLongHeadingDoesNotOverflowTheStack() {
        val title = "a".repeat(20_000)
        meansOrIsRefused(title, "a 20000 character heading", 2) { block("weather as \"$title\"").title }
    }

    // --- time ---

    @Test(timeout = 5_000)
    fun aLongRunOfSpacesIsReadQuickly() {
        runCatching { block("text a" + " ".repeat(50_000) + "b") }
    }

    // --- natural writing that is refused ---

    @Test
    fun spacesAfterCommasInDays() {
        assertEquals(mwf, condition("mon, wed, fri"))
    }

    @Test
    fun spacesAroundTheDashInHours() {
        assertEquals(Condition.Time(at(17), at(19)), condition("5pm - 7pm"))
    }

    @Test
    fun spacesAroundTheDashInDays() {
        assertEquals(weekdays, condition("mon - fri"))
    }

    @Test
    fun theDashAPhoneTypes() {
        assertEquals(Condition.Time(at(17), at(19)), condition("17:00\u201319:00"))
    }

    @Test
    fun aCapitalLetterFromThePhoneKeyboard() {
        assertEquals(Block(Block.Content.Weather), block("Weather"))
        assertEquals(Block(Block.Content.Commute(to = "Home")), block("Commute Home"))
    }

    @Test
    fun aTabAfterTheKeyword() {
        assertEquals(Block(Block.Content.Commute(to = "Home")), block("commute\tHome"))
    }

    @Test
    fun aSceneNameInPhoneQuotes() {
        assertEquals("Morning", read("\u201cMorning\u201d 5-11").scenes[0].name)
    }

    @Test
    fun aByteOrderMarkFromAPastedFile() {
        assertEquals("Mine", read("\uFEFFname: Mine").name)
    }

    // --- random boards through format then parse ---

    private val pieces = listOf(
        "a", "Home", " ", "  ", "\t", "\n", "\r", "\"", "\\", "'", " as ", " to ", " by ", "car", "20min",
        " matching ", "if {", "{", "}", "#", "off", "always", "name:", "show:", "5-9", "mon", ",", "..",
        "</", "\u0000", "\u000c", "\u001f", "\u00a0", "\u2028", "\u3000", "\u00e9", "\uD83D\uDE00", "\uD800",
    )

    private fun Random.string() = (0 until nextInt(6)).joinToString("") { pieces.random(this) }
    private fun Random.time() = at(nextInt(24), nextInt(60))
    private fun Random.date() = LocalDate.of(2000, 1, 1).plusDays(nextInt(40_000).toLong())
    private fun Random.days() = DayOfWeek.entries.filter { nextBoolean() }.toSet()

    private fun Random.condition(depth: Int): Condition = when (nextInt(if (depth > 2) 8 else 11)) {
        0 -> Condition.Time(time(), time())
        1 -> Condition.Days(days())
        2 -> Condition.Dates(date(), date())
        3 -> Condition.Near(string())
        4 -> Condition.Event(nextInt(100), string())
        5 -> Condition.Weather(string(), if (nextBoolean()) nextInt(100) else null, null)
        6 -> Condition.Pushed(string())
        7 -> Condition.Script(string())
        8 -> Condition.All(List(nextInt(4)) { condition(depth + 1) })
        9 -> Condition.Any(List(nextInt(3)) { condition(depth + 1) })
        else -> Condition.Not(condition(depth + 1))
    }

    private fun Random.content(): Block.Content = when (nextInt(9)) {
        0 -> Block.Content.Weather
        1 -> Block.Content.Commute(
            if (nextBoolean()) HERE else "x" + string(), string(), TravelMode.entries.random(this), nextInt(100_000),
        )
        2 -> Block.Content.Calendar(1 + nextInt(336), 1 + nextInt(20))
        3 -> Block.Content.Tasks(TaskFilter.entries.random(this), 1 + nextInt(20), string())
        4 -> Block.Content.Habits(nextBoolean(), 1 + nextInt(20))
        5 -> Block.Content.News(List(nextInt(3)) { "u" + string() }, 1 + nextInt(20))
        6 -> Block.Content.Text(string())
        7 -> Block.Content.Pushed(string())
        else -> Block.Content.Script(string())
    }

    @Test
    fun randomBoardsSurviveTheTripThroughText() {
        repeat(3_000) { seed ->
            val random = Random(seed)
            val board = Board(
                "b",
                random.string(),
                List(random.nextInt(4)) {
                    Scene(
                        random.string(),
                        if (random.nextInt(4) == 0) null else random.condition(0),
                        List(random.nextInt(4)) {
                            Block(random.content(), if (random.nextBoolean()) "" else random.string())
                        },
                        random.nextBoolean(),
                    )
                },
                random.nextBoolean(),
            )
            val text = ScheduleText.format(board)
            assertEquals("seed $seed:\n$text", board, ScheduleText.parse(text, "b"))
        }
    }
}
