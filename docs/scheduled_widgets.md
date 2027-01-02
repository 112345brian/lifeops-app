# Scheduled widgets

The "LifeOps Scheduled" widget shows different things at different times. Add it from the
launcher, or edit it in Settings > Planning > Scheduled widgets.

A widget under 110dp tall shows only its cards. Taller ones add the scene name and a
refresh button.

## Model

A **board** is a list of **scenes**. Each scene has a condition and a list of **blocks**. The
first scene whose condition holds is shown; with `stack`, every one that holds.

- Conditions: `time`, `days`, `dates`, `near`, `event`, `tasks`, `habitsDue`, `habit`,
  `weather`, `pushed`, `script`, combined with `all`, `any` and `not`.
- Blocks: `weather`, `commute`, `calendar`, `tasks`, `habits`, `news`, `text`, `pushed`, `script`.
  Any block may have `title` and `showIf`.

A new board shows weather in the morning (5 to 11), the way home on weekdays (17 to 19),
habits in the evening, and calendar and tasks otherwise.

The editor covers flat conditions; deeper nesting is written with "Edit as JSON":

```json
{"id": "work", "name": "Work", "scenes": [
  {"name": "Leaving", "when": {"type": "all", "of": [
      {"type": "near", "place": "Work"},
      {"type": "any", "of": [
        {"type": "time", "from": "16:30", "to": "20:00"},
        {"type": "event", "withinMinutes": 30, "title": "shift ends"}]}]},
    "blocks": [
      {"type": "commute", "from": "here", "to": "Home", "mode": "car"},
      {"type": "weather", "showIf": {"type": "weather", "contains": "rain"}}]}
]}
```

## Writing it as text

"Edit as text" shows the whole board in this form, and takes it back:

```
name: My day

"Morning" weekdays 5am-11am
  weather
  calendar 12h
  tasks today 3

"Going home" weekdays 17:00-19:00
  commute Home
  weather

"The rest of the day" otherwise
  calendar
  tasks
```

A line that is not indented says **when**; the indented lines under it say **what**, top to
bottom. The first scene that matches shows, so put the narrow times first, or add the line
`show: every match`.

When: a quoted name (optional), then `off` (optional), then any of these. Hours, days and dates
must all hold; several stretches of hours mean any one of them.

| Write | Meaning |
|---|---|
| `5-11`, `17:00-19:30`, `5pm-7pm` | from the first up to the second; may cross midnight |
| `9-12 13-17` | either stretch |
| `except fri`, `except 2027-01-18` | not then |
| `weekdays`, `weekends`, `daily`, `mon,wed`, `fri-mon` | days |
| `2027-01-04`, `2027-01-04..2027-01-08` | dates |
| `always`, `otherwise`, `else` | no condition (`otherwise` is refused with `show: every match`) |
| `if {...}` (last on the line) | any other condition, as the JSON above |

Hours that cross midnight keep the day they began on: `fri 22-2` is Friday 22:00 to Saturday 02:00.

| What | Options |
|---|---|
| `weather` | |
| `commute Home`, `commute Work to Home by transit 25min` | `by car`, `transit`, `bike` or `walk` |
| `calendar 12h 3` | hours ahead, and how many |
| `tasks today 3 matching lab` | `overdue`, `today` or `open`; how many; title text |
| `habits due 5 matching gym` | `due` or `all`; how many; title text |
| `news 3 https://example.com/feed` | how many, then one or more feeds |
| `text It is {time}` | |
| `server bus` | the card your server pushed; no key shows every card |
| `{...}` | any block as JSON, for scripts and `showIf` |

End a block with `as "Heading"` to change its heading. A line starting with `#` is a comment,
and applying the text drops comments.

## The "Next" card

Every board shows an upcoming event and an upcoming task. When a scene's first two cards do not
include `calendar` or `tasks`, a "Next" card adds what is missing: the next event, and the task
that matters most (overdue, then priority, then time).

## Scripts

A `script` condition or block is JavaScript defining `function show(input)`. It runs in the
same sandbox as the routine rules: no network or files, stopped after a second. `input` has
`now`, `today`, `weekday`, `hour`, `events`, `tasks`, `habits`, `weather` and `near` (places
the phone is at). A condition is true for a truthy answer. A block may return a string, a
list of lines, `{title, headline, lines}`, or nothing to stay hidden.

## Pushes

Widgets are fed by the phone and, if you run one, by your server. Neither is required by the
other: with no server, everything above works.

The phone redraws as soon as its tasks, habits, calendar or synced data change.

The server writes cards and notifications, sent at once over Firebase Cloud Messaging (the
setup in `lifeops/fcm.py`; the phone registers its token as before). Show them with a "From my
server" block, and switch scenes on them with the `pushed` condition. With `WEB_TOKEN`:

```
POST   /api/board/cards        {"key": "bus", "title": "Bus", "headline": "5 min", "lines": ["Route 4"], "ttl_seconds": 600}
DELETE /api/board/cards/bus
POST   /api/board/notify       {"title": "Leave now", "text": "Traffic is building", "key": "leave"}
GET    /api/board
```

Python code builds a `lifeops.board.Board(local_kv, send)` and calls its `set_card`, `remove_card`
and `notify` methods. Every change sends the
whole set, so a lost or late message leaves nothing stale; the phone also reads `/api/board`
every 15 minutes while a widget is placed. One push holds under 4 KB.

## Travel times

| Source | Needs | Gives |
|---|---|---|
| OSRM public server (default) | nothing | driving, no live traffic; a demo server for light use |
| TomTom | your key (developer.tomtom.com, has a free tier) | live traffic; car, bike, walk |
| Google Routes | your Google Cloud key, Routes API on, billing | live traffic; also transit |
| Typed by hand | nothing | the minutes you write on the block; no network |

No key is shipped. A typed key is kept in the app's encrypted store. Places and fetched
results are left out of backups.

## When it updates

An exact alarm fires at the next time a time or event condition can change. A 15-minute job
covers what no clock announces (place, tasks, habits, weather, scripts). Travel times are read
again every 10 to 15 minutes while shown, and hidden after 45. The ↻ button reads them now.

Widgets that use your place need location allowed "all the time".

Weather comes from the US National Weather Service, so it covers the US only.
