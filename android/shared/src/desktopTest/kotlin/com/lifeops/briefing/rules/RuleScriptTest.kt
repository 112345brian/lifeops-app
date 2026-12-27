package com.lifeops.briefing.rules

import com.lifeops.briefing.Anchor
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** One script per kind of routine behaviour the app has, plus how a bad script is contained. */
class RuleScriptTest {
    private val now = LocalDateTime.parse("2026-12-26T10:00:00") // a Saturday
    private val engine = RuleEngine(RoutineScripts(javaScript = JavaScriptRuntime(timeoutMillis = 500)))
    private val routines = listOf(
        RuleRoutine("gym", "Gym", 4, 7, Anchor.WINDOW),
        RuleRoutine("bathroom", "Clean bathroom", 1, 14, Anchor.SINCE_LAST),
        RuleRoutine("laundry", "Laundry", 1, 7, Anchor.SINCE_LAST),
        RuleRoutine("partner", "Partner", 1, 7, Anchor.SINCE_LAST),
    )

    private fun done(id: String, daysAgo: Long) = RuleEvent(id, now.minusDays(daysAgo).toString())

    private fun run(script: String?, vararg history: RuleEvent, facts: JSONObject = JSONObject()) =
        runBlocking { engine.evaluate(RuleInput(now, routines, history.toList(), facts), script) }

    private fun RuleOutput.ok(): RuleOutput = also { assertNull(it.error, it.error) }

    @Test
    fun `without a script the built-in cadences and skips apply`() {
        val out = run(null, done("bathroom", 3), RuleEvent("laundry", now.toString(), skipped = true)).ok()
        assertEquals(RuleState(due = false, skipped = false, next = LocalDate.parse("2027-01-06")), out.states["bathroom"])
        assertTrue(out.states.getValue("laundry").skipped)
        assertTrue(out.states.getValue("gym").due)
    }

    @Test
    fun `one routine can wait on another`() {
        val script = """
            function rules(input) {
              const next = addDays(lastDone("bathroom"), 14);
              const tomorrow = addDays(input.today, 1);
              const wait = doneToday("laundry") && next < tomorrow;
              return { routines: { bathroom: { due: !doneToday("laundry") && next <= input.today,
                                               next: wait ? tomorrow : next } } };
            }"""
        val waiting = run(script, done("bathroom", 20), done("laundry", 0)).ok().states.getValue("bathroom")
        assertFalse(waiting.due)
        assertEquals(LocalDate.parse("2026-12-27"), waiting.next)
        assertTrue(run(script, done("bathroom", 20)).ok().states.getValue("bathroom").due)
    }

    @Test
    fun `gym rest days, blocked days and calendar events`() {
        val script = """
            function rules(input) {
              const blocked = new Set(input.facts.blockedDays);
              const rest = (day) => doneDays("gym").includes(addDays(day, -1)) && doneDays("gym").includes(addDays(day, -2));
              let day = input.today;
              while (blocked.has(day) || rest(day) || input.facts.events.some(e => e.date === day && e.evening)) day = addDays(day, 1);
              const short = 4 - countSince("gym", 7);
              return { routines: { gym: { next: day, due: short > 0 && day === input.today,
                                          label: countSince("gym", 7) + " of 4" } },
                       actions: short > 0 ? [{ key: "gym:" + day, type: "create_task", args: { title: "Gym", date: day } }] : [] };
            }"""
        val facts = JSONObject().put("blockedDays", JSONArray(listOf("2026-12-27")))
            .put("events", JSONArray().put(JSONObject().put("date", "2026-12-28").put("evening", true)))
        val out = run(script, done("gym", 1), done("gym", 2), facts = facts).ok()
        assertEquals(LocalDate.parse("2026-12-29"), out.states.getValue("gym").next)
        assertEquals("2 of 4", out.states.getValue("gym").label)
        assertEquals("gym:2026-12-29", out.actions.single().key)
    }

    @Test
    fun `a completed chore asks for its next task once`() {
        val script = """
            function rules(input) {
              const actions = [];
              for (const t of input.facts.completed) {
                const every = /\[cycle:(\d+)d\]/.exec(t.title);
                if (every) actions.push({ key: "cycle:" + t.id, type: "create_task",
                  args: { title: t.title, due: addDays(t.completedOn, Number(every[1])) } });
              }
              return { actions: [...actions, ...actions] };
            }"""
        val task = JSONObject().put("id", "7").put("title", "Sheets [cycle:10d]").put("completedOn", "2026-12-25")
        val out = run(script, facts = JSONObject().put("completed", JSONArray().put(task))).ok()
        assertEquals("2027-01-04", out.actions.single().args.getString("due"))
    }

    @Test
    fun `nudges can weigh several routines, money and the day`() {
        val script = """
            function rules(input) {
              const nudges = [];
              const quiet = daysSince("partner");
              if (quiet !== null && quiet >= 7 && input.facts.money >= 0)
                nudges.push({ key: "social:partner", text: "Plan something: " + quiet + " days" });
              if (new Date(input.today).getUTCDay() === 6 && countSince("gym", 7) < 3)
                nudges.push({ key: "week", text: "Light week" });
              return { nudges };
            }"""
        val out = run(script, done("partner", 9), facts = JSONObject().put("money", 50)).ok()
        assertEquals(listOf("social:partner", "week"), out.nudges.map { it.key })
        assertEquals("Plan something: 9 days", out.nudges.first().text)
    }

    @Test
    fun `a broken, endless or greedy script falls back to the built-in rules`() {
        for (script in listOf(
            "function rules( {",
            "const nothing = 1;",
            "function rules() { while (true) {} }",
            "function rules() { const a = []; while (true) a.push('x'.repeat(100000)); }",
            "function rules() { return { routines: { gym: { next: 'soon' } } }; }",
        )) {
            val out = run(script)
            assertNotNull(script, out.error)
            assertTrue(out.states.getValue("gym").due)
            assertTrue(out.actions.isEmpty())
        }
    }

    @Test
    fun `scripts reach nothing outside their input, and unknown actions are dropped`() {
        val out = run(
            """function rules() {
                 const reach = [typeof require, typeof process, typeof fetch, typeof java].join();
                 return { nudges: [{ key: "reach", text: reach }],
                          actions: [{ key: "a", type: "move_money" }, { type: "notify" }] };
               }""",
        ).ok()
        assertEquals("undefined,undefined,undefined,undefined", out.nudges.single().text)
        assertTrue(out.actions.isEmpty())
    }

    @Test
    fun `a script reads stored state, blocked days and events`() {
        val script = """
            function rules(input) {
              const busy = isBlocked(input.today) || eventsOn(input.today).length > 0;
              return { nudges: [{ key: "k", text: input.state.seen + " " + busy }] };
            }"""
        val facts = JSONObject().put("blockedDays", JSONArray().put("2026-12-26"))
        val out = runBlocking {
            engine.evaluate(RuleInput(now, routines, emptyList(), facts, JSONObject().put("seen", "yes")), script)
        }.ok()
        assertEquals("yes true", out.nudges.single().text)
    }

    @Test
    fun `the starter script runs, and only rests the gym`() {
        val plain = run(STARTER_SCRIPT).ok()
        assertEquals(run(null).states, plain.states)
        assertTrue(plain.actions.isEmpty())
        assertTrue(plain.nudges.isEmpty())
        val tired = run(STARTER_SCRIPT, done("gym", 1), done("gym", 2)).ok().states.getValue("gym")
        assertFalse(tired.due)
        assertEquals("Rest day", tired.label)
    }
}
