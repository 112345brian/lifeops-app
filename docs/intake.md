# Feeding LifeOps from another program

A program does its own fetching, in any language, and hands LifeOps tasks and
calendar events. The door is the desktop app's MCP server: a script starts it,
writes one JSON line per request to its input and reads one line per answer. No
handshake, port or token is needed; only programs you run can reach it.

Build it once, as in [the desktop README](../android/desktop/README.md#mcp-server-claude-code-claude-desktop).

## One call

PowerShell 7, with `JDK` and `REPO` replaced:

```powershell
'{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"feed_upsert","arguments":{"source":"canvas","items":[{"id":"assignment-81","title":"Problem set 3","due":"2027-01-10T23:59:00Z","list":"Stats"},{"kind":"event","id":"office-hours","title":"Office hours","start":"2027-01-06 15:00","minutes":60,"repeat":"weekly"}]}}}' | & "JDK/bin/java" -cp "REPO/android/desktop/build/mcp/lib/*" com.lifeops.desktop.McpServerKt
```

The answer's `result.content[0].text` is JSON:

```json
{"results":[{"kind":"task","id":"assignment-81","result":"added"},{"kind":"event","id":"office-hours","result":"added"}]}
```

`result.isError` is true when nothing was changed, with the reason as text.

## Tools

| Tool | Arguments |
|---|---|
| `feed_upsert` | `source`, `items` |
| `feed_list` | `source` (leave out for the source names) |
| `feed_remove` | `source`, and optionally `kind` and `ids` |

`source` is your program's name (`a-z 0-9 - _`). `id` is your own id: the same
work keeps the same one.

| Item | Fields |
|---|---|
| task (`kind` left out) | `id`, `title`, `due`, `available_from`, `minutes`, `priority`, `list`, `notes`, `parts`, `parts_in_order`, `waits_for`, `waiting_on`, `check_again` |
| event (`kind: "event"`) | `id`, `title`, `start`, `end` or `minutes`, `all_day`, `days`, `location`, `repeat`, `travel_before_minutes`, `travel_after_minutes`, `busy`, `calendar` |

Times are local (`2027-01-10 17:00`) or carry an offset (`...Z`, `-08:00`).
A task field you leave out is not touched; an empty text removes it. An event is
sent whole: give every field each time.

## Parts, waits-for and waiting-on

There is no project tool: a project is a task with parts.

- `parts`: your ids of the tasks that are this one's parts, first to last. It
  cannot be finished before them. `parts_in_order: true` makes each wait for the
  one before.
- `waits_for`: your ids of the tasks to finish first.
- `waiting_on`: free text for something outside the list, such as `the
  registrar's reply`. `check_again` (a date, or date and time) says when to ask
  about it again.

```json
{"source":"canvas","items":[
  {"id":"essay","title":"Essay","parts":["outline","draft"],"parts_in_order":true},
  {"id":"outline","title":"Outline"},
  {"id":"draft","title":"Draft","waiting_on":"feedback","check_again":"2027-01-08"}
]}
```

An id must be one you send in the same call or sent before; one the user has
since deleted is passed over. A link that would make a loop refuses the whole
call. `parts` and `waits_for` are your complete list: one you leave out later is
unlinked, `[]` unlinks all of yours. Links the user added stay, and one the user
removed is not put back.

The same things on the other tools, by task id from `list_tasks`:

| Tool | Arguments |
|---|---|
| `add_task`, `edit_task` | `parts` (replaces all of them), `parts_in_order`, `waits_for`, `waiting_on`, `check_again` |
| `list_tasks` | `part_of` (a task id), `waits_for` (a task id), `waiting_on` (`true`) |

`list_tasks` reports `parts`, `parts_in_order`, `part_of`, `waits_for`,
`waiting_on`, `check_again` and `blocked_by` where a task has them.

## What stays the user's

- A finished task is not changed or reopened. A deleted task or event is not made
  again.
- A task field changed by hand keeps the user's value; the other fields still
  update. On an event this goes by group: title, time, location, busy, travel.
- `feed_remove` takes away what the source put there, finished tasks and
  hand-edited ones included.

## Events

Only the phone writes its calendar, so events travel there with the usual sync
and need the phone's calendar turned on in LifeOps. The computer does not hear
back: `feed_list` shows what was sent. A new event goes into `calendar`, or the
first calendar the phone lets the computer add to, and stays there.
