package com.lifeops.briefing.rules

import com.lifeops.briefing.Anchor
import com.lifeops.briefing.scheduling.EXAMPLE_JS_RULE
import com.lifeops.briefing.scheduling.HoursScript
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/** What rule scripts must be able to do, and the calendar library they get. */
class JavaScriptRulesTest {
    private val now = LocalDateTime.parse("2026-12-26T10:00:00") // a Saturday
    private val engine = RuleEngine(JavaScriptRuntime())
    private val routines = listOf(
        RuleRoutine("gym", "Gym", 4, 7, Anchor.WINDOW),
        RuleRoutine("meal", "Meal prep", 1, 6, Anchor.SINCE_LAST),
        RuleRoutine("laundry", "Laundry", 1, 7, Anchor.SINCE_LAST),
    )

    private fun done(id: String, daysAgo: Long) = RuleEvent(id, now.minusDays(daysAgo).toString())

    private fun run(
        script: String, vararg history: RuleEvent, facts: JSONObject = JSONObject(), state: JSONObject = JSONObject(),
        at: LocalDateTime = now,
    ) = runBlocking { engine.evaluate(RuleInput(at, routines, history.toList(), facts, state), script) }

    private fun RuleOutput.ok(): RuleOutput = also { assertNull(it.error, it.error) }
    private fun RuleOutput.of(id: String) = states.getValue(id)

    /** A rules script whose one nudge is what [body] returns. */
    private fun say(body: String, at: LocalDateTime = now) =
        run("function rules(input) { const say = () => { $body }; return { nudges: [{ key: 'k', text: String(say()) }] }; }", at = at)
            .ok().nudges.single().text

    @Test
    fun `the rest rule rests the gym after two days in a row only`() {
        val rested = run(EXAMPLE_JS_RULE, done("gym", 1), done("gym", 2)).ok().of("gym")
        assertFalse(rested.due)
        assertEquals("Rest day", rested.label)
        assertEquals(LocalDate.parse("2026-12-27"), rested.next)
        for (history in listOf(listOf(done("gym", 1)), listOf(done("gym", 0), done("gym", 1), done("gym", 2)))) {
            val out = run(EXAMPLE_JS_RULE, *history.toTypedArray()).ok().of("gym")
            assertNull(out.label)
        }
    }

    @Test
    fun `gym waits for every tagged chore`() {
        val chores = JSONObject().put(
            "constraints",
            JSONObject().put("meal", JSONObject().put("tags", JSONArray().put("chore")))
                .put("laundry", JSONObject().put("tags", JSONArray().put("chore"))),
        )
        val script = """function rules(input) {
            const late = input.routines.filter((r) => (input.facts.constraints[r.id]?.tags ?? []).includes("chore") && r.due);
            if (late.length) return { routines: { gym: { due: false, label: "Chores first" } } };
        }"""
        assertEquals("Chores first", run(script, done("meal", 1), facts = chores).ok().of("gym").label)
        assertTrue(run(script, done("meal", 1), done("laundry", 1), facts = chores).ok().of("gym").due)
    }

    @Test
    fun `nudges, notifications and tasks, and state that is kept`() {
        val script = """function rules(input) {
            const seen = (input.state.seen ?? 0) + 1;
            return {
              nudges: [{ key: "date", text: "Plan a date" }],
              actions: [
                { key: "n", type: "notify", args: { text: "Plan a date" } },
                { key: "t", type: "create_task", args: { title: "Book", minutes: 15, due: addDays(input.today, 2) } },
                { key: "s" + seen, type: "set_state", args: { seen } },
              ],
            };
        }"""
        val out = run(script, state = JSONObject().put("seen", 4)).ok()
        assertEquals(listOf("Plan a date"), out.nudges.map { it.text })
        assertEquals(listOf("notify", "create_task", "set_state"), out.actions.map { it.type })
        assertEquals("2026-12-28", out.actions[1].args.getString("due"))
        assertEquals(5, out.actions[2].args.getInt("seen"))
    }

    @Test
    fun `runaway scripts stop, and none reaches files or the network`() {
        for (script in listOf(
            "function rules(input) { while (true) {} }",
            "function rules(input) { const a = []; while (true) a.push('x'.repeat(100000)); }",
        )) {
            val out = run(script)
            assertTrue(script, out.error != null)
            assertTrue(out.of("gym").due)
        }
        assertEquals("none:", say("""return "none:" + ["require", "fetch", "XMLHttpRequest", "process", "Intl"]
            .filter((n) => typeof globalThis[n] !== "undefined").join();"""))
    }

