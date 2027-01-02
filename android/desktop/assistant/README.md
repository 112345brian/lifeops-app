# Daily planning session

A new Claude Code session each day on the home computer, loaded with your context file and reachable from the phone through Remote Control. Uses your Claude subscription.

## Setup

Needs PowerShell 7 and Claude Code 2.1.299 or later, signed in with your subscription (not an API key). Run from the main checkout, not a `.claude\worktrees` copy.

1. Copy `config.example.json` to `%LOCALAPPDATA%\LifeOps\assistant\config.json`. Task tools work once you run `./gradlew :desktop:mcpInstall` from `android/` (or set `lifeopsMcpServer`).
2. `pwsh -File Start-Assistant.ps1 -DryRun` creates the context file and prints the command.
3. Fill in the Facts section of the context file (`~\MEGA` or `~\Documents\MEGA`, under `lifeops\assistant-context.md`).
4. `pwsh -File Start-Assistant.ps1` once by hand. Accept the folder trust and Remote Control prompts, then check the session shows in the Claude app and `/mcp` lists lifeops.
5. `pwsh -File Register-DailyTask.ps1 -At 07:00` (try `-WhatIf` first; `-Wake` wakes the computer from sleep).

Remove with `Unregister-ScheduledTask -TaskName 'LifeOps assistant'`.

## What needs the computer

- On, awake, online and **logged in** (a locked screen is fine). Sleep, shutdown or closing the window ends phone access.
- A missed start runs when the computer is next available; logging in also starts or resumes today's session.

## How the day works

- Running the launcher again the same day does nothing if the session is open, or resumes it if it was closed.
- A new day closes the earlier session the launcher started (`closePreviousDays`).
- The session writes `handoff.md`; a hook merges it into the context file after each reply. Only the text between the handoff markers changes. Three days and 4000 characters are kept.
- The last 14 versions of the context file are in `%LOCALAPPDATA%\LifeOps\assistant\backups`.
- A damaged, empty or missing context file is never overwritten. Errors are in `launcher.log` in the same folder.

## Permissions

- Shell tools are refused. Any tool that is not a read asks first (on the phone too), except writing the handoff.
- The LifeOps read tools (`get_context`, `list_tasks`, `deadline_fit`, `list_events`, `task_stats`) never ask.
- Your global Claude settings, plugins and MCP servers are not loaded or changed (`useUserSettings`).
- FlowSavvy, YNAB and other claude.ai connectors are off. `"claudeAiConnectors": true` turns them on; writes still ask.

## Watcher

