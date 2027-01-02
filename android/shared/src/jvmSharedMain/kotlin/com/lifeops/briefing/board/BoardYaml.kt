package com.lifeops.briefing.board

import org.json.JSONArray
import org.json.JSONObject
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.exceptions.YamlEngineException

/*
 * widgets.yaml: the boards written on the computer and shown by the phone. Its keys are the ones
 * [Board] stores as JSON. A file is written by hand, so anything not understood is an error rather
 * than something quietly left out.
 */

private const val MAX_FILE = 100_000
private const val MAX_NODES = 20_000
private const val MAX_DEPTH = 30

/** The boards in [yaml]; none for a file of comments. Throws [IllegalArgumentException] saying what is wrong. */
fun readBoards(yaml: String): List<Board> {
    require(yaml.length <= MAX_FILE) { "The file is longer than $MAX_FILE characters" }
    val root = try {
        Load(LoadSettings.builder().build()).loadFromString(yaml.removePrefix("\uFEFF"))
    } catch (e: YamlEngineException) {
        // The message names the line.
        throw IllegalArgumentException(e.message ?: "Not valid YAML", e)
    } ?: return emptyList()
    require(root is Map<*, *> && root.keys == setOf("boards")) { "The file is a list under \"boards:\"" }
    var nodes = 0

    // Aliases can repeat a part many times over, or inside itself.
    fun json(value: Any?, path: String, depth: Int): Any {
        require(++nodes <= MAX_NODES && depth <= MAX_DEPTH) { "$path: too much is repeated or nested" }
        return when (value) {
            is Map<*, *> -> JSONObject().also { out ->
                value.forEach { (key, part) -> out.put(key.toString(), json(part, "$path.$key", depth + 1)) }
            }
            is List<*> -> JSONArray().also { out ->
                value.forEachIndexed { i, part -> out.put(json(part, "$path[$i]", depth + 1)) }
            }
            null -> throw IllegalArgumentException("$path has no value")
            else -> value
        }
    }

    val given = json(root["boards"], "boards", 0) as? JSONArray
        ?: throw IllegalArgumentException("\"boards:\" holds a list, each item starting with \"- \"")
    val boards = (0 until given.length()).map { i ->
        val path = "boards[$i]"
        val entry = given.opt(i) as? JSONObject ?: throw IllegalArgumentException("$path is not a board")
        if (!entry.has("id")) entry.put("id", entry.optString("name").ifBlank { "board-${i + 1}" })
        val board = try {
            Board.fromJson(entry)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$path (${entry.optString("name")}): ${e.message}", e)
        }
        understood(entry, board.toJson(), path)
        board
    }
    require(boards.map { it.id }.toSet().size == boards.size) { "Two boards have the same name or id" }
    return boards
}

/** Every key written in [given] must be one that [kept], the board read from it, has. */
private fun understood(given: Any?, kept: Any?, path: String) {
    if (given is JSONObject && kept is JSONObject) {
        given.keys().forEach { key ->
            require(kept.has(key)) { "$path: nothing is called \"$key\" here" }
            understood(given.get(key), kept.get(key), "$path.$key")
        }
    } else if (given is JSONArray && kept is JSONArray) {
        for (i in 0 until minOf(given.length(), kept.length())) understood(given.get(i), kept.get(i), "$path[$i]")
    }
}

/** What a new widgets.yaml holds: nothing but comments, so that creating it changes no widget. */
val WIDGETS_FILE_TEMPLATE = """
# The scheduled widgets on your phone. Remove the leading "# " to start.
# The first scene whose "when" holds is shown.
#
# boards:
#   - name: My day
#     scenes:
#       - name: Morning
#         when: {type: time, from: "05:00", to: "11:00"}
#         blocks:
#           - {type: weather}
#           - {type: calendar, hours: 12}
#       - name: Work
#         when:
#           type: all
#           of:
#             - {type: days, days: [mon, tue, wed, thu, fri]}
#             - {type: time, from: "11:00", to: "17:00"}
#         blocks:
#           - {type: tasks, which: open, count: 5}
#       - name: The rest
#         blocks:
#           - {type: calendar}
#           - {type: tasks}
""".trimStart()
