package com.lifeops.briefing.daily

/** [titles] without those that have a muted word or phrase. */
fun unmutedTitles(titles: List<String>, muted: Set<String>): List<String> =
    unmuted(titles.map { NewsItem("", "", it, "", null) }, muted).map { it.title }

/** [items] without those whose title or summary has a muted word or phrase. */
fun unmuted(items: List<NewsItem>, muted: Set<String>): List<NewsItem> {
    val words = muted.filter { it.isNotBlank() }
    if (words.isEmpty()) return items
    // Whole words only, for any alphabet; the entry itself is never read as a pattern.
    val patterns = words.map {
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", setOf(RegexOption.IGNORE_CASE))
    }
    return items.filter { item -> patterns.none { it.containsMatchIn(item.title) || it.containsMatchIn(item.summary) } }
}
