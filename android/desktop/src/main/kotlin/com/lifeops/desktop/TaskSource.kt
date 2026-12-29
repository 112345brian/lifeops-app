package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId

/*
 * The whole plugin seam: something outside LifeOps that offers tasks. Canvas
 * coursework is the only one. A source only reads; what becomes of its tasks is
 * decided here, the same way for any source.
 */

interface TaskSource {
    /** Lower case; part of the ids and note markers of what it brings in. */
    val name: String

    /** Everything on offer now. Throws when it cannot all be read. */
    fun tasks(): List<SourcedTask>
}

data class SourcedTask(
    /** Never changes for the same piece of work, such as "assignment:81". */
    val ref: String,
    val title: String,
    val due: Long? = null,
    val availableFrom: Long? = null,
    val list: String? = null,
    val notes: String? = null,
)

/** What a source last said about one of its tasks. */
data class Seen(
    val due: Long?,
    /** A task that was already here under this title, so it has no marker. */
    val task: String? = null,
)

data class ImportPlan(
    val create: List<SourcedTask>,
    /** New deadline by task id. */
    val moves: Map<String, Long>,
    val seen: Map<String, Seen>,
)

/** The same on every computer, and a delete of it is final. */
fun sourcedId(source: String, ref: String) = "local:$source-$ref"

fun refMarker(source: String, ref: String) = "[$source-ref: $ref]"

/** The refs marked in [notes]; a part of one, "assignment:81:phase:2", counts as it. */
private fun refsIn(notes: String?, source: String): Set<String> =
    Regex("""\[${Regex.escape(source)}-ref:\s*([^\]]+?)\s*]""").findAll(notes.orEmpty())
        .mapTo(mutableSetOf()) { it.groupValues[1].substringBefore(":phase:") }

private val COURSE_SUFFIX = Regex("""\s*\[([\w.]+)]\s*$""")
private val MODULE_PREFIX = Regex("""^M\d{1,2}(?:\s*-\s*M?\d{1,2})?\s*:\s*""", RegexOption.IGNORE_CASE)

private fun plainTitle(title: String) =
    title.replace(COURSE_SUFFIX, "").trim().replace(MODULE_PREFIX, "").trim().lowercase()

/** Tasks made for [offered] before there were markers: same title, or its phases, in the same course. */
private fun sameByTitle(offered: SourcedTask, unmarked: List<SyncTask>): List<SyncTask> {
    val course = offered.list?.lowercase() ?: return emptyList()
    val inCourse = unmarked.filter {
        it.listName?.lowercase() == course ||
            COURSE_SUFFIX.find(it.title)?.groupValues?.get(1)?.lowercase() == course
    }
    val title = plainTitle(offered.title)
    val exact = inCourse.filter { plainTitle(it.title) == title }
    return exact.ifEmpty { inCourse.filter { plainTitle(it.title).substringBeforeLast(" — ") == title } }
}

/**
 * What to do with [offered]. Nothing is made twice, finished tasks are left
 * alone, what was deleted stays deleted, and a deadline moves only if it still
 * is the one the source gave.
 */
fun planImport(
    source: String,
    offered: List<SourcedTask>,
    tasks: List<SyncTask>,
    seen: Map<String, Seen>,
    deleted: Set<String>,
    now: Long,
    zone: ZoneId,
): ImportPlan {
    val create = mutableListOf<SourcedTask>()
    val moves = mutableMapOf<String, Long>()
    val after = seen.toMutableMap()
    val claimed = seen.values.mapNotNullTo(mutableSetOf()) { it.task }
    val unmarked = tasks.filter { refsIn(it.notes, source).isEmpty() && !it.id.startsWith("local:$source-") }
    fun day(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    for (work in offered.distinctBy { it.ref }) {
        val id = sourcedId(source, work.ref)
        val before = seen[work.ref]
        val here = tasks.filter { it.id == id || it.id == before?.task || work.ref in refsIn(it.notes, source) }
        if (here.isEmpty()) {
            if (before != null || id in deleted) continue
            val old = sameByTitle(work, unmarked.filter { it.id !in claimed })
            if (old.isNotEmpty()) {
                old.forEach { claimed += it.id }
                after[work.ref] = Seen(work.due, old.first().id)
                continue
            }
            // Work already past due when first seen is history, not something to do.
            if (work.due != null && work.due <= now) continue
            create += work
            after[work.ref] = Seen(work.due)
            continue
        }
        val was = before?.due
        val due = work.due
        if (before != null && due != null && due != was) {
            for (task in here.filter { !it.completed }) {
                val deadline = task.deadlineEpochMillis
                val follows = when {
                    deadline == null -> was == null
                    was == null -> false
                    // Or an earlier phase that the new date has overtaken.
                    else -> day(deadline) == day(was) || deadline in (due + 1) until was
                }
                if (follows && deadline != due) moves[task.id] = due
            }
        }
        after[work.ref] = Seen(due ?: was, before?.task)
    }
    return ImportPlan(create, moves, after)
}
