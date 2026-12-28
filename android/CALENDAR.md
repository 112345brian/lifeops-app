# Calendar: FlowSavvy behaviour checklist

Source: FlowSavvy's help center, changelog, blog and store screenshots, read 2026-12-27.
The signed-in web app was not viewed, so details the docs do not give are marked *assumed*.
Status: `[x]` built, `[ ]` not built, `[~]` partly.

## Views and navigation
- [ ] Day view
- [ ] 3-day view
- [ ] 7-day rolling view (starts today)
- [ ] Week view (starts on the week's first day)
- [ ] Month picker first in the header, then previous / Today / next
- [ ] Arrows move one day; shift+click one week; week view always moves a week
- [ ] Swipe / horizontal scroll moves the calendar
- [ ] Left/right keys (shift: week), `c` new task
- [ ] Zoom the hour height (ctrl/cmd + scroll; pinch on phone)
- [ ] Search (ctrl+k)
- Month view: FlowSavvy has none. Agenda view: FlowSavvy has none (its list views are the Tasks page).

## Grid
- [ ] Hour gutter, day headers, today circled
- [ ] Now line
- [ ] All-day row
- [ ] Multi-day and past-midnight items split across days
- [ ] Overlapping items side by side
- [ ] Scheduling hours shading *(not seen in FlowSavvy; asked for)*
- [ ] Off-screen hints for items above or below the view

## Blocks
- [ ] Events in their calendar's colour, stripe + tinted fill, title and time range
- [ ] Tasks with a checkbox; tick completes
- [ ] Smart colour: green on time, orange close to due, red past due
- [ ] A task's own colour overrides
- [ ] List colour instead of smart colour (setting)
- [ ] Completed tasks stay on the calendar, with a show/hide setting

## Creating and editing
- [ ] Tap an empty slot to create an event or fixed task
- [ ] Drag on empty grid to set the length of a new item
- [ ] + button
- [ ] Tap a block: details, with actions
- [ ] Drag to move
- [ ] Drag the edge to resize
- [ ] Fixed task dragged: moves, stays fixed
- [ ] Auto task dragged later today: postpone until that time, or lock
- [ ] Auto task dragged to a later day: postpone until that date, or lock
- [ ] Auto task dragged to an earlier day: schedule by that date, or lock
- [ ] Auto task dragged into the past: lock only
- [ ] Lock / unlock (auto-schedule off/on) from the block
- [ ] Delete from the block, right click, delete key
- [ ] Multi-select

## Scheduling
- [ ] Tasks fill free time in their scheduling hours
- [ ] Long tasks split around events (whole-block tasks do not)
- [ ] Minimum block length, buffers, dependencies, priority, "can be started"
- [ ] Reschedules when tasks, events or hours change; not just because time passed
- [ ] Recalculate button
- [ ] Past and started blocks stay put ("Lock started time blocks")
- [ ] Busy / free events; all-day events
- [ ] Says which tasks could not be fitted
- [ ] Date overrides for scheduling hours, days off

## Filters and recurring
- [ ] Show / hide calendars
- [ ] Show / hide lists
- [ ] Repeating events
- [ ] Repeating tasks show every coming occurrence
- [ ] Edit "this one" or "all" of a repeating event

## Phone calendar safety (this app)
- [ ] Every write to a device calendar is confirmed first
- [ ] Read-only calendars cannot be dragged
