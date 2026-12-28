package com.lifeops.briefing.scheduling

/*
 * The scripting documentation shown in the app. It is data so that the tests can
 * run its examples and check that each name in it exists; change it together
 * with HoursScript.kt, JavaScriptRuntime.kt and RuleEngine.kt.
 */

sealed interface DocBlock {
    data class Heading(val text: String) : DocBlock
    data class Body(val text: String) : DocBlock
    data class Code(val text: String) : DocBlock
    /** Name and meaning, a line each. */
    data class Names(val names: List<Pair<String, String>>) : DocBlock
}

/** The third-Friday sample, the same as samples/third-friday-hours.js. */
val EXAMPLE_HOURS_SCRIPT = """
// Every Friday 7 to 10 as well as the set's normal hours, except the third.
const fridays = rrulestr("DTSTART:20260101T000000Z\nRRULE:FREQ=MONTHLY;BYDAY=1FR,2FR,4FR,5FR");
function hours(day) {
  const date = new Date(day.date);
  if (fridays.between(date, date, true).length) return day.normal.concat("07:00-10:00");
}
""".trimIndent()

/** Calendar rules shown in the docs, each a whole hours script. */
val EXAMPLE_LAST_WEEKDAY_SCRIPT = """
// Short hours on the last weekday of each month.
const last = rrulestr("DTSTART:20260101T000000Z\nRRULE:FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1");
function hours(day) {
  const date = new Date(day.date);
  if (last.between(date, date, true).length) return ["09:00-12:00"];
}
""".trimIndent()

val EXAMPLE_EVERY_OTHER_WEEK_SCRIPT = """
// Every other Monday off, counted from January 4, 2027, but not February 1.
const off = new RRuleSet();
off.rrule(rrulestr("DTSTART:20270104T000000Z\nRRULE:FREQ=WEEKLY;INTERVAL=2"));
off.exdate(new Date("2027-02-01"));
function hours(day) {
  const date = new Date(day.date);
  if (off.between(date, date, true).length) return [];
}
""".trimIndent()

/** What `hours(day)` is given. */
val HOURS_FIELDS = listOf(
    "date" to "\"2027-01-15\"",
    "day" to "day of the month, 1 to 31",
    "month" to "1 to 12",
    "year" to "2027",
    "weekday" to "\"mon\" to \"sun\"",
    "nth" to "which one of that weekday in the month, 1 to 5",
    "last" to "true for the last one in the month",
    "normal" to "the set's hours for the weekday, such as [\"09:00-17:00\"]",
)

/** What `rules(input)` is given in a rule script. */
val RULE_INPUT = listOf(
    "now" to "date and time",
    "today" to "date",
    "routines" to "id, title, times, perDays, anchor, due, skipped, next, window, notBefore, open",
    "history" to "routine, at, kind (\"done\" or \"skip\")",
    "removed" to "routines that no longer exist",
    "facts" to "tasks, events, blockedDays, constraints, gym, money, categories, sleepMinutes, temperatureF, weather, courseworkHours",
    "state" to "what set_state actions stored",
)

val EXAMPLE_JS_RULE = """
// Rest the gym after two days in a row.
function rules(input) {
  const days = doneDays("gym");
  const rest = !doneToday("gym") && [-1, -2].every((n) => days.includes(addDays(input.today, n)));
  if (rest) return { routines: { gym: { due: false, label: "Rest day", next: addDays(input.today, 1) } } };
}
""".trimIndent()

val SCRIPT_DOCS: List<DocBlock> = listOf(
    DocBlock.Heading("Two kinds"),
    DocBlock.Body("Hours scripts say what hours each date of a set has, picked as a file.\n" +
        "Rule scripts say when routines are due, written in Settings > Rules on the phone. " +
        "Both are JavaScript."),

    DocBlock.Heading("Hours scripts"),
    DocBlock.Body("A plain text file, such as gym-hours.js. In a set, press Script and pick it. " +
        "The app keeps a copy and syncs it; pick the file again after changing it."),
    DocBlock.Body("It defines function hours(day), called once for each date:"),
    DocBlock.Names(HOURS_FIELDS),
    DocBlock.Heading("Return"),
    DocBlock.Names(listOf(
        "[\"07:00-10:00\"]" to "those hours, 24-hour clock",
        "\"07:00-10:00, 13:00-17:00\"" to "the same as text",
        "[] or \"off\"" to "no hours",
        "nothing" to "the normal hours",
    )),
    DocBlock.Body("An end before the start runs into the next day. A day off in Settings, " +
        "or a date set on the set itself, wins over the script."),
    DocBlock.Heading("Example"),
    DocBlock.Body("Every Friday 7 to 10 as well as the normal hours, except the third:"),
    DocBlock.Code(EXAMPLE_HOURS_SCRIPT),
    DocBlock.Heading("Limits"),
    DocBlock.Body("Up to $MAX_SCRIPT_LENGTH characters. A month is worked out at once, within two seconds " +
        "and 16 MB. No clock (new Date() alone fails), no Math.random, no files or network, so every " +
        "device gets the same hours. " +
        "addDays(date, n) and daysBetween(a, b) work."),
    DocBlock.Heading("Errors"),
    DocBlock.Body("A date whose call fails or returns something else keeps its normal hours, and the first " +
        "one ahead is shown with its line. A file that cannot run at all leaves every date normal."),

    DocBlock.Heading("Rule scripts"),
    DocBlock.Body("A rule script defines function rules(input), which runs often and returns what it changes."),
    DocBlock.Code(EXAMPLE_JS_RULE),
    DocBlock.Body("On input:"),
    DocBlock.Names(RULE_INPUT),
    DocBlock.Body("Return { routines: { id: { due, skipped, next, label, priority, window, notBefore } }, " +
        "nudges: [{ key, text }], actions: [{ key, type, args }] }. Action types: create_task, update_task, " +
        "delete_task, notify, set_state. An action runs once for each key. Helpers: addDays, daysBetween, " +
        "doneDays, lastDone, daysSince, doneToday, countSince, isBlocked, eventsOn."),
    DocBlock.Body("Press Test on the Rules screen to try a script without saving. A script is stopped after " +
        "one second or 16 MB; it has no files or network. An error shows its line, and routines keep their " +
        "built-in behavior."),

    DocBlock.Heading("Calendar rules"),
    DocBlock.Body("Both kinds of script have rrule.js 2.8.1 (BSD licence): RRule, RRuleSet and rrulestr, " +
        "for repeats as calendars write them (RFC 5545). between(a, b, true) gives the dates from a to b, " +
        "so between(date, date, true).length says whether a date is one."),
    DocBlock.Body("Dates are your local dates, held as UTC: new Date(day.date), and toISOString().slice(0, 10) " +
        "back. There are no time zones (no tzid). Give a DTSTART: dates are counted from it (hours scripts " +
        "count from January 1, 2000 without one), and keep it recent, within a year or so for daily rules: an old one is slow."),
    DocBlock.Code(EXAMPLE_LAST_WEEKDAY_SCRIPT),
    DocBlock.Code(EXAMPLE_EVERY_OTHER_WEEK_SCRIPT),
)
