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

## Writing it on the computer

In the desktop app, Settings > Phone widgets > Edit file opens `widgets.yaml` (in
`%APPDATA%\LifeOps\tasks`). It holds a list of boards with the keys of the JSON above:

```yaml
boards:
  - name: My day
    scenes:
      - name: Morning
        when: {type: time, from: "05:00", to: "11:00"}
        blocks:
          - {type: weather}
          - {type: calendar, hours: 12}
      - name: The rest
        blocks:
          - {type: tasks}
```

- It is sent at the next sync, and only with an encrypted sync key.
- A file with a mistake, including a key nothing reads, is not sent; the settings page says what
  is wrong and the phone keeps what it had.
- While the file has boards, the phone shows them and does not edit them. Empty the file to go
  back to the boards made on the phone.
- Places and travel-time keys are still set on the phone.

Hours that cross midnight keep the day they began on: Friday with 22:00 to 02:00 is Friday night.

## Block types

`weather`, `commute`, `calendar`, `tasks`, `habits`, `news`, `text`, `pushed` and `script`,
plus `agenda` (today's events and tasks in one list, `count`), `money` (left to spend), `gym`
(sessions against the target) and `comingUp` (the computer's pick of events ahead, `count`).
`money`, `gym` and `comingUp` draw nothing when there is no figure or event.

## Today

The Today screen is a board too. **Edit Today**, at the foot of the screen, switches its parts on
and off, orders them, adds and removes blocks, and sets when each shows. The yellow sign stays on
top. Only the phone keeps this board: `widgets.yaml` does not change it, and the desktop shows the
default.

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
