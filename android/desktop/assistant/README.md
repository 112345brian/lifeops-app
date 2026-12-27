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

## Tests

`pwsh -File tests\Run-Tests.ps1` (does not start Claude).
