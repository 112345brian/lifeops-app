# Swarm plan

Paths: `S:` = `android/shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/`, `A:` = `android/app/src/main/kotlin/com/lifeops/briefing/`, `D:` = `android/desktop/src/main/kotlin/com/lifeops/desktop/`.

## 1. Seams the scaffolder cuts now

| # | Seam | Then owned by |
|---|------|---------------|
| 1 | All new `SyncTask` / `OwnedTaskEntity` / `TaskOps` / Room fields (v15 to v16), including zero-estimate flag, waiting-on, created/completed times, and a reminders field for #38. `partsJson` already means duration parts, so pick a different name for child parts. | scaffolder only |
| 2 | `S:tasks/Parts.kt`: rules for parts, loops, counted once, "open parts?" on finish and delete. | #23 |
| 3 | `S:scheduling/PartsPlanning.kt`: one hook that `Feasibility`/`DayPlan` call (identity in the fake). | #24 |
| 4 | `S:views/TaskFilter.kt`: filter, group, sort, saved views. Do not grow `S:ui/TaskList.kt` (`TaskView`). | #25 |
| 5 | `parseQuickAdd(line, now, wholes = emptyList())` plus a "part of" result field, passed at every call site now (`A:ui/TaskEditor.kt`, `D:TaskForm.kt`, `D:McpServer.kt`, `S:voice/VoiceCommand.kt`, `S:Suggestions.kt`, `A:ui/ShareActivity.kt`). | #30 edits only `QuickAdd.kt` |
| 6 | `D:McpParts.kt`: parts/waits-for/waiting-on argument parsing, schema and output fields, called once from `McpServer`. | #32 |
| 7 | `D:PartsPage.kt`, `D:TablePage.kt` stubs, with `Page` entry, routing and "open task with parts" already wired in `D:DesktopApp.kt`. | #27, #28 |
| 8 | `A:ui/PhonePartsScreen.kt` stub, route `parts/{id}` in `A:ui/MainActivity.kt`, entry point in `LocalTasksScreen`. | #29 |
| 9 | `S:ui/PartsSection.kt` stub composable, called from `A:ui/TaskPanel.kt` and the desktop task form. | #29 |

## 2. Issues: write sets

"Reads" is everything else. Each worker also owns new test files for its sources and its own changelog fragment.

| Issues (one worker) | Owns | Needs |
|---|---|---|
| #23 | `S:tasks/{Parts,Subtasks,TaskRules,Progress}.kt`, `S:availability/Dependencies.kt` | scaffold |
| #24 | `S:scheduling/{PartsPlanning,Feasibility,DayPlan,TaskDue,TaskFits}.kt`, `S:availability/Availability.kt`, `S:calendar/{CalendarPlan,StandingPlan}.kt` | scaffold (#23 fake) |
| #25 | `S:views/*`; wave 2: adopt it in `LocalTasksScreen`, `D:TasksPage`, `S:ui/TaskList.kt`, `list_tasks` in `D:McpServer` | scaffold |
| #32 | `D:{McpParts,McpServer,Feeds}.kt`, `docs/intake.md` | scaffold |
| #14 #20 #30 | `S:voice/VoiceCommand.kt`, `S:tasks/QuickAdd.kt`, `A:VoiceActions.kt`, `A:ui/{ShareActivity,SharedTask}.kt` | scaffold |
| #6 #7 #10, #18 (phone) | `A:ui/TodayScreen.kt`, `S:ui/{TodayComponents,TodayLogic,CostUi}.kt`, `S:Tonight.kt`, `A:TonightNotice.kt` | none |
| #16, #18 (computer) | `D:{DesktopApp,Shortcuts}.kt` | scaffold seam 7 merged |
| #4 #8 #17 | `S:ui/{CalendarBoard,CalendarGrid,TaskEditorParts}.kt`, `S:calendar/NewEvent.kt`, `A:ui/{CalendarScreen,LocalTasksScreen,AddedNotice}.kt`, `D:{CalendarPage,TasksPage}.kt` | scaffold seam 8 merged |
| #5 #9 #19 | `A:ui/{TaskEditor,TaskPanel,TaskEditorHost,PhoneBreakdown}.kt`, `S:ui/{WaysOut,Breakdown,BreakdownPanel}.kt` | scaffold seams 5, 9 merged |
| #11 #12 #13 | `A:ui/{MainActivity,SetupScreen}.kt`, `A:FirstRun.kt` | #13 needs a device |
| #15 #21 | `A:ui/RoutineScreens.kt`, `S:ui/{RoutineCard,SwipeRow}.kt`, `S:RoutineSummary.kt`, `D:RoutineForm.kt` | none |
| #38 | `A:{DeadlineReminders,ReminderMoments,Reminders,ReminderOutputs}.kt`, `A:ui/{SettingsAlerts,SettingsPages}.kt`, `AndroidManifest.xml` | field from seam 1 |
| #26 | throwaway spike dir, `android/desktop/build.gradle.kts`, verdict doc | **build** |
| #27 | `D:PartsPage.kt` | #24, #25, #26 |
| #28 | `D:TablePage.kt` | #25 |
| #29 | `A:ui/PhonePartsScreen.kt`, `S:ui/PartsSection.kt` | #24, #25 |
| #37 | new `S:io/*`, new `D:ImportExport.kt`; one menu line in `D:DesktopSettingsPage.kt` | #23 |
| #39 | `S:LifeScript.kt`, `S:rules/*`, `A:rules/*`, new `A:PartsAutomations.kt`, `A:ui/RulesScreen.kt`, `AndroidManifest.xml` | #24, after #38 |
| #31 | new `A:{WidgetParts,PartsReminders}.kt`, `AndroidManifest.xml`, `res/xml`, `strings.xml` | #29, after #38/#39; **real launcher** |
| #34 | new `D:TimelinePage.kt`, nav lines in `D:DesktopApp.kt` | #27, #24 |
| #36 | new `S:reports/*`, new `D:ReportsPage.kt`, nav lines in `D:DesktopApp.kt` | #24, #27 |
| #35 | `S:views/*`, `D:{PartsPage,TablePage,TasksPage}.kt`, phone parts screen | #27, #29, #33 |

