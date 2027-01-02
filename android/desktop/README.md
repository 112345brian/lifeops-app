# LifeOps desktop

Run the window with `./gradlew :desktop:run` from `android/`.

## Sync with the phone

Tasks and a read-only snapshot of the phone travel through Firestore in the
Firebase project the app already uses for push messages. Both sides work offline
and catch up later. Push messages are unaffected.

- A delete is final. For other edits of the same field, the later one wins.
- The phone syncs when the app comes to the front, every 30 seconds while it is
  on screen, when a task changes and on each background refresh. The window syncs every minute and after each change, the
  MCP server on each tool call. The phone's snapshot is read every five minutes (every look by the watcher).
- To have changes noticed with no window open, see the watcher in
  [`assistant/README.md`](assistant/README.md#watcher).
- With the phone's Calendar setting on, the snapshot holds 14 days of events
  from the counted calendars. They show on Today, count in deadline fit and are
  listed by `list_events`. Turning it off removes them. Nothing writes to a
  calendar.
- Gym logs and routines are not editable here.

### Set up once

1. [Firebase console](https://console.firebase.google.com), your project,
   Firestore Database, **Create database**: ID `(default)`, Standard edition,
   production mode, any location. No billing account is needed.
2. In the database's **Rules** tab, replace everything with
   [`../firestore.rules`](../firestore.rules) and **Publish**.
3. Build both apps from a checkout that has `android/app/google-services.json`.
   The desktop build copies the project id and API key from it.
4. Run the desktop app once. Settings, **Copy** next to Phone sync key.
5. On the phone: Settings, Computer sync, paste, **Connect**.

If sync says the API key is not allowed: in the Google Cloud console,
Credentials, that key needs Cloud Firestore API among its allowed APIs and no
"Android apps" restriction, which would block the computer.

### Who can read it

Nobody signs in. The sync key has two parts, `name.secret`. The name says where
the data is in Firestore: whoever has it can add or delete there. The secret never
leaves your devices, and everything synced is encrypted with it (AES-256-GCM), so
Google, or anyone with access to the Firebase project, sees only sizes and times.
Anyone with the whole key can read your tasks, money figures and calendar titles.
Files stay unencrypted on the computer and the phone themselves (see
[`assistant/README.md`](assistant/README.md#break-down-a-task)).

A key made before this has no secret: tasks still sync, readable by Google, and
money figures are not sent. Settings, **New key**, then paste it into the phone,
after both apps are updated. The new key deletes what was stored under the old one.
If the key is lost or cannot be read, delete `%APPDATA%\LifeOps\tasks\sync-key`
and paste the new one into the phone: the devices send everything again. No
change to `../firestore.rules` is needed for this.

### Free limits

Spark plan, one database: 1 GiB stored, 50,000 reads and 20,000 writes a day,
10 GiB out a month
([quotas](https://firebase.google.com/docs/firestore/quotas)). One change is one
document and one write; only new ones are read. A check that finds nothing costs
one read, so a window left open all day uses under 2,000.

### From the folder sync

On first start the desktop takes in any `tasks-ops-*.jsonl` left in the old
folder. The files stay; delete them once both sides show your tasks. The phone
keeps its own copy and sends it on connecting.

## MCP server (Claude Code, Claude Desktop)

Lets Claude list, add, complete and edit these tasks, and check deadlines. It
speaks over stdin/stdout, opens no port, never calls FlowSavvy, and runs only
when a client you configured starts it. It reaches the network only to sync.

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

3. Restart the client. Tools:

   - Tasks: `list_tasks`, `add_task` (a title or one typed line), `edit_task`,
     `complete_task`, `deadline_fit`, `list_events`.
   - Context: `get_context` (About me and what is going on; read before rearranging).
   - Time: `start_task`, `stop_task`, `task_stats` (usual times by kind and part).
   - Steps and item sets: `set_steps`, `set_items`, `finish_item`, `rate_items`
     (Claude's judgement of each item), `set_estimate` (Claude's figure for a
     plain task). Neither changes the user's own numbers.
   - Outside programs: `feed_upsert`, `feed_list`, `feed_remove`; see
     [docs/intake.md](../../docs/intake.md).

It uses the desktop app's data and work hours. To keep its data elsewhere,
append `--state-dir <folder>`.

`build/` is removed by `./gradlew clean`; run step 1 again afterwards.
