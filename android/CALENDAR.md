# Calendar: FlowSavvy behaviour checklist

Source: FlowSavvy's help center, changelog, blog and store screenshots, read 2026-12-27.
The signed-in web app was not viewed, so details the docs do not give are marked *assumed*.
Status: `[x]` built, `[ ]` not built, `[~]` partly.

## Views and navigation
- [x] Day view
- [x] 3-day view
- [x] 4-day view
- [x] 7-day rolling view (starts today)
- [x] Week view (starts on the week's first day) : first day follows the locale
- [x] Month picker first in the header, then previous / Today / next, late triangle, view choice, Recalculate : on the phone the show/hide filters are in the view menu and + is a round button at the bottom
- [x] Arrows move one day; shift+click one week (four days in 4-day view); week view always moves a week
- [x] Swipe / horizontal scroll moves the calendar : finger, trackpad and middle-button drag move it continuously and it settles on a day (a week in week view); a wheel notch or shift+wheel steps one
- [x] Left/right keys (shift: week), `c` new task : also `t` for today
- [x] Zoom the hour height (ctrl/cmd + scroll; pinch on phone) : pinch not tried on a device
- [ ] Search (ctrl+k)
- Month view: FlowSavvy has none. Agenda view: FlowSavvy has none (its list views are the Tasks page).

## Grid
- [x] Hour gutter, day headers, today circled
- [x] Red now line
- [x] All-day row
- [x] Multi-day and past-midnight items split across days : items of 24 h or more are bars in the all-day row
- [x] Overlapping items side by side
- [x] Scheduling hours shading *(not seen in FlowSavvy; asked for)* : only when default hours are set
- [x] Off-screen hints for items above or below the view

## Blocks
- [x] Events in their calendar's colour, darker stripe + tinted fill, title and time range
- [x] Tasks with a checkbox; tick completes
- [x] Smart colour: green on time, orange close to due, red past due : orange is fixed at the last 24 h; FlowSavvy makes it a setting
- [x] A task's own colour overrides
- [~] Tag colour instead of smart colour (setting) : always, for tasks on time; no setting
- [x] Completed tasks are grey and struck through
- [~] Completed tasks stay on the calendar, with a show/hide setting : only tasks ticked on the calendar or locked have a time to show

## Creating and editing
- [x] Tap an empty slot to create an event or fixed task : from the computer, the phone writes the event at its next sync
- [x] New events with location, repeat, all day, busy or free
- [x] Travel time before and after an event : kept by the app beside the event, counted as busy
- [x] Drag on empty grid to set the length of a new item
- [x] + button
- [x] Tap a block: details, with actions
- [x] Drag to move
- [x] Drag the edge to resize
- [x] Fixed task dragged: moves, stays fixed
- [x] Auto task dragged later today: postpone until that time, or lock
- [x] Auto task dragged to a later day: postpone until that date, or lock
- [x] Auto task dragged to an earlier day: schedule by that date, or lock
- [x] Auto task dragged into the past: lock only
- [x] Lock / unlock (auto-schedule off/on) from the block
- [x] Delete from the block details, right click and the Del key (the block under the pointer), always confirmed : a repeating task is deleted with its coming occurrences; a repeating device event loses that occurrence only; later-occurrence previews and read-only events cannot be deleted
- [x] Dragged to an earlier day, says when it cannot be finished by then
- [ ] Multi-select

## Scheduling
- [x] Tasks fill free time in their scheduling hours
- [x] Long tasks split around events (whole-block tasks do not)
- [x] Minimum block length, buffers, dependencies, priority, "can be started"
- [x] Reschedules when tasks, events or hours change; not just because time passed
- [x] Recalculate button
- [ ] Past and started blocks stay put ("Lock started time blocks") : automatic blocks are planned from now; past ones are not kept
- [x] Busy / free events; all-day events
- [x] Red triangle with a count: the "could not be scheduled on time" list (title, due date in red, duration) with complete, postpone, ignore, delete and multi-select : postpone moves the due date (without one, when the task can start) *(assumed)*
- [~] Auto-ignore: a task with it on that cannot be on time is left off and shows as "n ignored" on its due day (edit, stop ignoring) until the due time passes : applied by the calendar view only, not by the day schedule or the watcher; the task editor still clears it on a task that does not repeat
- [x] Date overrides for scheduling hours, days off

## Filters and recurring
- [~] Show / hide calendars : phone only; the computer gets the phone's events without calendar names
- [x] Show / hide tags
- [x] Repeating events
- [x] Repeating tasks show every coming occurrence
- [~] Edit "this one" or "all" of a repeating event : this occurrence only

## Phone calendar safety (this app)
- [x] Every write to a device calendar is confirmed first
- [x] Read-only calendars cannot be dragged

## Differences and limits
- Changing a device event covers its time and deleting it. Title and repeat rule are edited in the system calendar (Open).
- All-day events and other people's invitations cannot be dragged.
- The computer shows the phone's events as of the last sync. It can add events and set travel time; it cannot move or delete them.
- Travel time is not drawn on the grid; it shows in the event's details.
- A request the phone cannot do yet (calendar off, no permission) waits there; one for a missing calendar or event is dropped without a message.
- A locked time is stored in the task (`pinnedBlocksJson`); the Tasks day schedule and the computer's plan keep it.
- Not tried on a phone: drag gestures, and writing to or deleting from a real calendar provider.
