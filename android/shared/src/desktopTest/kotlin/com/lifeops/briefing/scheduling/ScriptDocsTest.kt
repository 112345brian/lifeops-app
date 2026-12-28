package com.lifeops.briefing.scheduling

import com.lifeops.briefing.Anchor
import com.lifeops.briefing.rules.JavaScriptRuntime
import com.lifeops.briefing.rules.LuaRuntime
import com.lifeops.briefing.rules.RuleEngine
import com.lifeops.briefing.rules.RuleInput
import com.lifeops.briefing.rules.RuleRoutine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

/** What the in-app documentation says is checked against what runs. */
class ScriptDocsTest {
    private val first = LocalDate.parse("2027-01-01")
    private val input = RuleInput(
        LocalDateTime.parse("2027-01-01T12:00"), listOf(RuleRoutine("gym", "Gym", 4, 7, Anchor.WINDOW)), emptyList(),
        JSONObject().put("money", 5).put("categories", JSONObject()).put("sleepMinutes", 420)
            .put("temperatureF", 40).put("weather", "Rain").put("courseworkHours", 3),
    )

    private fun preview(script: String) = hoursPreview(
        hourSets(nameChange("f", "F") + weekChange("f", "weekdays 09:00-17:00") + scriptChange("f", script)).byId("f")!!,
        emptySet(), first, 31,
    )

    @Test
    fun theDocumentedExampleRunsAndIsTheSampleFile() {
        val sample = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }.resolve("samples/third-friday-hours.js").readText()
        assertEquals(EXAMPLE_HOURS_SCRIPT, sample.replace("\r\n", "\n").trim())
        val shown = preview(EXAMPLE_HOURS_SCRIPT)
        assertNull(shown.error)
        assertEquals("07:00-10:00, 09:00-17:00", rangesText(shown.days.first().ranges))
        assertEquals("09:00-17:00", rangesText(shown.days[14].ranges))
    }

    @Test
    fun everyDocumentedDayFieldExistsAndThereAreNoOthers() {
        val names = HOURS_FIELDS.joinToString { "\"${it.first}\"" }
        assertNull(preview("""function hours(day) {
            const want = [$names].sort().join();
            const have = Object.keys(day).sort().join();
            if (want !== have) throw new Error(have);
            addDays(day.date, 1); daysBetween(day.date, day.date);
        }""").error)
    }

    @Test
    fun aScriptErrorNamesADateAheadAndItsLine() {
        val set = hourSets(nameChange("f", "F") + scriptChange("f", "// one\nfunction hours(day) {\n  nope();\n}")).byId("f")!!
        val error = hoursPreview(set, emptySet(), LocalDate.parse("2027-01-20"), 10).error!!
        assertEquals("Jan 20, line 3:", error.substringBefore("line 3:") + "line 3:")
        val broken = hoursPreview(set.copy(script = "function hours(day) {\n  return (;\n}"), emptySet(), first, 1).error!!
        assertEquals("Line 2", broken.substringBefore(":"))
    }

    private val engine = RuleEngine(LuaRuntime())

    @Test
    fun everyDocumentedLuaNameExists() = runBlocking {
        val fields = RULE_FIELDS.map { "local _ = gym.${it.first}" }
        val methods = RULE_METHODS.map { "assert(gym.${it.first.substringBefore("(")}, \"${it.first}\")" }
        val helpers = (RULE_HELPERS + RULE_VALUES).map { it.first.substringBefore("(") }
            .filter { it !in RULE_VALUES.map { value -> value.first } }
            .map { "assert($it, \"$it\")" }
        val values = RULE_VALUES.map { "assert(${it.first} ~= nil, \"${it.first}\")" }
        val script = "function gym.check()\n" + (fields + methods + helpers + values).joinToString("\n") + "\nend"
        assertNull(engine.evaluate(input, script).error)
        assertNull(engine.evaluate(input, EXAMPLE_LUA_RULE).error)
    }

    @Test
    fun everyDocumentedJavaScriptInputExists() = runBlocking {
        val js = RuleEngine(JavaScriptRuntime())
        val names = RULE_INPUT.joinToString { "\"${it.first}\"" }
        val routine = RULE_INPUT.first { it.first == "routines" }.second.split(", ").joinToString { "\"$it\"" }
        val script = """function rules(input) {
            for (const n of [$names]) if (!(n in input)) throw new Error(n);
            for (const n of [$routine]) if (!(n in input.routines[0])) throw new Error(n);
            [addDays, daysBetween, doneDays, lastDone, daysSince, doneToday, countSince, isBlocked, eventsOn];
            return {};
        }"""
        assertNull(js.evaluate(input, script).error)
        assertNull(js.evaluate(input, EXAMPLE_JS_RULE).error)
    }
}
