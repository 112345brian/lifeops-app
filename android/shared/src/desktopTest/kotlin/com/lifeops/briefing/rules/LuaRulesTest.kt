package com.lifeops.briefing.rules

import com.lifeops.briefing.Anchor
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

class LuaRulesTest {
    private val now = LocalDateTime.parse("2026-12-26T10:00:00") // a Saturday
    private val engine = RuleEngine(RoutineScripts(LuaRuntime(maxInstructions = 200_000)))
    private val routines = listOf(
        RuleRoutine("gym", "Gym", 4, 7, Anchor.WINDOW),
        RuleRoutine("meal", "Meal prep", 1, 6, Anchor.SINCE_LAST),
        RuleRoutine("laundry", "Laundry", 1, 7, Anchor.SINCE_LAST),
        RuleRoutine("partner", "Partner", 1, 7, Anchor.SINCE_LAST),
    )
    private val tags = JSONObject().put(
        "constraints",
        JSONObject()
            .put("meal", JSONObject().put("tags", JSONArray().put("chore")))
            .put("laundry", JSONObject().put("tags", JSONArray().put("chore"))),
    )

    private fun done(id: String, daysAgo: Long) = RuleEvent(id, now.minusDays(daysAgo).toString())

    private fun run(
        script: String,
        vararg history: RuleEvent,
        facts: JSONObject = tags,
        state: JSONObject = JSONObject(),
    ) = runBlocking { engine.evaluate(RuleInput(now, routines, history.toList(), facts, state), script) }

    private fun RuleOutput.ok(): RuleOutput = also { assertNull(it.error, it.error) }
    private fun RuleOutput.of(id: String) = states.getValue(id)

    private val gymWaitsForChores = """
        function gym.check()
          local late = 0
          for _, chore in ipairs(tagged("chore")) do
            if chore.due then late = late + 1 end
          end
          if late > 0 then gym.skip("Chores first") end
        end
    """

    @Test
    fun `gym waits for every tagged chore`() {
        val waiting = run(gymWaitsForChores, done("meal", 1)).ok().of("gym")
        assertFalse(waiting.due)
        assertEquals("Chores first", waiting.label)
        assertTrue(run(gymWaitsForChores, done("meal", 1), done("laundry", 1)).ok().of("gym").due)
    }

    @Test
    fun `reading a routine gives the answer of its own check, wherever it is written`() {
        val script = gymWaitsForChores + """
            function laundry.check() laundry.due = false end
            function meal_prep.check() meal_prep.due = false end
        """
        assertTrue(run(script).ok().of("gym").due)
    }

    @Test
    fun `what another routine sets wins over the routine's own check`() {
        val script = """
            function laundry.check() laundry.due = false end
            function gym.check()
              if gym.count_since(laundry) >= 2 then laundry.due = true end
            end
        """
        val out = run(script, done("laundry", 5), done("gym", 3), done("gym", 1)).ok()
        assertTrue(out.of("laundry").due)
        assertFalse(run(script, done("laundry", 2), done("gym", 3), done("gym", 1)).ok().of("laundry").due)
    }

    @Test
    fun `routines waiting on each other are an error, not a hang`() {
        val out = run(
            """
            function gym.check() if laundry.due then gym.due = false end end
            function laundry.check() if gym.due then laundry.due = false end end
            """,
        )
        assertTrue(out.error, out.error!!.contains("wait for each other"))
    }

    @Test
    fun `streaks, counts, free days, weekdays and dates`() {
        val script = """
            function gym.check()
              gym.label = gym.count .. " of " .. gym.target .. ", " .. gym.streak .. " in a row, "
                .. gym.free_days .. " free, " .. weekday()
              gym.next = add_days(today, days_between("2026-12-26", "2026-12-28"))
            end
        """
        val facts = JSONObject().put("blockedDays", JSONArray().put("2026-12-27"))
        val gym = run(script, done("gym", 1), done("gym", 2), done("gym", 9), facts = facts).ok().of("gym")
        assertEquals("2 of 4, 2 in a row, 6 free, Sat", gym.label)
        assertEquals(LocalDate.parse("2026-12-28"), gym.next)
    }