    @Test
    fun `a script that runs out of time says so`() {
        val engine = RuleEngine(JavaScriptRuntime(timeoutMillis = 300))
        val out = runBlocking { engine.evaluate(RuleInput(now, routines, emptyList()), "function rules(input) { while (true) {} }") }
        assertEquals(TOOK_TOO_LONG, out.error)
    }

    @Test
    fun `a script that is not JavaScript is reported, and the built-in rules apply`() {
        for (lua in listOf("function gym.check()\n  gym.skip()\nend", "-- only a comment", "car.priority = 1")) {
            val out = run(lua)
            assertEquals(lua, NOT_JAVASCRIPT, out.error)
            assertTrue(out.of("gym").due)
        }
        assertTrue(isJavaScript(STARTER_SCRIPT))
        // A mistake in JavaScript keeps its own message.
        assertTrue(run("function rules(input) { nope(); }").error!!.contains("nope"))
    }

    @Test
    fun `calendar rules give local dates across daylight saving and year end`() {
        fun dates(rule: String, from: String, to: String) = say(
            """return rrulestr("$rule").between(new Date("$from"), new Date("$to"), true)
                .map((d) => d.toISOString().slice(0, 10)).join();""",
        )
        // US clocks change on March 14 and November 7, 2027; European ones on March 28.
        assertEquals(
            "2027-03-13,2027-03-14,2027-03-15",
            dates("DTSTART:20270101T000000Z\\nRRULE:FREQ=DAILY", "2027-03-13", "2027-03-15"),
        )
        assertEquals(
            "2027-11-06,2027-11-07,2027-11-08",
            dates("DTSTART:20270101T000000Z\\nRRULE:FREQ=DAILY", "2027-11-06", "2027-11-08"),
        )
        assertEquals("2027-03-28", dates("DTSTART:20270101T000000Z\\nRRULE:FREQ=MONTHLY;BYDAY=-1SU", "2027-03-01", "2027-03-31"))
        assertEquals(
            "2026-12-31,2027-01-01",
            dates("DTSTART:20261201T000000Z\\nRRULE:FREQ=DAILY", "2026-12-31", "2027-01-01"),
        )
        assertEquals(
            "2026-12-28,2027-01-11",
            dates("DTSTART:20261228T000000Z\\nRRULE:FREQ=WEEKLY;INTERVAL=2", "2026-12-01", "2027-01-20"),
        )
    }

    @Test
    fun `a script's dates read as written, whatever the device's zone`() {
        assertEquals("15 5 0 2027-01-15", say("""const d = new Date(2027, 0, 15);
            return [d.getDate(), d.getDay(), d.getTimezoneOffset(), d.toISOString().slice(0, 10)].join(" ");"""))
        assertEquals("23 2026-12-31", say("""const d = new Date("2026-12-31T23:30");
            return d.getHours() + " " + d.toISOString().slice(0, 10);"""))
        assertEquals("2026-12-26T10:00", say("return new Date().toISOString().slice(0, 16);"))
    }

    @Test
    fun `time zones are refused, not silently ignored`() {
        val script = """function rules(input) { new Date().toLocaleString("en", { timeZone: "Asia/Tokyo" }); }"""
        assertTrue(run(script).error!!.contains("Time zones are not supported"))
    }

    @Test
    fun `an hours script has no clock, and a rule without a start counts from a fixed day`() {
        val month = YearMonth.of(2027, 1)
        for (script in listOf("new Date();", "Date.now();")) {
            val none = HoursScript("function hours(day) { $script }").month(month)
            assertTrue(none.errors.values.first().contains("No clock here"))
        }
        val unstarted = HoursScript(
            """const rule = new RRule({ freq: RRule.WEEKLY, interval: 2 });
            function hours(day) { const d = new Date(day.date); if (rule.between(d, d, true).length) return ["01:00-02:00"]; }""",
        ).month(month)
        assertNull(unstarted.error)
        assertEquals(emptyMap<LocalDate, String>(), unstarted.errors)
        // 2000-01-01 was a Saturday, and January 9, 2027 is an even number of weeks after it.
        assertEquals(listOf(9, 23), unstarted.days.keys.map { it.dayOfMonth }.sorted())
    }
}
