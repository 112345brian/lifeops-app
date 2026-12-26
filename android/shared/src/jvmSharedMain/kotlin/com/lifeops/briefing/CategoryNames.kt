package com.lifeops.briefing

/**
 * The stored form of the discretionary category list. It has always been
 * comma-separated (including the YNAB_DISCRETIONARY_CATEGORIES import file),
 * which cannot hold a name that itself contains a comma, so a list with such a
 * name is stored one per line instead.
 */
fun parseCategoryNames(raw: String): List<String> =
    raw.split(if ('\n' in raw) '\n' else ',').map { it.trim() }.filter { it.isNotEmpty() }

fun formatCategoryNames(names: List<String>): String {
    val clean = names.map { it.trim() }.filter { it.isNotEmpty() }
    // The trailing newline marks the per-line form even with a single name.
    return if (clean.any { ',' in it }) clean.joinToString("") { "$it\n" } else clean.joinToString(",")
}
