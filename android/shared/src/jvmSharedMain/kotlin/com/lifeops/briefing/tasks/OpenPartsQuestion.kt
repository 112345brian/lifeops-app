package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask

/**
 * What to ask before [ids] are finished or deleted: the open parts that would be left
 * behind. Null when there are none, and nothing needs asking.
 */
fun openPartsQuestion(ids: List<String>, tasks: List<SyncTask>, rules: PartRules = DefaultPartRules): String? {
    val open = ids.flatMap { rules.openParts(it, tasks) }.distinctBy { it.id }.filter { it.id !in ids }
    if (open.isEmpty()) return null
    val count = if (open.size == 1) "1 part is" else "${open.size} parts are"
    val names = open.take(NAMED).joinToString(", ") { it.title } +
        if (open.size > NAMED) " and ${open.size - NAMED} more" else ""
    return "$count still open: $names. They stay on your list."
}

private const val NAMED = 5
