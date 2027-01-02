package com.lifeops.briefing.views

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The synced settings key of a view is this and its id. */
const val SAVED_VIEW_KEY = "view:"

/**
 * The saved views among the synced settings. [values] is every stored setting, and [write] sets
 * one (an app does it with `hourOp`). A deleted view is an empty value, so that devices learn of
 * it. An entry that cannot be read is left alone and not listed.
 */
class SettingsSavedViewStore(
    private val values: () -> Map<String, String>,
    private val write: (key: String, value: String) -> Unit,
) : SavedViewStore {
    override fun all(): List<SavedView> = values().entries
        .filter { it.key.startsWith(SAVED_VIEW_KEY) }
        .mapNotNull { savedViewOf(it.key.removePrefix(SAVED_VIEW_KEY), it.value) }
        .sortedWith(compareBy<SavedView> { it.name }.thenBy { it.id })

    override fun save(view: SavedView) = write(SAVED_VIEW_KEY + view.id, savedViewJson(view))

    override fun delete(id: String) {
        if (!values()[SAVED_VIEW_KEY + id].isNullOrEmpty()) write(SAVED_VIEW_KEY + id, "")
    }
}

/** Everything but the id, which is in the key. Only what differs from nothing asked is written. */
fun savedViewJson(view: SavedView): String {
    val filter = view.filter
    val o = JSONObject().put("name", view.name).put("group", view.group.name).put("sort", view.sort.name)
    if (view.descending) o.put("descending", true)
    if (filter.tags.isNotEmpty()) o.put("tags", JSONArray(filter.tags.sorted()))
    if (filter.statuses.isNotEmpty()) o.put("statuses", JSONArray(filter.statuses.sorted().map { it.name }))
    if (filter.priorities.isNotEmpty()) o.put("priorities", JSONArray(filter.priorities.sorted()))
    filter.hasParts?.let { o.put("hasParts", it) }
    filter.hasDue?.let { o.put("hasDue", it) }
    filter.waits?.let { o.put("waits", it) }
    filter.noOwnWork?.let { o.put("noOwnWork", it) }
    filter.repeats?.let { o.put("repeats", it) }
    filter.partOf?.let { o.put("partOf", it) }
    if (filter.text.isNotEmpty()) o.put("text", filter.text)
    return o.toString()
}

/** Null for a deleted or damaged entry, and for one a newer build wrote with a group, sort or
 * status this one does not know: reading it as something else would show the wrong tasks. */
fun savedViewOf(id: String, json: String): SavedView? = try {
    val o = JSONObject(json)
    fun array(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map(a::get) }.orEmpty()
    fun flag(key: String) = if (o.has(key)) o.getBoolean(key) else null
    SavedView(
        id = id,
        name = o.getString("name"),
        filter = TaskFilter(
            tags = array("tags").map { it as String }.toSet(),
            statuses = array("statuses").map { Status.valueOf(it as String) }.toSet(),
            priorities = array("priorities").map { (it as Number).toInt() }.toSet(),
            hasParts = flag("hasParts"),
            hasDue = flag("hasDue"),
            waits = flag("waits"),
            noOwnWork = flag("noOwnWork"),
            repeats = flag("repeats"),
            partOf = if (o.has("partOf")) o.getString("partOf") else null,
            text = o.optString("text"),
        ),
        group = GroupBy.valueOf(o.getString("group")),
        sort = SortBy.valueOf(o.getString("sort")),
        descending = o.optBoolean("descending"),
    )
} catch (e: JSONException) {
    null
} catch (e: IllegalArgumentException) {
    null
} catch (e: ClassCastException) {
    null
}
