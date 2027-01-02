package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask

/**
 * What to ask before [ids] are finished or, with [deleting], deleted: the open subtasks that
 * go with them. Null when there are none, and nothing needs asking.
 */
fun openPartsQuestion(
    ids: List<String>, tasks: List<SyncTask>, deleting: Boolean = false, rules: PartRules = DefaultPartRules,
): String? {
    val open = ids.flatMap { rules.openParts(it, tasks) }.distinctBy { it.id }.filter { it.id !in ids }
    if (open.isEmpty()) return null
    val count = if (open.size == 1) "1 subtask is" else "${open.size} subtasks are"
    val names = open.take(NAMED).joinToString(", ") { it.title } +
        if (open.size > NAMED) " and ${open.size - NAMED} more" else ""
    val then = if (deleting) "deleted" else "finished"
    val they = if (open.size == 1) "It is $then too." else "They are $then too."
    return "$count still open: $names. $they"
}

private const val NAMED = 5
