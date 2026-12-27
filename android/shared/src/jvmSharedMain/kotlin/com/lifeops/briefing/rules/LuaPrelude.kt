package com.lifeops.briefing.rules

/**
 * What a routine script can use, written in Lua itself. It is called with the
 * rule input as a table and returns the function that runs the script's `done`
 * and `check` functions and collects the answer.
 */
internal val LUA_PRELUDE = """
local input = ...
local G = _G
local pairs, ipairs, type, error, tostring, setmetatable, rawset =
  pairs, ipairs, type, error, tostring, setmetatable, rawset
local sort, concat, floor, max = table.sort, table.concat, math.floor, math.max
local add_days, days_between, weekday_of = G.add_days, G.days_between, G.weekday_of

local today = input.today
local facts = input.facts or {}
local saved = (input.state or {}).lua or {}
local values, seen = saved.values or {}, saved.seen or {}

local list, by_id, by_name, data_of = {}, {}, {}, {}
local out = { nudges = {}, actions = {} }
local current          -- the routine whose check is running
local acting           -- the routine whose check or done is running
local upto = input.now -- history after this is ignored, while done() replays
local replaying = false

local DERIVED = { due = true, label = true, next = true, skipped = true, priority = true, window = true,
  not_before = true }

local function slug(name)
  local s = name:lower():gsub("[^%w]+", "_"):gsub("^_+", ""):gsub("_+${'$'}", "")
  if s:match("^%d") then s = "_" .. s end
  return s
end

-- Days a routine was done, oldest first, one entry per day.
local function done_days(d, after)
  local days, have = {}, {}
  for _, e in ipairs(d.history) do
    if e.at <= upto and (not after or e.at > after) then
      local day = e.at:sub(1, 10)
      if not have[day] then have[day] = true; days[#days + 1] = day end
    end
  end
  return days, have
end

local function last_at(d)
  local last
  for _, e in ipairs(d.history) do
    if e.at <= upto and (not last or e.at > last) then last = e.at end
  end
  return last
end

local function as_of() return upto:sub(1, 10) end

local function window_count(d)
  local from = add_days(as_of(), -d.per) .. upto:sub(11)
  local n = 0
  for _, day in ipairs(done_days(d, from)) do n = n + 1 end
  return n
end

local computed = {}
function computed.id(d) return d.id end
function computed.title(d) return d.title end
function computed.target(d) return d.times end
function computed.every(d) return d.per end
function computed.last_done(d)
  local at = last_at(d)
  return at and at:sub(1, 10)
end
function computed.days(d)
  local at = last_at(d)
  if not at then return math.huge end
  return days_between(at:sub(1, 10), as_of())
end
function computed.done_today(d)
  local _, have = done_days(d)
  return have[as_of()] == true
end
function computed.count(d) return window_count(d) end
function computed.streak(d)
  local _, have = done_days(d)
  local n, day = 0, add_days(as_of(), -1)
  while have[day] do n = n + 1; day = add_days(day, -1) end
  return n
end
function computed.needed(d)
  if d.gone then return 0 end
  if d.anchor == "since_last" then return d.base_due and 1 or 0 end
  return max(0, d.times - window_count(d))
end
function computed.free_days(d)
  local n = 0
  for i = 0, d.per - 1 do
    if not G.blocked(add_days(today, i)) then n = n + 1 end
  end
  return n
end
function computed.overdue(d)
  if d.gone or d.anchor ~= "since_last" then return 0 end
  local at = last_at(d)
  if not at then return 0 end
  return max(0, days_between(at:sub(1, 10), as_of()) - d.per)
end
function computed.tags(d) return d.tags end
function computed.open(d) return d.open end

-- Runs a routine's check once, so what others read from it is its final answer.
local function settle(d)
  if d.settled or not d.check or replaying or current == d then return end
  if d.running then
    error(current.name .. " and " .. d.name .. " wait for each other", 0)
  end
  local before, actor = current, acting
  current, acting, d.running = d, d, true
  d.check()
  current, acting, d.running, d.settled = before, actor, false, true
end

local function set_derived(d, key, value)
  if key == "due" or key == "skipped" then
    if type(value) ~= "boolean" then error(d.name .. "." .. key .. " must be true or false", 3) end
  elseif key == "priority" then
    if type(value) ~= "number" then error(d.name .. ".priority must be a number", 3) end
    value = floor(value)
  elseif value ~= nil and type(value) ~= "string" then
    error(d.name .. "." .. key .. " must be text", 3)
  end
  if current == d or current == nil then
    if d.forced[key] then return end
  else
    d.forced[key] = true
  end
  d.out[key] = value
  d.touched[key] = true
end

local function handle_for(d)
  local methods = {}
  function methods.skip(label)
    set_derived(d, "due", false)
    if label ~= nil then set_derived(d, "label", label) end
  end
  function methods.count_since(other)
    local o = data_of[other] or by_name[other]
    if not o then error("count_since needs a routine", 2) end
    local n = 0
    for _ in ipairs(done_days(d, last_at(o))) do n = n + 1 end
    return n
  end
  function methods.has(tag)
    for _, t in ipairs(d.tags) do
      if t == tag then return true end
    end
    return false
  end

  local h = setmetatable({}, {
    __index = function(_, key)
      if key == "check" or key == "done" then return d[key] end
      if DERIVED[key] then
        settle(d)
        return d.out[key]
      end
      if computed[key] then return computed[key](d) end
      if methods[key] then return methods[key] end
      local mine = values[d.id]
      return mine and mine[key]
    end,
    __newindex = function(_, key, value)
      -- A removed routine takes nothing: no check or done runs, nothing is saved.
      if d.gone then return end
      if key == "check" or key == "done" then
        if type(value) ~= "function" then error(d.name .. "." .. key .. " must be a function", 2) end
        -- The second would silently replace the first.
        if d[key] then error(d.name .. "." .. key .. " is written twice", 2) end
        d[key] = value
      elseif DERIVED[key] then
        set_derived(d, key, value)
      elseif computed[key] or methods[key] then
        error(d.name .. "." .. tostring(key) .. " is worked out by LifeOps and cannot be set", 2)
      else
        local kind = type(value)
        if value ~= nil and kind ~= "number" and kind ~= "string" and kind ~= "boolean" and kind ~= "table" then
          error(d.name .. "." .. tostring(key) .. " can only hold numbers, text, true, false or tables", 2)
        end
        values[d.id] = values[d.id] or {}
        values[d.id][key] = value
      end
    end,
  })
  data_of[h] = d
  return h
end

local constraints = facts.constraints or {}
for _, r in ipairs(input.routines) do
  local d = {
    id = r.id, title = r.title, times = r.times, per = r.perDays, anchor = r.anchor,
    base_due = r.due, history = {}, tags = (constraints[r.id] or {}).tags or {},
    out = { due = r.due, skipped = r.skipped, next = r.next, priority = 0, window = r.window,
      not_before = r.notBefore }, open = r.open, forced = {}, touched = {},
  }
  d.name = slug(r.title) ~= "" and slug(r.title) or r.id
  d.handle = handle_for(d)
  list[#list + 1] = d
  by_id[d.id] = d
end
-- Removed routines answer to their names, are never due and are in no list.
for _, r in ipairs(input.removed or {}) do
  local d = {
    id = r.id, title = r.title, times = r.times, per = r.perDays, anchor = r.anchor, gone = true,
    history = {}, tags = {}, out = { due = false, skipped = false, priority = 0 }, forced = {}, touched = {},
  }
  d.name = slug(r.title) ~= "" and slug(r.title) or r.id
  d.handle = handle_for(d)
  by_id[d.id] = by_id[d.id] or d
  for _, name in ipairs({ d.id, slug(d.id), slug(d.title), d.title }) do
    by_name[name] = by_name[name] or d
    if name == slug(name) and name ~= "" and G[name] == nil then rawset(G, name, by_name[name].handle) end
  end
end
for _, e in ipairs(input.history) do
  local d = by_id[e.routine]
  if d and e.kind == "done" then d.history[#d.history + 1] = e end
end
for _, d in ipairs(list) do
  for _, name in ipairs({ d.id, slug(d.id), slug(d.title), d.title }) do
    by_name[name] = by_name[name] or d
    if name == slug(name) and name ~= "" and G[name] == nil then rawset(G, name, d.handle) end
  end
end

function G.routine(name)
  local d = by_name[name]
  if not d then error("no routine called " .. tostring(name), 2) end
  return d.handle
end

function G.routines()
  local all = {}
  for i, d in ipairs(list) do all[i] = d.handle end
  return all
end

function G.tagged(tag)
  local found = {}
  for _, d in ipairs(list) do
    if d.handle.has(tag) then found[#found + 1] = d.handle end
  end
  return found
end

local blocked_days = {}
for _, day in ipairs(facts.blockedDays or {}) do blocked_days[day] = true end
function G.blocked(day) return blocked_days[day or today] == true end

function G.events(day)
  local found = {}
  for _, e in ipairs(facts.events or {}) do
    if e.date == (day or today) then found[#found + 1] = e end
  end
  return found
end

function G.weekday(day) return weekday_of(day or today) end

local function at_most_once(kind, what)
  return "lua:" .. kind .. ":" .. (replaying and upto or today) .. ":" .. what
end

local function need_text(value, what)
  if type(value) ~= "string" or value == "" then error(what .. " needs some text", 3) end
end

function G.nudge(text)
  need_text(text, "nudge")
  out.nudges[#out.nudges + 1] = { key = "lua:" .. text, text = text }
end

function G.notify(text, title)
  need_text(text, "notify")
  out.actions[#out.actions + 1] = { key = at_most_once("notify", text), type = "notify",
    args = { text = text, title = title, routine = acting and acting.id } }
end

function G.add_task(title, options)
  need_text(title, "add_task")
  local args = { title = title }
  for k, v in pairs(options or {}) do
    if k ~= "title" then args[k] = v end
  end
  if acting then args.routine = acting.id end
  out.actions[#out.actions + 1] = { key = at_most_once("task", title), type = "create_task", args = args }
end

-- Unknown names are errors, so a typo does not pass as nil.
local optional = {
  money = facts.money, categories = facts.categories, temperature = facts.temperatureF,
  weather = facts.weather, coursework_hours = facts.courseworkHours,
  sleep_hours = facts.sleepMinutes and facts.sleepMinutes / 60,
}
local unknown_allowed = {
  money = true, categories = true, temperature = true, weather = true,
  coursework_hours = true, sleep_hours = true,
}
for name, value in pairs(optional) do rawset(G, name, value) end
G.today = today

local function distance(a, b)
  local row = {}
  for j = 0, #b do row[j] = j end
  for i = 1, #a do
    local corner = row[0]
    row[0] = i
    for j = 1, #b do
      local above = row[j]
      local cost = a:sub(i, i) == b:sub(j, j) and 0 or 1
      row[j] = math.min(above + 1, row[j - 1] + 1, corner + cost)
      corner = above
    end
  end
  return row[#b]
end

setmetatable(G, {
  __index = function(_, name)
    if unknown_allowed[name] then return nil end
    local best, score = nil, 3
    for _, d in ipairs(list) do
      local s = distance(tostring(name), d.name)
      if s < score then best, score = d.name, s end
    end
    local hint = best and (". Did you mean " .. best .. "?") or ""
    error("nothing is called " .. tostring(name) .. hint, 2)
  end,
})

local function replay_done(d)
  local times = {}
  for _, e in ipairs(d.history) do times[#times + 1] = e.at end
  sort(times)
  local last = seen[d.id]
  -- A new done() starts from now; it does not replay the past.
  if last == nil then
    seen[d.id] = times[#times] or ""
    return
  end
  for _, at in ipairs(times) do
    if at > last then
      upto, replaying, acting = at, true, d
      d.done()
      upto, replaying, acting = input.now, false, nil
      seen[d.id] = at
    end
  end
end

return function()
  for _, d in ipairs(list) do
    if d.done then replay_done(d) end
  end
  for _, d in ipairs(list) do settle(d) end

  out.routines = {}
  for _, d in ipairs(list) do
    if next(d.touched) then
      local change = {}
      for key in pairs(d.touched) do
        local value = d.out[key]
        if value == nil then value = false end
        if key == "next" and value == false then change.clear_next = true
        elseif key == "not_before" then change.notBefore = value
        elseif key ~= "label" or value then change[key] = value end
      end
      out.routines[d.id] = change
    end
  end
  out.lua = { values = values, seen = seen }
  return out
end
""".trimStart()
