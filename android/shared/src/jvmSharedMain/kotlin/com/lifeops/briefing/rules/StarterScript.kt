package com.lifeops.briefing.rules

/** What the editor opens with. Safe to save as it stands: it only rests the gym. */
val STARTER_SCRIPT = """
// input: today, now, routines, history, facts, state
// facts: blockedDays, events, tasks, gym, money, categories, sleepMinutes, weather
// Helpers: lastDone(id), daysSince(id), doneToday(id), doneDays(id),
//   countSince(id, days), addDays(day, n), daysBetween(a, b),
//   isBlocked(day), eventsOn(day)
function rules(input) {
  const routines = {};
  const nudges = [];
  const actions = [];
  const today = input.today;

  // Rest after two gym days in a row.
  const gym = doneDays("gym");
  if (gym.includes(addDays(today, -1)) && gym.includes(addDays(today, -2))) {
    routines.gym = { due: false, label: "Rest day", next: addDays(today, 1) };
  }

  // Meal prep waits for a free day.
  // if (isBlocked(today)) routines.meal = { due: false, next: addDays(today, 1) };

  // nudges.push({ key: "gym", text: "Gym today" });

  // An action runs once per key; put the date in the key to repeat it.
  // actions.push({ key: "call-" + today, type: "notify", args: { text: "Call home" } });
  // actions.push({ key: "sheets-" + today, type: "create_task",
  //   args: { title: "Wash sheets", minutes: 20, due: addDays(today, 2) } });
  // update_task and delete_task take args.id; only tasks made on this phone.
  // set_state stores args; read them back from input.state.

  return { routines, nudges, actions };
}
""".trimStart()