## 3. Waves

- **0:** scaffolder (#22 and seams). Merge before anyone branches.
- **1:** #23; #24; #25; #32; #14+20+30; #6+7+10+18p; #16+18d; #4+8+17; #5+9+19; #11+12+13; #15+21; #38. Plus #26 (needs a build, so in the build session or run alone).
- **2** (branch from merged, built wave 1): #27, #28, #29, #25-adoption, #37, #39.
- **3:** #31, then #34 and #36 (both add nav lines in `DesktopApp`: same worker, or merge one before the other starts), then #35.
- **Design approval first, no code:** #42, #33, #43. #42 will rewrite the #15+21 and #38 files, so it starts after them.
- **Not dispatched:** #40 (split first), #41 (tracking).

## 4. Rules for every worker brief

1. Branch from the scaffold merge commit, own worktree. Edit only owned files. Need another file or a different interface: stop and report, do not reshape it.
2. No Gradle, no builds, no test runs. Write the tests anyway.
3. Check the issue against current code first: the critiques (#4 to #21) are from 6c2bb6a and master is far ahead. Report what is already done instead of redoing it.
4. No changes to `SyncTask`, `TaskOps`, entities, DAOs, `LifeOpsDatabase` (version or migration), ports or fakes. Report the field you need.
5. Changelog: one new file `changelog.d/+issue<N>-<slug>.<feature|fix|misc>.md`. Never edit `CHANGELOG.md` or `VERSION`.
6. UI strings stay inline in Kotlin. `strings.xml`, `AndroidManifest.xml`, `res/xml` and Gradle files only if listed as owned.
7. Tests go in new files named for the issue or owned source. Do not edit shared fakes or another worker's tests; report a test your change will break.
8. Before changing a shared signature, grep all callers (global CLAUDE.md). A new parameter needs a default; no renames, moves, import re-sorting or reformatting.
9. Commit in the worktree, do not merge or push. Report files touched, unverified points, and compile risks.

## Merge order (build session)

#23, #24, #25, #32, quick add, then screens, then #38; check after each.

## Already elsewhere

No unmerged branch implements an open issue. `sleepytoken/2026-12-30-resolve-lifeops-form-integration` holds unmerged "building" commits over the task editor, panel, desktop TasksPage and McpServer (an older take on the task form, with build caches committed): do not merge it. Partly on master already: #4 (event start/end pickers exist), #7 (Today has an add button; "Not synced yet" remains), #8 (phone added notice), #16 (desktop Today has an add button; no shortcut hint), #10 (budget on Today; check the window gating).

## Widget redesign (outside the waves)

Branches `swarm/widgets-a`, `-b`, `-c` from `efdb6b0e`. A: WidgetHeader, WidgetLists, AddTask, CompleteTaskAction, WidgetNudges, WidgetLayout, WidgetHeights. B: WidgetTiles, WidgetStats, WidgetGym, WidgetSocial, `S:ui/Presentation.kt`. C: BriefingWidget, WidgetCombo, WidgetComboLayout, WidgetWeather, WidgetTonight, board/BoardWidget, widget res. `WidgetPreview.kt` is unassigned until they merge.

- No file in `efdb6b0e` overlaps the scaffold's changes.
- #6+7+10+18 reads `S:ui/Presentation.kt` (`TodayScreen`, `TodayComponents`): B keeps signatures. `S:Tonight.kt` stays with #10; C reads it, and #10 keeps `tonight()` source compatible.
- #21: no overlap.
- #31 and #35-onward widget work start after the widget branches merge. #38/#39 own `AndroidManifest.xml`; C reports any manifest change.
- #23 "ask about open parts on finish" must cover `CompleteTaskAction` (A's until merged).
- `BriefingWidgetTest.kt` has no single owner among A, B, C: add new test files instead.
