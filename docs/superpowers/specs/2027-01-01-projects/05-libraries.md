# Projects: code libraries

Status: research for the owner's review. Nothing added or built.
Checked 2027-01-01; recheck by 2027-04-01. "Released" is the Maven upload date of
the named version. Fit is judged from published metadata only: no build was run.

## What we have

- Kotlin 2.4.0, Compose Multiplatform 1.12.2 (app also Compose BOM 2025.06.01),
  AGP 9.2.1, Gradle 9.6.1, JVM 17, compileSdk 37, minSdk 26.
- Already used: `sh.calvin.reorderable` 3.1.0, Glance 1.1.1, Room 2.8.4,
  `org.json`, coroutines 1.10.2, quickjs-kt, JNA (desktop).
- No version catalog. No LICENSE file, and the repo is public. Apache/MIT/BSD
  libraries are fine. Do not copy code from AGPL apps (ideas are fine).

## Verdicts

| Need | Verdict |
|---|---|
| Cross-column and sidebar drag | Use `compose-dnd`, after a one-day spike |
| List reordering | Extend: keep `reorderable` |
| Editable table | Write it on `LazyColumn` |
| Timeline with dependency lines | Write it on `Canvas` |
| Report charts | Use Vico |
| Dependency order, critical path | Write it |
| CSV, TSV import | Use a CSV library (desktop only) |
| Trello, GitHub JSON | Extend: `org.json` |
| Recurrence | Extend `Recurrence.kt` |
| Widgets | Extend: Glance |

## Candidates

All listed targets cover Android and desktop JVM unless said otherwise.

