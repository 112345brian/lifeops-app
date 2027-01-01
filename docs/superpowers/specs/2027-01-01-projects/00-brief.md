# Projects in LifeOps: shared brief

Status: draft for the owner's review. Nothing here is approved or built.

## Request (owner's words)

"you know how there are stuff like trello and jira and github projects? i want
lifeops to also be able to support those capabilites but for an individual. like
we should be able ot have the robust options for that. ... think about what
should be desktop only or mobile app only."

## What it is for

One person running several larger efforts (coursework, job search, software
side projects, home) alongside everyday tasks, without a second app. "Robust"
means real depth, not a toy checklist. "For an individual" means no assignees,
teams, permissions, comments between people, story-point ceremonies or
admin-configured workflows.

## Facts about today (verify in code before relying on them)

- Tasks: `OwnedTaskEntity` (Room, version 14) and `SyncTask` in
  `android/shared/.../sync/TaskOps.kt`, synced through Firestore. Older devices
  must keep working when fields are added.
- Already there: tags (replaced lists), priority (-1..2), deadlines, earliest
  start, "waits for" dependencies, recurrence, notes, attachments, steps and
  item sets inside a task, time logging, estimates, scheduling hours, manual
  ordering, task search and views, MCP server, LifeScript rules, feeds.
- The scheduler (`shared/.../scheduling`) orders work and checks deadline fit.
- The phone is the only automatic writer. Desktop depends on `shared` only.
- "Board" in the code already means the configurable **widget** board
  (`shared/.../board`). Do not reuse that name for a Kanban view.
- Desktop is Compose (Windows first). Android is the app plus widgets,
  notifications, quick-add, share sheet, voice.

Read `PRODUCT.md`, `android/CLAUDE.md`, `android/desktop/README.md`,
`docs/superpowers/specs/2026-12-26-owned-scheduling-design.md`.

## Fixed vocabulary (use these names)

- **Project**: a named effort that holds tasks. A task is in at most one.
  Tags stay as they are and remain many-per-task.
- **Stage**: a column of a project's workflow (e.g. Backlog, Doing, Done).
- **Kanban view**: tasks as cards in stage columns. Never call it "board".
- **Table view**, **Timeline view**: rows with editable fields; bars over dates.
- **Milestone**: a dated checkpoint inside a project.
- **Subtask**: a full task with a parent. Steps and items stay lightweight and
  inside one task.
- **Saved view**: a stored filter, grouping, sort and layout.

The model spec (`01-model.md`) is the authority on fields and rules.

## Principles

1. A task in a project is still an ordinary task: it is scheduled, reminded,
   shown in widgets and deadline fit like any other.
2. Data is identical on every device. "Desktop only" or "mobile only" is about
   which surface offers an interaction, never which data is kept.
3. Projects are optional. Someone who never makes one sees no new clutter.
4. Missed habits stay owed; existing capabilities are never removed.
5. No new paid services, no AI requirement.

## Rules for spec writers

Write only your own file in this folder. Change no code, run no builds, commit
nothing. Give each feature a priority (P1 first release, P2, P3), a platform
call (both / desktop only / mobile only) with a one-line reason, and acceptance
criteria someone could test. Mark anything only the owner can decide under
"Open questions". Be concise: a feature that needs one line gets one line.
