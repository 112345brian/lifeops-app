package com.lifeops.briefing.rules

/** What the Rules screen starts with. Only the gym rest rule is live. */
val STARTER_SCRIPT = """
-- Lua. check() runs often; done() once per completion.
-- Routines by name: gym, partner, friends, meal_prep
--   due label next priority days count streak overdue done_today
--   window not_before open
--   needed free_days target every last_done
--   skip(text) count_since(other) has(tag)
-- tagged(tag) routines() blocked(day) events(day) weekday(day)
-- today add_days(day, n) days_between(a, b)
-- money sleep_hours temperature weather coursework_hours
-- nudge(text) notify(text) add_task(title, {minutes=, due=, available_from=})
-- gym.window = "mon 18:00-07:00"  shown Monday evening, due Tuesday 7:00

function gym.check()
  -- Rest after two days in a row.
  if gym.streak >= 2 and not gym.done_today then
    gym.skip("Rest day")
    gym.next = add_days(today, 1)
  end
  -- for _, chore in ipairs(tagged("chore")) do
  --   if chore.overdue > 3 then gym.priority = gym.priority - 1 end
  -- end
end

-- function partner.check()
--   if partner.days >= 10 then nudge("Plan a date") end
-- end

-- function gym.done()
--   if gym.count == gym.target then
--     gym.good_weeks = (gym.good_weeks or 0) + 1
--   end
-- end
""".trimStart()