A background program, without a window, that looks for new, changed or removed tasks and calendar events and works out what still fits. Off until you turn it on. The arithmetic (what is late, today's plan) never uses Claude.

### Turn it on

1. Set up phone sync (`..\README.md`), then `./gradlew :desktop:mcpInstall` from `android/`. Close the watcher before building again; it holds the jars.
2. Copy `watcher.example.json` to `%LOCALAPPDATA%\LifeOps\assistant\watcher.json` and set `"enabled": true`. Leave `"judge": false` to try the arithmetic alone.
3. Dry run, from `android\desktop` (no network, no Claude, nothing kept):
   `java -cp "build\mcp\lib\*" com.lifeops.desktop.WatcherMainKt --dry-run`
4. Set `"judge": true` to let it ask Claude. To have worksheets rated, list their folders: `"worksheetFolders": ["C:/Users/you/Documents/worksheets"]`. Full paths on a drive; subfolders count. The default is none, since a task's sheet path can be written by anyone with the sync key.
5. Optional: `pwsh -File Register-Watcher.ps1` (try `-WhatIf` first) creates a per-user scheduled task that starts it at each Windows logon, so it comes back after a reboot. Nothing registers it for you. Run from the main checkout, after the build. Start it at once with `Start-ScheduledTask 'LifeOps watcher'`.

Stop: `"enabled": false` (it exits at its next poll). Undo the logon start with `pwsh -File Register-Watcher.ps1 -Remove`.

A request that could not be answered says what to do in one line; details are in `watcher.log` and `%LOCALAPPDATA%\LifeOps\assistant\judgment.log`.

### Money on the phone

For a phone with no YNAB token. With `"judge": true` the watcher asks Claude, on this computer, to call the YNAB connector's `list_current_month`, every `"moneyHours"` (4; 0 is never). The phone gets the category balances, picks your spending categories and does the sums itself, and shows their age. With a token the phone ignores all this.

The run may call that one tool: no built-in tools, no user settings, every YNAB write denied by name and by a hook ([`Money.psm1`](Money.psm1)). It reads your default YNAB plan. Without a signed-in connector nothing is sent, and a phone with neither shows no money anywhere.

### Push to the phone (optional)

Without this the phone catches up when opened, every 30 seconds while on screen, and at its background tick. With it, the computer wakes the closed app after it changes a task or has an answer.

1. [Firebase console](https://console.firebase.google.com), the app's project, gear, **Project settings**, **Service accounts**, **Generate new private key**. It downloads a JSON file.
2. Save it as `%LOCALAPPDATA%\LifeOps\assistant-keys\fcm-service-account.json` (with `LIFEOPS_ASSISTANT_DIR` set, that folder's name plus `-keys`). A key saved in the old place, beside `watcher.json`, is moved there when the watcher starts. The first push encrypts that file for this Windows user; to change keys, save a newly downloaded file over it. That key can administer the whole Firebase project: keep it there only, never in the repository or a synced folder. To revoke it, delete the key in the same console page (or Google Cloud, IAM, Service accounts).
3. If pushes do not arrive, in the Google Cloud console enable **Firebase Cloud Messaging API** for the project.
4. Restart the watcher, the desktop window and Claude. Open the app on the phone once, so it can tell the computer where to push.

The push holds only "sync"; no task text goes through it. An answer is high priority and notifies; other changes are normal priority and may wait while the phone dozes. No new Firebase rules are needed, and messaging is free.

With the app closed the phone also works on its own: it sets one local alarm for the next moment a task turns tight or short, a deadline is a day away or passes, or the next morning at 8 (routines), with no server or network. Force-stopping the app cancels alarms and pushes until it is opened again, and a battery saver that restricts the app can delay them.

### When it asks Claude

Only for these, each once:

- A task became short, and two or more tasks of the same lowest priority could make room. With only one such task, the answer is arithmetic.
- A new task whose estimate is only guessed, of a kind with fewer than three timed tasks.
- A task with unrated steps or items and a worksheet: a file on this computer (pdf, txt, md, tex, png, jpg, up to 20 MB) inside a folder listed in `worksheetFolders` (below). Links and network paths are not rated automatically, since that would take a network tool; ask in the daily session.

It looks every `pollSeconds` (30). A question waits `batchMinutes` (10) so that several changes make one message, and is dropped if it answers itself. At most `maxCallsPerDay` (4) calls. A call that fails is not repeated; one that could not start waits.

### Ask Claude

"Ask Claude" on the phone (Today for the whole plan, or on a task) and on the desktop (Today, or on a task) asks again however often it was asked before. It does not wait for a batch and has its own cap, `maxManualPerDay` (10). It needs `"judge": true` and the watcher running. About a task with a worksheet and unfinished items, it rates them again. An answer is one line of at most 40 characters saying which task wins and what can slip. About the plan as a whole, Claude is asked only when a task is short or tight and something else could give way; otherwise the answer is "Nothing competes".

The line under the button says what became of it: asking, looking, the answer, or why not (turned off, limit reached, task gone). With nothing from the computer for 2 minutes it says the computer is off or the watcher is not running; a request seen more than an hour late is refused rather than answered out of date. The phone needs no new Firebase rules: the request is one more line among the task changes. The phone only sees the answer while the app is open, or at its next background tick.

Lateness and today's plan are plain arithmetic and are recomputed as you look; they need no request.

### Break down a task

"Break down" on a task (phone or desktop) asks Claude on this computer for steps, or problem items, each with a time and a one-line reason, plus questions when the brief is unclear. Nothing changes until you press Accept; you can edit or remove lines first. Accepted steps are ordinary steps, so the time they really take corrects later estimates, and a number you change counts as yours.

Attach files (PDF, images, text, Markdown, LaTeX, CSV, Word `.docx`, `.odt`; 10 MB a file, 30 MB and 20 attachments a task), links and notes: on the phone with "Attach" or the share sheet, on the desktop with "Add file" or by dropping onto the task. It needs `"judge": true`, the watcher running and counts towards `maxManualPerDay`. Adding or removing an attachment on a task that already has a proposal asks again by itself, two minutes after the last change.

- The run sees copies of that task's files, alone in a temporary folder, and may only `Read` them. It has no task tools, no web, no context file and no session. Its reply can only become a proposal for that task.
- It is also sent the task's title, due date and steps, the links and notes, and up to 15 finished pieces of work of the same kind with their real times.
- Links are stored and shown to Claude as text. Nothing opens them.
- **Stored unencrypted:** files, links, notes and proposals in `%APPDATA%\LifeOps\tasks` (`attachments` folder and `attachments.json`); on the phone in the app's private storage until sent; in Firestore, where file chunks stay until this computer has them, and links and notes stay among the task changes until the sync key is replaced. In Firestore they are encrypted with the sync key's secret; with a key made before that, anyone with the key, or access to the Firebase project, can read them.
- With the computer off, a phone's files wait in Firestore and the request says so after 2 minutes. A request the computer sees within a day is still answered.

### What it may do

- The message goes into today's session (`claude -p --resume`), or starts it. If that session is open, a copy is asked instead and nothing is written to it, so the answer is not in the open chat.
- The run can call `get_context`, `list_tasks`, `deadline_fit`, `list_events` and `task_stats`. No shell, web, FlowSavvy, YNAB or other task changes.
- For a task asked about for its estimate it may also call `set_estimate`, on that task only. Your own numbers are never replaced.
- A guard hook checks every tool call. If it cannot run or times out, the call is refused; `set_estimate` and `rate_items` have no allow rule of their own, so only the hook lets them through.
- `@path` in the message attaches nothing, and a task id with `@` or hidden characters gets no grant.
- A worksheet is rated in a run of its own: a copy of that one file is put alone in a new temporary folder, which is the run's only working directory (`--restricted` keeps the file tools inside it), and a hook allows `Read` of exactly that copy and `rate_items` on that task. The run gets no context file, is not kept in today's session, and the folder is deleted afterwards. The worksheet is treated as untrusted data.
- Task and event titles are sent as data, marked as not to be obeyed. When the session was not open, the message and answer stay in today's conversation.
- The answer is a suggestion: shown on the desktop's Today page for a day, and as a phone notification at the phone's next background tick (needs a placed widget). Nothing acts on it. All of them are in `%APPDATA%\LifeOps\tasks\suggestions.jsonl`; `watcher.log` is beside it.

### Cost

- Polling uses no Claude usage. Firestore, of 50,000 reads a day free: each look is two reads (a query, billed one read even when empty, and the phone's snapshot), so about 5,800 a day at 30 seconds around the clock; an open desktop window about 1,700; the phone on screen 2 a minute at most, under 2,000 even at 16 hours; its background ticks about 100. Together under 10,000, a fifth of the free allowance. Writes are only changes and answers, of 20,000 free.
- Each question is one run on your subscription, at most 4 a day. It sends today's whole conversation and your context file (up to 12,000 characters), then usually one or two tool calls, so it costs more late in a long session. `"model"` picks a cheaper model; `""` is your default.

## Tests

`pwsh -File tests\Run-Tests.ps1` (does not start Claude).