### Drag and drop

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [compose-dnd](https://github.com/MohamedRejeb/compose-dnd) | Apache-2.0 | 1.0.0-alpha02, 2026-10-12 | Built on Compose 1.12.1, Kotlin 2.4.21 (pulls stdlib up a patch). Kanban, auto-scroll, multi-select drag |
| [Reorderable](https://github.com/Calvin-LL/Reorderable) | Apache-2.0 | 3.1.0, 2026-04-20 | In use. Reorders within one lazy list or grid |
| Compose `dragAndDropSource`/`Target` | part of Compose | ours | In use for files. OS-level transfer; no reorder or placeholder |

compose-dnd is an alpha; 0.5.0 (2026-07-08) is the older stable line with a
different API. Spike: desktop mouse drag between two lazy columns and onto a
sidebar row, Esc cancel, sync reload mid-drag (D2 acceptance). The phone needs
none of this: the mobile spec has no cross-column drag.

### Editable table

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [compose-data-table](https://github.com/sproctor/compose-data-table) | Apache-2.0 | 0.11.4, 2025-05-28 | Material 3 table, no cell editing model |
| [compose-table](https://github.com/windedge/compose-table) | MIT | 0.3.0, 2026-03-28 | Small project (55 stars) |
| [LazyTable](https://github.com/oleksandrbalan/lazytable) | Apache-2.0 | 1.10.0, 2025-02-22 | Two-way lazy grid layout only |

D3 needs inline editors, cell focus, nested subtasks, resize and reorder of
columns, and edits that survive a sync reload. None of these supplies that. Use
`LazyColumn` with a shared column-width state; revisit LazyTable if horizontal
scrolling of 2,000 rows stutters.

### Timeline

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [Charty](https://github.com/hi-manshu/Charty) `GanttChart` | Apache-2.0 | 3.2.0, 2026-08-31 | A chart: no dependency lines or bar-end dragging seen in source. Compose/Kotlin fit unverified |

No Compose Gantt library with dependency lines and date dragging was found (web
and GitHub search). Write it: `LazyColumn` rows sharing one horizontal offset,
bars as composables, lines on a `Canvas` overlay.

### Charts

| Library | Licence | Latest stable, released | Fit |
|---|---|---|---|
| [Vico](https://github.com/patrykandpatrick/vico) `com.patrykandpatrick.vico:compose` | Apache-2.0 | 3.4.0, 2026-11-28 | Built on Compose 1.12.2, exactly ours; Kotlin 2.4.21 |
| [KoalaPlot](https://github.com/KoalaPlot/koalaplot-core) | MIT | 0.13.0, 2026-12-07 | Needs Compose 1.13 and Kotlin 2.5; would force an upgrade |
| [ComposeCharts](https://github.com/ehsannarmani/ComposeCharts) | Apache-2.0 | 1.0.0, 2026-07-21 | Compose 1.10.1; fewer chart controls |
| [Lets-Plot Compose](https://github.com/JetBrains/lets-plot-compose) | MIT | 3.2.2, 2026-06-30 | Heavier, statistics oriented; targets unverified |

Vico covers columns and lines, which is all D14 asks. The old
`vico:multiplatform` artifact stops at 2.5.2; use `vico:compose`.

### Dependency order and critical path

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [JGraphT](https://github.com/jgrapht/jgrapht) `jgrapht-core` | EPL-2.0 or LGPL-2.1 | 1.5.3, 2026-04-11 | Plain JVM; Android fit unverified |

`availability/Dependencies.kt` already handles loops. Topological order and a
longest path are about 60 lines. No spec currently asks for critical path.

### Import

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [kotlin-csv](https://github.com/jsoizo/kotlin-csv) `com.jsoizo` | Apache-2.0 | 2.1.1, 2026-12-17 | Kotlin; 2.x Kotlin-version fit unverified |
| [Commons CSV](https://github.com/apache/commons-csv) | Apache-2.0 | 1.14.1, 2025-07-27 | Mature Java; brings commons-io and commons-codec |
| [FastCSV](https://github.com/osiegmar/FastCSV) | MIT | 4.4.1, 2026-11-08 | No dependencies; Java 17+, Android 34+ |

Pick FastCSV if import stays in `desktop` (D16 is desktop only). If it ever
moves to `shared`, use Commons CSV, since our minSdk is 26. It takes a tab
separator, so it reads GitHub Projects' TSV export. The old
`com.github.doyaaaaaken` coordinates stop at 1.10.0 (2024-08-12).

Export facts: [Trello](https://support.atlassian.com/trello/docs/exporting-data-from-trello/)
gives board JSON to any member (CSV is Premium only; the JSON holds only the
latest 1,000 actions). [GitHub Projects](https://docs.github.com/en/issues/planning-and-tracking-with-projects/managing-your-project/exporting-your-projects-data)
exports a view as TSV, which settles the "to verify" in D16.

### Recurrence

| Library | Licence | Latest, released | Fit |
|---|---|---|---|
| [lib-recur](https://github.com/dmfs/lib-recur) | Apache-2.0 | 0.17.1, 2024-04-07 | RRULE only; quiet since 2024 |
| [ical4j](https://github.com/ical4j/ical4j) | BSD-3-Clause | 4.5.2, 2026-12-23 | Whole iCalendar stack; Android fit unverified |

`Recurrence.kt` already does weekdays, month days, positions, end, exceptions
and after-done, which RRULE does not express. Projects adds no new rule.

### Widgets

[Glance](https://developer.android.com/jetpack/androidx/releases/glance),
Apache-2.0, Android only. We are on 1.1.1 (2024-10-16); 1.2.0 (2026-08-26) is
stable. Build the Project widget on what we have and upgrade separately.

## Prior art: features worth adopting

From [Vikunja](https://vikunja.io/features) (AGPL, so features only) and
compose-dnd's sample. Other apps are covered in `04-research.md`.

- Drag over empty space to select several cards, then drag them together
  (compose-dnd does this; the desktop spec has rectangle select as P3, and it
  could move to P1 or P2 if the spike works).
- Columns reorder by dragging their headers (D2 uses a header menu).
- A phone board that auto-scrolls across columns while dragging. The mobile spec
  chose one stage and swipe; keep that unless the owner wants otherwise.
- Already covered by the specs: list, Kanban, Table and Gantt views, saved
  filters, typed quick add, subtask and blocking relations, Trello import.
  Todoist and Microsoft To Do import (Vikunja has both) are not in D16.
- From Charty's Gantt: drag across the chart to read dates in a tooltip.

## If approved

Add `compose-dnd` (desktop), `vico:compose` (desktop), FastCSV (desktop).
Nothing new in `shared` or the phone app.
