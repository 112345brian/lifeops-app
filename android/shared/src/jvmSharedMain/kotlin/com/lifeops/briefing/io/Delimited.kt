package com.lifeops.briefing.io

/* CSV and TSV. */

/** The rows of [text]; rows with nothing in them are left out. A quote opens a quoted cell only
 * at its start and only if one closes it at its end, so a stray quote in a TSV stays as typed. */
fun parseDelimited(text: String, delimiter: Char): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    var i = 0
    fun endsCell(at: Int) = at >= text.length || text[at] == delimiter || text[at] == '\n' || text[at] == '\r'
    // Past the closing quote of the cell that opens at [open], or -1. Each quote is looked at once
    // over the whole text: after a cell that never closes, no later one is searched for.
    var unclosed = false
    fun closing(open: Int): Int {
        if (unclosed) return -1
        var at = open + 1
        while (at < text.length) {
            if (text[at] == '"') {
                if (at + 1 < text.length && text[at + 1] == '"') at++
                else return if (endsCell(at + 1)) at + 1 else -1
            }
            at++
        }
        unclosed = true
        return -1
    }
    while (i < text.length) {
        val end = if (text[i] == '"') closing(i) else -1
        if (end >= 0) {
            row.add(text.substring(i + 1, end - 1).replace("\"\"", "\""))
            i = end
        } else {
            var at = i
            while (!endsCell(at)) at++
            row.add(text.substring(i, at))
            i = at
        }
        if (i < text.length && text[i] == delimiter) {
            i++
            if (i == text.length) row.add("")
            continue
        }
        if (i < text.length && text[i] == '\r') i++
        if (i < text.length && text[i] == '\n') i++
        if (row.any { it.isNotBlank() }) rows.add(row)
        row = mutableListOf()
    }
    if (row.any { it.isNotBlank() }) rows.add(row)
    return rows
}

/** What a spreadsheet would run as a formula. */
private const val FORMULA = "=+-@\t\r"

/** [rows] as CSV. A cell a spreadsheet would run is led by an apostrophe, see [unguarded]. */
fun writeCsv(rows: List<List<String>>): String = rows.joinToString("") { row ->
    row.joinToString(",", postfix = "\r\n") { cell ->
        val runs = cell.trimStart('\'').firstOrNull()?.let { it in FORMULA } == true && cell.toLongOrNull() == null
        val safe = if (runs) "'$cell" else cell
        if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || safe != safe.trim()) {
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else safe
    }
}

/** A cell without the apostrophe [writeCsv] put before it. */
fun unguarded(cell: String): String =
    if (cell.startsWith("'") && cell.trimStart('\'').firstOrNull()?.let { it in FORMULA } == true) cell.drop(1) else cell
