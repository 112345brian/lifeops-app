package com.lifeops.briefing.rules

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Helpers every script can call. Dates are "YYYY-MM-DD" strings, so they compare as text. */
private val PRELUDE = """
const addDays = (day, n) => {
  const [y, m, d] = day.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d + n)).toISOString().slice(0, 10);
};
const daysBetween = (from, to) => (Date.parse(to) - Date.parse(from)) / 86400000;
const doneDays = (id) => [...new Set(input.history
  .filter(e => e.routine === id && e.kind === "done").map(e => e.at.slice(0, 10)))].sort();
const lastDone = (id) => doneDays(id).at(-1) ?? null;
const daysSince = (id) => lastDone(id) === null ? null : daysBetween(lastDone(id), input.today);
const doneToday = (id) => lastDone(id) === input.today;
const countSince = (id, days) => doneDays(id).filter(d => d > addDays(input.today, -days)).length;
const isBlocked = (day) => (input.facts.blockedDays ?? []).includes(day);
const eventsOn = (day) => (input.facts.events ?? []).filter(e => e.date === day);
""".trimIndent()

/**
 * QuickJS, with no file, network or account access: a script sees only `input`
 * and the helpers above. It must define `function rules(input)`. A runaway or
 * memory-hungry script is stopped and surfaces as an error.
 */
class JavaScriptRuntime(
    private val timeoutMillis: Long = 1_000,
    private val memoryBytes: Long = 16L * 1024 * 1024,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ScriptRuntime {
    override suspend fun run(script: String, input: String): String {
        val js = QuickJs.create(dispatcher)
        try {
            js.memoryLimit = memoryBytes
            js.evaluationTimeoutMillis = timeoutMillis
            js.evaluate<Any?>("const input = $input;\n$PRELUDE\nundefined;")
            js.evaluate<Any?>("$script\n;undefined;", filename = "rules.js")
            return js.evaluate<String>("JSON.stringify(rules(input) ?? {})")
        } finally {
            js.close()
        }
    }
}
