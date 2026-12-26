# What similar apps do, and what LifeOps should take from them

Researched 2026-12-26. I did not install or try any of these apps, so nothing
here is a first-hand observation of them. Each source is tagged:

- **[help]** the vendor's help or developer docs
- **[store]** app store listing or marketing page (the vendor's claim)
- **[review]** a user review or third-party article
- **[search]** only seen in a search result summary, page not checked

Claims about LifeOps come from reading the code on `master`, not from running it.

## Do these first

Effort: S is under a day, M is 1-3 days.

| # | Change | Effort | Screen |
|---|--------|--------|--------|
| 1 | Let every routine be marked done, skipped and undone. Today only gym can be logged on the phone: the only history writes are `logGym` and `skipGym`, so partner and friends stay "Not logged yet". | M | Recurring, Today |
| 2 | Make Today work with no widget placed. It reads its data from widget state, so without one it is empty and says to place a widget. | M | Today |
| 3 | Show "updated 12 min ago" on Today, and flag it when old. The widget and the desktop branch already do; the phone app only shows it on System. | S | Today |
| 4 | Fold Attention into Today: tap the status to see the reasons, each with one action (log it, open the task, skip today). Drop the Attention tab. | M | Today, Attention |
| 5 | Put actions on the thing they change. "Log gym" goes on the gym card. "Block today/tomorrow", "Run catchup" and "Open full panel" go in an overflow menu. | S | Today |
| 6 | Widgets place with good defaults and no setup step; add an "Add widget" button in the app. | S | Widget setup |
| 7 | Routines get three states in words (fine, due soon, overdue), sort by urgency, and can be paused. | M | Recurring |
| 8 | Show the next scheduled bill under the money number. | S | Today, widget |

Settings is being redesigned in another session, so it is not ranked here. See
the checklist below.

## By problem

### Today view

- Sunsama runs a guided daily plan with time estimates and a workload counter,
  plus a shutdown step ([help](https://help.sunsama.com/docs/daily-planning-the-basics),
  [store](https://www.sunsama.com/blog/the-official-daily-planning-guide)).
- MyDay pitches one morning view: weather, tasks, next payment, remaining
  budget ([store](https://myday-app.eu/en/); it says Android is still coming).

**Copy** the next payment (#8). **Skip** the planning ritual and workload
counter: FlowSavvy already schedules the day.

### Attention and priority

- Akiflow warns inside the task list and calendar: past due, planned after the
  deadline, or deadline under 4 days away with no plan
  ([help](https://product.akiflow.com/help/articles/2317287-deadline-alerts)).
- Motion collects past-deadline tasks in one box, each with "extend the
  deadline" or "ignore"
  ([search](https://help.usemotion.com/product-and-feature-guides/calendar/tasks/understanding-the-resolve-issues-box)).

**Adapt** both: LifeOps already computes the reasons, so put them on Today and
give each a way out (#4). **Skip** predictive rescheduling.

### Routines and due state

- Loop handles "3 times per week" and lets you check off from the notification
  and widgets ([help](https://github.com/iSoron/uhabits)). A skipped day leaves
  the score and streak unchanged
  ([help](https://github.com/iSoron/uhabits/discussions/689)).
- Streaks completes habits from the widget, with "times per week/month" cadences
  ([store](https://apps.apple.com/us/app/id963034692)).
- Tody rates chores by need: green is not due for a while, red is overdue, and
  seasonal tasks can be paused
  ([review](https://apps.apple.com/us/app/id595339588)).
- Sweepy builds a daily list per household member and puts urgent ones first
  ([store](https://apps.apple.com/us/app/id1498897320)).

**Copy** one-tap done and a skip that does not count against you (#1), and
pause (#7). **Adapt** Tody's colors with words next to them, since color alone
is easy to miss ([help](https://web.dev/articles/offline-ux-design-guidelines),
search). This reopens the two-color choice noted in `RoutineScreens.kt`.
**Skip** points, streak graphs and habit scores.

### Settings and connecting accounts

Android's settings guidelines
([help](https://source.android.com/docs/core/settings/settings-guidelines)) are
a checklist for the redesign in progress:

- Show each setting's current value under its title ("YNAB: connected, synced
  5 min ago").
- Keep 10-15 items or fewer per screen.
- Hide rarely used fields behind "Advanced" once there are at least 3: panel
  URL, FlowSavvy base URL, budget ID.

Also worth doing: a "Test" result per connection, and a list to pick the budget
from instead of typing its ID. **Keep** the pasted YNAB token: YNAB recommends
personal access tokens for reading your own account
([help](https://api.ynab.com/)), so OAuth is not worth building.

### Picking budget categories

YNAB's Android widget lets you select categories: one for the small size, a
scrollable list of any number for the large one
([help](https://support.ynab.com/en_us/ynab-widget-for-mobile-a-guide-HJPEEQYR9)).

**Copy** the pick-from-your-real-categories list, and use the same picker in
Settings and widget setup.

### Widget setup

- Google says to skip the setup screen when a widget has a sensible default, and
  not to treat it like app settings
  ([help](https://developer.android.com/design/ui/mobile/guides/widgets/configuration)).
  The `configuration_optional` feature does this on Android 12+
  ([help](https://developer.android.com/develop/ui/compose/glance/configuration)).
  The LifeOps widgets declare only `reconfigurable`.
- An app can ask the launcher to add its widget with `requestPinAppWidget()`
  ([help](https://developer.android.com/develop/ui/views/appwidgets/discoverability)).
- Todoist's setup asks mainly which view to show and a theme
  ([help](https://todoist.com/help/articles/add-a-todoist-widget-to-your-android-home-screen-632pZA)).

**Copy** all three (#6). **Adapt** the current screen: keep preview and section
toggles up front, move tap targets and font scale into "Advanced".

### Phone and desktop sync

The desktop branch already does the right thing for one user: the phone is the
only writer, a synced folder carries a snapshot, and the desktop shows its age.
**Skip** two-way sync.
