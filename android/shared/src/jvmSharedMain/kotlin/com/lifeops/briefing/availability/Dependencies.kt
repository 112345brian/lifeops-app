package com.lifeops.briefing.availability

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray
import org.json.JSONException

/*
 * A task waits for the ids in its dependenciesJson that are still open. A
 * finished or deleted one holds nothing back, so a repeat releases its waiters
 * when that instance is done. Two devices can each add one half of a loop;
 * links that are part of a loop are ignored.
 */

/** Damaged text reads as no dependencies. */
fun dependencyIds(json: String): List<String> = try {
    val array = JSONArray(json)
    (0 until array.length()).mapNotNull { (array.opt(it) as? String)?.takeIf(String::isNotBlank) }.distinct()
} catch (e: JSONException) {
    emptyList()
}

private fun reaches(from: String, to: String, links: Map<String, List<String>>): Boolean {
    val seen = mutableSetOf<String>()
    val next = ArrayDeque(listOf(from))
    while (next.isNotEmpty()) {
        val id = next.removeLast()
        if (id == to) return true
        if (seen.add(id)) next.addAll(links[id].orEmpty())
    }
    return false
}

/** For each waiting task, the open tasks it waits for. Others have no entry. */
fun <T> waitingOn(
    tasks: Collection<T>, idOf: (T) -> String, isDone: (T) -> Boolean, dependenciesOf: (T) -> String,
): Map<String, List<String>> {
    val open = tasks.filterNot(isDone)
    val ids = open.mapTo(mutableSetOf(), idOf)
    val links = open.associate { task -> idOf(task) to dependencyIds(dependenciesOf(task)).filter { it in ids } }
    return links.mapValues { (id, before) -> before.filterNot { reaches(it, id, links) } }
        .filterValues { it.isNotEmpty() }
}

fun waitingOn(tasks: Collection<SyncTask>): Map<String, List<String>> =
    waitingOn(tasks, { it.id }, { it.completed }, { it.dependenciesJson })

fun waitingWords(ids: List<String>, title: (String) -> String?): String =
    "Waiting for " + ids.joinToString(", ") { title(it) ?: it }

/**
 * The stored form of [wanted] as what [id] waits for, checked against [links],
 * every task's stored ids. A newly added id must exist and not make a loop. One
 * already stored whose task is gone is dropped.
 */
fun checkedDependencies(id: String, wanted: List<String>, links: Map<String, List<String>>): String {
    val had = links[id].orEmpty()
    for (added in wanted - had.toSet()) {
        require(added != id) { "A task can't wait for itself" }
        require(added in links) { "No task $added" }
        require(!reaches(added, id, links)) { "That would make a loop" }
    }
    return JSONArray(wanted.distinct().filter { it != id && it in links }).toString()
}

fun dependencyLinks(tasks: Collection<SyncTask>): Map<String, List<String>> =
    tasks.associate { it.id to dependencyIds(it.dependenciesJson) }

fun SyncTask.withDependencies(wanted: List<String>, all: Collection<SyncTask>): SyncTask =
    copy(dependenciesJson = checkedDependencies(id, wanted, dependencyLinks(all)))

/** What [id] can be set to wait for: what it already does, then open tasks that would not loop. */
fun dependencyChoices(id: String, tasks: Collection<SyncTask>): List<SyncTask> {
    val links = dependencyLinks(tasks)
    val chosen = links[id].orEmpty().toSet()
    return tasks.filter { it.id in chosen || (it.id != id && !it.completed && !reaches(it.id, id, links)) }
        .sortedWith(compareBy<SyncTask> { it.id !in chosen }.thenBy { it.title.lowercase() })
}
