package com.lifeops.briefing.board

import android.content.Context
import android.util.Log
import com.lifeops.briefing.WidgetConfigStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * The scheduled widgets' settings. Boards are backed up; places and fetched results, which say
 * where the user lives, are in a file that is not (see data_extraction_rules.xml).
 */
object BoardStore {
    /** Bumped when anything a board draws changes, so an open widget draws again. */
    val revision = MutableStateFlow(0)

    fun changed() = revision.update { it + 1 }

    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_boards", Context.MODE_PRIVATE)
    private fun private(context: Context) = context.getSharedPreferences("lifeops_board_private", Context.MODE_PRIVATE)

    /** The saved boards, or the example one while none was saved. A damaged entry is skipped, not erased. */
    fun boards(context: Context): List<Board> {
        val saved = prefs(context).getString("boards", null) ?: return listOf(exampleBoard())
        val boards = try {
            JSONArray(saved).let { a ->
                (0 until a.length()).mapNotNull { i ->
                    runCatching { Board.fromJson(a.getJSONObject(i)) }
                        .onFailure { Log.w("BoardStore", "skipping a board that cannot be read", it) }.getOrNull()
                }
            }
        } catch (e: org.json.JSONException) {
            Log.w("BoardStore", "the saved boards cannot be read", e)
            emptyList()
        }
        return boards.ifEmpty { listOf(exampleBoard()) }
    }

    fun board(context: Context, id: String?): Board = boards(context).let { all -> all.find { it.id == id } ?: all.first() }

    fun save(context: Context, board: Board) {
        val all = boards(context)
        val next = if (all.any { it.id == board.id }) all.map { if (it.id == board.id) board else it } else all + board
        write(context, next)
    }

    fun delete(context: Context, id: String) = write(context, boards(context).filterNot { it.id == id })

    private fun write(context: Context, boards: List<Board>) {
        prefs(context).edit().putString("boards", JSONArray(boards.map { it.toJson() }).toString()).apply()
        changed()
    }

    fun boardFor(context: Context, appWidgetId: Int): String? = prefs(context).getString("widget_$appWidgetId", null)

    fun assign(context: Context, appWidgetId: Int, boardId: String) =
        prefs(context).edit().putString("widget_$appWidgetId", boardId).apply()

    fun places(context: Context): List<Place> = runCatching {
        JSONArray(private(context).getString("places", "[]")).let { a ->
            (0 until a.length()).map { Place.fromJson(a.getJSONObject(it)) }
        }
    }.getOrDefault(emptyList())

    fun savePlaces(context: Context, places: List<Place>) {
        private(context).edit().putString("places", JSONArray(places.map { it.toJson() }).toString()).apply()
        changed()
    }

    fun commuteSource(context: Context): CommuteSource =
        CommuteSource.entries.find { it.name == prefs(context).getString("commute_source", null) } ?: CommuteSource.OSRM

    fun setCommuteSource(context: Context, source: CommuteSource) {
        prefs(context).edit().putString("commute_source", source.name).apply()
        // Figures from the old source must not pass as the new one's.
        private(context).edit().remove("fetched").apply()
        changed()
    }

    /** In the encrypted store, with the app's other keys. */
    fun commuteKey(context: Context, source: CommuteSource): String =
        WidgetConfigStore.getSecret(context, "commute_key_${source.name}").orEmpty()

    fun setCommuteKey(context: Context, source: CommuteSource, key: String) =
        WidgetConfigStore.saveSecret(context, "commute_key_${source.name}", key.trim())

    fun pushed(context: Context): PushSnapshot? =
        private(context).getString("pushed", null)?.let(PushSnapshot::parse)

    /** Keeps [snapshot] unless what is held is as new; true when it was kept. */
    fun keepPushed(context: Context, snapshot: PushSnapshot): Boolean = synchronized(this) {
        if (!snapshot.newerThan(pushed(context))) return false
        private(context).edit().putString("pushed", snapshot.toJson()).commit()
    }

    // Network results, each with the time it was read.

    fun cache(context: Context): JSONObject =
        runCatching { JSONObject(private(context).getString("fetched", "{}")!!) }.getOrDefault(JSONObject())

    fun saveCache(context: Context, cache: JSONObject) =
        private(context).edit().putString("fetched", cache.toString()).apply()
}