    @Test
    fun `nudges, notifications and tasks are asked for once a day`() {
        val script = """
            function partner.check()
              if partner.days >= 7 and money and money > 0 then
                nudge("Plan a date")
                notify("Plan a date")
                add_task("Book a table", { minutes = 15, due = add_days(today, 2) })
              end
            end
        """
        val facts = JSONObject().put("money", 50)
        val out = run(script, done("partner", 9), facts = facts).ok()
        assertEquals(listOf("Plan a date"), out.nudges.map { it.text })
        assertEquals(listOf("notify", "create_task"), out.actions.map { it.type })
        assertEquals("2026-12-28", out.actions.last().args.getString("due"))
        assertEquals(15, out.actions.last().args.getInt("minutes"))
        assertTrue(run(script, done("partner", 9), facts = JSONObject()).ok().actions.isEmpty())
    }

    @Test
    fun `done runs once for each new completion and remembers what it saved`() {
        val script = """
            function gym.done() gym.sessions = (gym.sessions or 0) + 1 end
            function gym.check() gym.label = "sessions " .. (gym.sessions or 0) end
        """
        // The first run only notes where history stands.
        val first = run(script, done("gym", 3)).ok()
        assertEquals("sessions 0", first.of("gym").label)
        val stored = first.actions.single().args
        assertEquals("set_state", first.actions.single().type)

        val second = run(script, done("gym", 3), done("gym", 1), done("gym", 0), state = stored).ok()
        assertEquals("sessions 2", second.of("gym").label)
        val after = second.actions.single().args

        val third = run(script, done("gym", 3), done("gym", 1), done("gym", 0), state = after).ok()
        assertEquals("sessions 2", third.of("gym").label)
        assertTrue(third.actions.isEmpty())
    }

    @Test
    fun `a routine with no history runs done on its first completion`() {
        val script = "function laundry.done() add_task(\"Fold\") end"
        val stored = run(script).ok().actions.single().args
        val out = run(script, done("laundry", 0), state = stored).ok()
        assertEquals(listOf("set_state", "create_task"), out.actions.map { it.type })
    }

    @Test
    fun `mistakes name the line`() {
        assertTrue(run("function gym.check(\nend").error!!, run("function gym.check(\nend").error!!.startsWith("Line 2"))
        val typo = run("-- gym waits\nfunction laundy.check() end").error!!
        assertTrue(typo, typo.startsWith("Line 2") && "Did you mean laundry?" in typo)
        val set = run("function gym.check()\n  gym.count = 3\nend").error!!
        assertTrue(set, set.startsWith("Line 2") && "cannot be set" in set)
        val kind = run("function gym.check()\n  gym.due = 1\nend").error!!
        assertTrue(kind, "true or false" in kind)
        val twice = run("function gym.check() end\nfunction gym.check() end").error!!
        assertTrue(twice, twice.startsWith("Line 2") && "written twice" in twice)
    }

    @Test
    fun `runaway and greedy scripts stop, and the built-in rules apply`() {
        for (script in listOf(
            "while true do end",
            "function gym.check() while true do end end",
            "local function f() return f() + 1 end\nfunction gym.check() f() end",
            "local s = string.rep('x', 1000000000)",
            "local t = {} function gym.check() t.t = t; gym.bad = t end",
        )) {
            val out = run(script)
            assertTrue(script, out.error != null)
            assertTrue(out.of("gym").due)
            assertTrue(out.actions.isEmpty())
        }
    }

