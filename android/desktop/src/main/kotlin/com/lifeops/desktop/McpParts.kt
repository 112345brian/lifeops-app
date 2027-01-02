package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONObject

/** Parts, waits-for and waiting-on in the MCP tools (issue #32). Empty until then: no tool
 * offers or reports anything here. */
internal object McpParts {
    /** What add_task and edit_task also take. */
    fun fields(field: (String, String) -> JSONObject): Array<Pair<String, JSONObject>> = emptyArray()

    /** What list_tasks also takes. */
    fun listFields(field: (String, String) -> JSONObject): Array<Pair<String, JSONObject>> = emptyArray()

    /** Reads and checks [args] before anything is written; what it returns is run on the saved
     * task and gives it back as it then is. Null when none of these fields is given. */
    fun read(args: JSONObject): ((SyncTask, TaskStore) -> SyncTask)? = null

    /** Adds what [task] says about these to its listing; [tasks] is every task. */
    fun describe(task: SyncTask, tasks: List<SyncTask>, out: JSONObject): JSONObject = out
}
