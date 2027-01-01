package com.lifeops.briefing.rules

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** What a stored script that is not JavaScript (an old Lua one) reports. Its text is left as it is. */
const val NOT_JAVASCRIPT = "No function rules(input). Only JavaScript runs; your text is kept."

const val TOOK_TOO_LONG = "Stopped: the script ran too long"

fun isJavaScript(script: String): Boolean =
    Regex("""function\s+rules\s*\([^)]*\)\s*\{|\b(const|let|var)\s+rules\s*=""").containsMatchIn(script)

/** rrule.js; see resources/lifeops/js/README.md. */
private val RRULE_LIBRARY by lazy {
    checkNotNull(JavaScriptRuntime::class.java.getResourceAsStream("/lifeops/js/rrule.min.js")) { "rrule.js is missing" }
        .bufferedReader().use { it.readText() }
}

/**
 * Script dates are wall-clock dates: what a local getter would say is read from UTC, so no
 * device's time zone can move a date, and there is no Intl to convert zones with. Without
 * `input.now` there is no clock.
 */
private val CALENDAR = """
(() => {
  const Real = Date;
  const clock = input.now ? Real.parse(input.now.slice(0, 19) + "Z") : null;
  const now = () => {
    if (clock === null) throw new Error("No clock here: give a dtstart, and take dates from day.date");
    return clock;
  };
  globalThis.Date = class Date extends Real {
    constructor(...a) {
      if (a.length === 0) super(now());
      else if (a.length === 1) super(typeof a[0] === "string" && /T[\d:.]+$/.test(a[0]) ? a[0] + "Z" : a[0]);
      else super(Real.UTC(...a));
    }
    static now() { return now(); }
  };
  for (const part of ["FullYear", "Month", "Date", "Day", "Hours", "Minutes", "Seconds", "Milliseconds"]) {
    Real.prototype["get" + part] = Real.prototype["getUTC" + part];
    if (part !== "Day") Real.prototype["set" + part] = Real.prototype["setUTC" + part];
  }
  Real.prototype.getTimezoneOffset = () => 0;
  for (const name of ["toLocaleString", "toLocaleDateString", "toLocaleTimeString"]) {
    const plain = Real.prototype[name];
    Real.prototype[name] = function (locale, options) {
      if (options && options.timeZone) throw new Error("Time zones are not supported: dates are your local dates");
      return plain.call(this);
    };
  }
  // rrule.js asks the time for a rule with no start, and for every RRuleSet. With no clock it
  // gets a fixed day, so every device still agrees; a script asking itself gets the error.
  const Script = globalThis.Date;
  const epoch = Real.UTC(2000, 0, 1);
  globalThis.LibraryDate = clock !== null ? Script : class Date extends Script {
    constructor(...a) { if (a.length === 0) super(epoch); else super(...a); }
    static now() { return epoch; }
    static [Symbol.hasInstance](value) { return value instanceof Real; }
  };
})();
""".trimIndent()

/** The library, seeing [CALENDAR]'s clock as `Date`. */
private val LIBRARY by lazy {
    "(function (Date) {\n$RRULE_LIBRARY\n}).call(globalThis, LibraryDate);\n" +
        "Object.assign(globalThis, { RRule: rrule.RRule, RRuleSet: rrule.RRuleSet, rrulestr: rrule.rrulestr });\n;undefined;"
}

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
 * QuickJS, with no file, network or account access: a script sees only `input`,
 * the helpers above and rrule.js. It must define `function rules(input)`. A runaway or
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
            js.evaluate<Any?>("const input = $input;\n$CALENDAR\n$PRELUDE\nundefined;")
            js.evaluate<Any?>(LIBRARY, filename = "rrule.js")
            val start = System.nanoTime()
            try {
                js.evaluate<Any?>("$script\n;undefined;", filename = "rules.js")
                return js.evaluate<String>("JSON.stringify(rules(input) ?? {})")
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                // An old Lua script fails to parse; say why in words that help.
                if (!isJavaScript(script)) throw IllegalArgumentException(NOT_JAVASCRIPT)
                // QuickJS calls running out of time a "stack overflow". Its clock can be a
                // tick ahead of this one (about 16 ms on Windows), so allow a little.
                if ((System.nanoTime() - start) / 1_000_000 >= timeoutMillis * 9 / 10) throw IllegalStateException(TOOK_TOO_LONG)
                throw e
            }
        } finally {
            js.close()
        }
    }
}