    @Test
    fun `scripts cannot reach files, code loading or Java`() {
        val out = run(
            """
            local reach = {}
            for _, name in ipairs({ "io", "os", "luajava", "require", "load", "dofile", "package", "debug", "pcall" }) do
              if rawget(_G, name) ~= nil then reach[#reach + 1] = name end
            end
            nudge("reach:" .. table.concat(reach, ","))
            """,
        ).ok()
        assertEquals("reach:", out.nudges.single().text)
    }

    @Test
    fun `older JavaScript rules still run as JavaScript`() {
        assertTrue(isJavaScript("// hi\nfunction rules(input) {\n  return {};\n}"))
        assertFalse(isJavaScript(STARTER_SCRIPT))
        assertFalse(isJavaScript("function gym.check() nudge(\"a => b\") end"))
        val out = run("function rules(input) { return { nudges: [{ key: 'j', text: 'js' }] }; }").ok()
        assertEquals("js", out.nudges.single().text)
    }

    @Test
    fun `the starter script runs with its examples switched on`() {
        // Below the header notes, a commented line is an example.
        val all = STARTER_SCRIPT.substringAfter("\n\n").lines().joinToString("\n") { line ->
            if (line.trim().startsWith("-- Rest")) line else line.replaceFirst("-- ", "")
        }
        run(all, done("gym", 1), done("gym", 2), done("partner", 12)).ok()
    }

    @Test
    fun `priorities can be raised, lowered and looped over`() {
        val script = """
            function gym.check()
              gym.priority = 5
              for _, chore in ipairs(tagged("chore")) do
                if chore.due then gym.priority = gym.priority - 1 end
              end
              laundry.priority = gym.priority + 1
            end
        """
        val out = run(script).ok()
        assertEquals(3, out.of("gym").priority)
        assertEquals(4, out.of("laundry").priority)
        assertEquals(0, out.of("partner").priority)
        assertTrue(run("function gym.check() gym.priority = 'high' end").error!!.contains("must be a number"))
    }

    private val gone = listOf(
        RuleRoutine("plants", "Water plants", 2, 7, Anchor.WINDOW),
        RuleRoutine("car", "Car", 1, 7, Anchor.SINCE_LAST),
    )

    private fun withRemoved(script: String, state: JSONObject = JSONObject(), vararg history: RuleEvent) = runBlocking {
        engine.evaluate(RuleInput(now, routines, history.toList(), JSONObject(), state, removed = gone), script)
    }

    @Test
    fun `naming a removed routine does not fail`() {
        val out = withRemoved(
            """
            function water_plants.check() nudge("never") end
            function car.done() add_task("never") end
            water_plants.note = 1
            function gym.check()
              if not plants.due and plants.needed == 0 and car.overdue == 0 and routine("car").count == 1 then
                gym.label = "since " .. gym.count_since(car)
              end
              water_plants.skip("x")
              water_plants.streak_note = 2
              for _, r in ipairs(routines()) do
                if r.id == "car" or r.id == "plants" then nudge("listed") end
              end
            end
            """,
            history = arrayOf(done("gym", 1), done("gym", 9), done("car", 3)),
        ).ok()

        assertEquals("since 1", out.of("gym").label)
        assertTrue(out.nudges.isEmpty())
        assertTrue(out.actions.isEmpty())
        assertEquals(routines.map { it.id }.toSet(), out.states.keys)
    }

    @Test
    fun `a name that never existed still fails`() {
        assertTrue(withRemoved("function gym.check() local x = plnats.due end").error!!.contains("nothing is called"))
    }

    @Test
    fun `tasks and notifications name the routine that asked`() {
        val out = run(
            """
            function meal.check() add_task("Shop") notify("Cook") end
            add_task("Loose")
            """,
        ).ok()
        val by = out.actions.associate { it.args.optString("title").ifBlank { it.args.optString("text") } to it.args.optString("routine") }
        assertEquals(mapOf("Shop" to "meal", "Cook" to "meal", "Loose" to ""), by)
    }
}
