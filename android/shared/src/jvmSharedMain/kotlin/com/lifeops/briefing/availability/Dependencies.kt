package com.lifeops.briefing.availability

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.taskTree
import org.json.JSONArray
import org.json.JSONException

/*
 * A task waits for the ids in its dependenciesJson that are still open. A
 * finished or deleted one holds nothing back, so a repeat releases its waiters
 * when that instance is done. Two devices can each add one half of a loop;
 * links that are part of a loop are ignored. A task cannot finish before its
 * parts either, so a loop may run through parts and waits-for together.
 */

/** Damaged text reads as no dependencies. */
fun dependencyIds(json: String): List<String> = try {
    val array = JSONArray(json)
    (0 until array.length()).mapNotNull { (array.opt(it) as? String)?.takeIf(String::isNotBlank) }.distinct()
} catch (e: JSONException) {
    emptyList()
}

internal fun reaches(from: String, to: String, links: Map<String, List<String>>): Boolean {
    val seen = mutableSetOf<String>()
    val next = ArrayDeque(listOf(from))
    while (next.isNotEmpty()) {
        val id = next.removeLast()
        if (id == to) return true
        if (seen.add(id)) next.addAll(links[id].orEmpty())
    }
    return false
}

/** Both sets of links as one, to look for loops in. */
private fun joined(waits: Map<String, List<String>>, parts: Map<String, List<String>>) =
    (waits.keys + parts.keys).associateWith { waits[it].orEmpty() + parts[it].orEmpty() }

/** For each waiting task, the open tasks it waits for, its subtasks among them. Others have
 * no entry. Of a loop through subtasks and waits-for, the waits-for links are the ones ignored. */
fun waitingOn(tasks: Collection<SyncTask>): Map<String, List<String>> {
    val tree = taskTree(tasks)
    val open = tasks.filterNot { it.completed }
    val ids = open.mapTo(mutableSetOf()) { it.id }
    val below = open.associate { task -> task.id to tree.children(task.id).filter { it in ids } }
    val links = open.associate { task -> task.id to dependencyIds(task.dependenciesJson).filter { it in ids } }
    val all = joined(links, below)
    return open.associate { task ->
        task.id to (below.getValue(task.id) +
            links.getValue(task.id).filterNot { reaches(it, task.id, all) }).distinct()
    }.filterValues { it.isNotEmpty() }
}

fun waitingWords(ids: List<String>, title: (String) -> String?): String =
    "Waiting for " + ids.joinToString(", ") { title(it) ?: it }

/**
 * The stored form of [wanted] as what [id] waits for, checked against [links],
 * every task's stored ids. A newly added id must exist and not make a loop. One
 * already stored whose task is gone is dropped. [parts], every task's part ids,
 * is needed to see a loop that runs through parts.
 */
fun checkedDependencies(
    id: String, wanted: List<String>, links: Map<String, List<String>>, parts: Map<String, List<String>> = emptyMap(),
): String {
    val all = joined(links, parts)
    val had = links[id].orEmpty()
    for (added in wanted - had.toSet()) {
        require(added != id) { "A task can't wait for itself" }
        require(added in links) { "No task $added" }
        require(!reaches(added, id, all)) { "That would make a loop" }
    }
    return JSONArray(wanted.distinct().filter { it != id && it in links }).toString()
}

fun dependencyLinks(tasks: Collection<SyncTask>): Map<String, List<String>> =
    tasks.associate { it.id to dependencyIds(it.dependenciesJson) }

/** Every task's subtask ids. */
fun partLinks(tasks: Collection<SyncTask>): Map<String, List<String>> =
    taskTree(tasks).let { tree -> tasks.associate { it.id to tree.children(it.id) } }

fun SyncTask.withDependencies(wanted: List<String>, all: Collection<SyncTask>): SyncTask =
    copy(dependenciesJson = checkedDependencies(id, wanted, dependencyLinks(all), partLinks(all)))

/** What [id] can be set to wait for: what it already does, then open tasks that would not loop. */
fun dependencyChoices(id: String, tasks: Collection<SyncTask>): List<SyncTask> {
    val links = dependencyLinks(tasks)
    val chosen = links[id].orEmpty().toSet()
    val loops = joined(links, partLinks(tasks))
    return tasks.filter { it.id in chosen || (it.id != id && !it.completed && !reaches(it.id, id, loops)) }
        .sortedWith(compareBy<SyncTask> { it.id !in chosen }.thenBy { it.title.lowercase() })
}
