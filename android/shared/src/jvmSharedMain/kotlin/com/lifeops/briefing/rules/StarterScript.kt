package com.lifeops.briefing.rules

/** What the Rules screen starts with. Only the gym rest rule is live. */
val STARTER_SCRIPT = """
// JavaScript. rules(input) runs often and returns only what it changes.
// input: now, today, routines, history, removed, facts, state
// helpers: doneDays(id) lastDone(id) daysSince(id) doneToday(id) countSince(id, days)
//   isBlocked(day) eventsOn(day) addDays(day, n) daysBetween(a, b)
// input.facts.blockedTasks: [{ id, title, due, by: [{ type, id, text }] }]
// input.facts.wholes: [{ id, title, due, open, done, stalled, parts }]
// return { routines: { gym: { due, skipped, next, label, priority, window, notBefore } },
//   nudges: [{ key, text }], actions: [{ key, type, args }] }
// window = "mon 18:00-07:00"  shown Monday evening, due Tuesday 7:00

function rules(input) {
  const routines = {};
  const nudges = [];
  const actions = [];

  // Rest after two days in a row.
  const gym = doneDays("gym");
  if (!doneToday("gym") && gym.includes(addDays(input.today, -1)) && gym.includes(addDays(input.today, -2))) {
    routines.gym = { due: false, label: "Rest day", next: addDays(input.today, 1) };
  }

  // if (daysSince("partner") >= 10) nudges.push({ key: "date", text: "Plan a date" });

  // if (daysSince("gym") >= 7) actions.push({ key: "gym:" + input.today, type: "create_task",
  //   args: { title: "Gym", minutes: 60, routine: "gym" } });

  return { routines, nudges, actions };
}
""".trimStart()
