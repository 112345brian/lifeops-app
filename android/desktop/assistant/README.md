# Daily planning session

A new Claude Code session each day on the home computer, loaded with your context file and reachable from the phone through Remote Control. Uses your Claude subscription.

## Setup

Needs PowerShell 7 and Claude Code signed in with your subscription (not an API key). Run from the main checkout, not a `.claude\worktrees` copy.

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
- Your global Claude settings, plugins and MCP servers are not loaded or changed (`useUserSettings`).
- FlowSavvy, YNAB and other claude.ai connectors are off. `"claudeAiConnectors": true` turns them on; writes still ask.

## Watcher

A background program, without a window, that looks for new, changed or removed tasks and calendar events and works out what still fits. Off until you turn it on. The arithmetic (what is late, today's plan) never uses Claude.

### Turn it on

1. Set up phone sync (`..\README.md`), then `./gradlew :desktop:mcpInstall` from `android/`. Close the watcher before building again; it holds the jars.
2. Copy `watcher.example.json` to `%LOCALAPPDATA%\LifeOps\assistant\watcher.json` and set `"enabled": true`. Leave `"judge": false` to try the arithmetic alone.
3. Dry run, from `android\desktop` (no network, no Claude, nothing kept):
   `java -cp "build\mcp\lib\*" com.lifeops.desktop.WatcherMainKt --dry-run`
4. Set `"judge": true` to let it ask Claude.
5. `pwsh -File Register-Watcher.ps1` (try `-WhatIf` first) starts it at logon. Run from the main checkout. Start it at once with `Start-ScheduledTask 'LifeOps watcher'`.

Stop: `"enabled": false` (it exits at its next poll). Remove with `Unregister-ScheduledTask -TaskName 'LifeOps watcher'`.

### When it asks Claude

Only for these, each once:

- A task became short, and two or more tasks of the same lowest priority could make room. With only one such task, the answer is arithmetic.
- A new task with no estimate and no learned kind.
- A worksheet with unrated items.

The last two plug into `JudgmentHooks` (`Watcher.kt`). Until estimate learning and rating exist, neither fires: every task is saved with an estimate, and no task reports unrated items.

A question waits `batchMinutes` (10) so that several changes make one message, and is dropped if it answers itself. At most `maxCallsPerDay` (4) calls. A call that fails is not repeated; one that could not start waits.

### What it may do

- The message goes into today's session (`claude -p --resume`), or starts it. If that session is open, a copy is asked instead and nothing is written to it, so the answer is not in the open chat.
- The run can only call `list_tasks`, `deadline_fit` and `list_events`. No shell, files, web, FlowSavvy, YNAB or task changes.
- Task and event titles are sent as data, marked as not to be obeyed. When the session was not open, the message and answer stay in today's conversation.
- The answer is a suggestion: shown on the desktop's Today page for a day, and as a phone notification at the phone's next background tick (needs a placed widget). Nothing acts on it. All of them are in `%APPDATA%\LifeOps\tasks\suggestions.jsonl`; `watcher.log` is beside it.

### Cost

- Polling uses no Claude usage. Firestore: about 600 reads a day at the default 5 minutes, plus about 100 from the phone, of 50,000 free.
- Each question is one run on your subscription, at most 4 a day. It sends today's whole conversation and your context file (up to 12,000 characters), then usually one or two tool calls, so it costs more late in a long session. `"model"` picks a cheaper model; `""` is your default.

## Tests

`pwsh -File tests\Run-Tests.ps1` (does not start Claude).
