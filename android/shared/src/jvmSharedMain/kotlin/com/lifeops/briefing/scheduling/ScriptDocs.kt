package com.lifeops.briefing.scheduling

/*
 * The scripting documentation shown in the app. It is data so that the tests can
 * run its examples and check that each name in it exists; change it together
 * with HoursScript.kt, LuaPrelude.kt, JavaScriptRuntime.kt and RuleEngine.kt.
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
function hours(day) {
  if (day.weekday === "fri" && day.nth !== 3) {
    return day.normal.concat("07:00-10:00");
  }
  return day.normal;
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

/** What an older Lua rule script reads on a routine, such as `gym.days`. */
val RULE_FIELDS = listOf(
    "id" to "the routine's id",
    "title" to "its title",
    "due" to "true or false; can be set",
    "skipped" to "true or false; can be set",
    "label" to "text shown on it; can be set",
    "next" to "a date, \"2027-01-15\"; can be set",
    "priority" to "a number, higher sorts first; can be set",
    "window" to "such as \"mon 18:00-07:00\"; can be set",
    "not_before" to "such as \"2027-01-04 18:00\"; can be set",
    "open" to "false while outside its window",
    "target" to "times it asks for",
    "every" to "in that many days",
    "last_done" to "date last done, or nil",
    "days" to "days since then",
    "done_today" to "true or false",
    "count" to "days done in the period that every gives",
    "streak" to "days in a row up to yesterday",
    "needed" to "times still needed",
    "free_days" to "unblocked days ahead",
    "overdue" to "days past due",
    "tags" to "its tags",
)

val RULE_METHODS = listOf(
    "skip(text)" to "not due, with a label",
    "count_since(other)" to "days done since that routine last was",
    "has(tag)" to "whether it has the tag",
)

val RULE_HELPERS = listOf(
    "routine(name)" to "a routine by name",
    "routines()" to "all of them",
    "tagged(tag)" to "those with a tag",
    "blocked(day)" to "whether the day is blocked",
    "events(day)" to "that day's events, each with date and title",
    "weekday(day)" to "\"Mon\" to \"Sun\"",
    "today" to "today's date",
    "add_days(day, n)" to "a date n days later",
    "days_between(a, b)" to "days from a to b",
    "nudge(text)" to "show a line on Today",
    "notify(text, title)" to "send a notification, once a day",
    "add_task(title, {minutes=, due=, available_from=, priority=})" to "add a task, once a day",
)

/** Each is nil when the app does not know it. */
val RULE_VALUES = listOf(
    "money" to "discretionary dollars",
    "categories" to "balances by name",
    "sleep_hours" to "last night",
    "temperature" to "°F",
    "weather" to "the conditions",
    "coursework_hours" to "next 7 days",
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

val EXAMPLE_LUA_RULE = """
function gym.check()
  if gym.streak >= 2 and not gym.done_today then
    gym.skip("Rest day")
    gym.next = add_days(today, 1)
  end
end
""".trimIndent()

val EXAMPLE_JS_RULE = """
function rules(input) {
  const routines = {};
  if (input.today.endsWith("-01")) routines.gym = { due: false, label: "Rest day" };
  return { routines };
}
""".trimIndent()

val SCRIPT_DOCS: List<DocBlock> = listOf(
    DocBlock.Heading("Two kinds"),
    DocBlock.Body("Hours scripts say what hours each date of a set has. They are JavaScript, picked as a file.\n" +
        "Rule scripts say when routines are due, written in Settings > Rules on the phone. " +
        "New scripts of both kinds are JavaScript."),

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
    DocBlock.Body("Up to $MAX_SCRIPT_LENGTH characters. A month is worked out at once, within half a second " +
        "and 16 MB. No clock (Date), no Math.random, no files or network, so every device gets the same hours. " +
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

    DocBlock.Heading("Older Lua scripts"),
    DocBlock.Body("A script without function rules(input) is read as Lua and keeps running. Routines go by " +
        "name: gym, partner, friends, meal_prep. function gym.check() runs often, and function gym.done() " +
        "once for each completion. Other names set on a routine are saved with it."),
    DocBlock.Code(EXAMPLE_LUA_RULE),
    DocBlock.Body("On a routine:"),
    DocBlock.Names(RULE_FIELDS + RULE_METHODS),
    DocBlock.Body("Anywhere:"),
    DocBlock.Names(RULE_HELPERS + RULE_VALUES),
)
