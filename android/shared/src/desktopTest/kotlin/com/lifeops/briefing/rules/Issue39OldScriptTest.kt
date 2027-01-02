package com.lifeops.briefing.rules

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/** The new facts must not disturb a script written before them. */
class Issue39OldScriptTest {
    private val engine = RuleEngine(JavaScriptRuntime())
    private val now = LocalDateTime.parse("2027-01-04T10:00:00")
    private fun task(id: String) =
        SyncTask(id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0)

    private fun run(script: String) = runBlocking {
        val facts = addPartsFacts(JSONObject(), listOf(task("whole").withPart("a"), task("a")), 0)
        engine.evaluate(RuleInput(now, emptyList(), emptyList(), facts = facts), script)
    }

    @Test
    fun `a script that uses the new names for itself still runs`() {
        val out = run(
            """
            const wholes = 1, blockedTasks = 2;
            function rules(input) { return { nudges: [{ key: "k", text: "" + (wholes + blockedTasks) }] }; }
            """,
        )
        assertNull(out.error)
        assertEquals(listOf("3"), out.nudges.map { it.text })
    }

    @Test
    fun `a script can read parts and what is blocked`() {
        val out = run(
            """
            function rules(input) {
              const f = input.facts;
              return { nudges: [{ key: "k", text: f.wholes[0].id + " " + f.blockedTasks[0].by[0].id }] };
            }
            """,
        )
        assertNull(out.error)
        assertEquals(listOf("whole a"), out.nudges.map { it.text })
    }
}
