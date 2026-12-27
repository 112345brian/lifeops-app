# LifeOps desktop

Run the window with `./gradlew :desktop:run` from `android/`.

## Tasks shared with the phone

Phone-local tasks travel through the folder that holds the snapshot file
(default `~/MEGA/lifeops`). Choose that folder under Settings on the phone.
Each device writes its own `tasks-ops-<id>.jsonl` there and reads all of them.
Do not edit or delete these files.

- A delete is final. For other edits of the same field, the later one wins.
- The phone syncs when the app is open and on each background refresh. Its edits
  are timed when they sync.
- Gym logs and routines are not synced.

## MCP server (Claude Code, Claude Desktop)

Lets Claude list, add, complete and edit these tasks, and check deadlines. It
speaks over stdin/stdout, opens no port, never calls FlowSavvy, and runs only
when a client you configured starts it.

1. Build it, from `android/` (JDK 17). Repeat after updating; close Claude first,
   since a running server holds the jars.

       ./gradlew :desktop:mcpInstall

2. Register it. Replace `JDK` with your JDK 17 folder and `REPO` with this
   repository's folder, using forward slashes.

   Claude Code:

       claude mcp add --scope user lifeops -- "JDK/bin/java" -cp "REPO/android/desktop/build/mcp/lib/*" com.lifeops.desktop.McpServerKt

   Claude Desktop, in `claude_desktop_config.json` (Settings, Developer, Edit Config):

   ```json
   {
     "mcpServers": {
       "lifeops": {
         "command": "JDK/bin/java",
         "args": ["-cp", "REPO/android/desktop/build/mcp/lib/*", "com.lifeops.desktop.McpServerKt"]
       }
     }
   }
   ```

3. Restart the client. Tools: `list_tasks`, `add_task`, `complete_task`,
   `edit_task`, `deadline_fit`.

It uses the desktop app's settings for the folder and hours a day. To point it
elsewhere, append `--sync-dir <folder>` and `--state-dir <folder>`.

`build/` is removed by `./gradlew clean`; run step 1 again afterwards.
