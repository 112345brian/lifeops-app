package com.lifeops.briefing.ui

/** Whether every word of [query] is somewhere in a task's title, tags or notes. */
fun matchesSearch(query: String, title: String, listName: String?, notes: String?): Boolean =
    query.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { word ->
        listOf(title, listName, notes).any { it?.contains(word, ignoreCase = true) == true }
    }
