package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONException
import org.json.JSONObject

/* How [SyncTask.partOrderJson] is read and written. Only the stored links: loops, ordering
 * rules and what blocks what are in Parts.kt. */

/** The order kept for a part that was taken out. */
const val REMOVED_PART = -1L

/** Every link as stored, removed ones included; empty for anything unreadable. */
fun partOrder(json: String): Map<String, Long> {
    val stored = try {
        JSONObject(json)
    } catch (e: JSONException) {
        return emptyMap()
    }
    return buildMap {
        stored.keys().forEach { id ->
            val order = stored.opt(id)
            if (id.isNotEmpty() && (order is Int || order is Long)) put(id, (order as Number).toLong())
        }
    }
}

/** Always written with the ids in order, so that equal links read as equal text. */
fun partOrderJson(links: Map<String, Long>): String = links.toSortedMap().entries
    .joinToString(",", "{", "}") { (id, order) -> JSONObject.quote(id) + ":" + order }

/** The ids of the task's parts, first to last. May name tasks that are gone. */
val SyncTask.partIds: List<String>
    get() = partOrder(partOrderJson).entries.filter { it.value >= 0 }
        .sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key }

/** With [part] as its last part, or at [order]. One already there stays unless [order] is given.
 * Refuses nothing: a task that could make a loop is checked by [PartRules.addPart]. */
fun SyncTask.withPart(part: String, order: Long? = null): SyncTask {
    require(part.isNotEmpty() && part != id) { "A task cannot be its own part" }
    require(order == null || order >= 0) { "Order must not be negative" }
    val links = partOrder(partOrderJson)
    if (order == null && (links[part] ?: REMOVED_PART) >= 0) return this
    val next = order ?: ((links.values.maxOrNull() ?: REMOVED_PART).coerceAtLeast(REMOVED_PART) + 1)
    return copy(partOrderJson = partOrderJson(links + (part to next)))
}

/** Without [part]. The link is marked, not dropped: a dropped one would come back on sync. */
fun SyncTask.withoutPart(part: String): SyncTask {
    val links = partOrder(partOrderJson)
    if ((links[part] ?: REMOVED_PART) < 0) return this
    return copy(partOrderJson = partOrderJson(links + (part to REMOVED_PART)))
}
