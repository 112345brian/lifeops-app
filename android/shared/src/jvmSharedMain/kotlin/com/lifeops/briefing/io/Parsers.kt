package com.lifeops.briefing.io

import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.cleanNotes
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tasks.cleanTitle
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.ZoneId

/* Files to [ImportBundle]. Pure: nothing is read or stored here. */

/** Above this a file is refused: every task is saved one by one. */
const val MAX_IMPORT = 5_000

private const val UNKNOWN = "This is not a file LifeOps can import"

/** [text] of the file [name], by what is in it. Throws [IllegalArgumentException] with a reason
 * to show. [zone] is where dates without one are. */
fun parseImport(name: String, text: String, zone: ZoneId = ZoneId.systemDefault()): ImportBundle {
    val body = text.removePrefix("\uFEFF").replace("\u0000", "")
    require(body.isNotBlank()) { "The file is empty" }
    val start = body.trimStart().first()
    val bundle = if ((start == '{' || start == '[') && !name.endsWith(".csv", true) && !name.endsWith(".tsv", true)) {
        val json = try {
            JSONTokener(body).nextValue()
        } catch (e: JSONException) {
            throw IllegalArgumentException("The file is not complete JSON")
        }
        when {
            json is JSONObject && json.has("lifeops") -> parseLifeOps(json)
            json is JSONObject && json.has("cards") && json.has("lists") -> parseTrello(json, zone)
            json is JSONArray -> parseIssues(json, zone)
            else -> throw IllegalArgumentException(UNKNOWN)
        }
    } else {
        parseTable(body, zone)
    }
    require(bundle.tasks.isNotEmpty()) { bundle.warnings.firstOrNull() ?: "Nothing to import in this file" }
    require(bundle.tasks.size <= MAX_IMPORT) { "More than $MAX_IMPORT tasks; split the file" }
    return bundle
}

private fun title(text: String): String? = if (text.replace("\u0000", "").isBlank()) null else cleanTitle(text)

private fun JSONObject.text(name: String): String = (opt(name) as? String).orEmpty()

private fun JSONObject.objects(name: String): List<JSONObject> = optJSONArray(name).objects()

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun untitled(count: Int) =
    if (count == 0) emptyList() else listOf("$count without a title left out")

/** A LifeOps JSON export: every task whole. */
private fun parseLifeOps(json: JSONObject): ImportBundle {
    require(json.optInt("lifeops") == 1) { "This export is from a newer LifeOps" }
    val records = json.objects("tasks")
    val tasks = records.mapNotNull { decodeTask(it.toString()) }.distinctBy { it.id }
    val bad = records.size - tasks.size
    val tree = TaskTree(tasks)
    return ImportBundle(
        "LifeOps export",
        tasks.map {
            ImportedTask(
                it.id, it.title, deadline = it.deadlineEpochMillis, completed = it.completed, parts = tree.children(it.id),
                waitsFor = dependencyIds(it.dependenciesJson), full = it,
            )
        },
        if (bad == 0) emptyList() else listOf("$bad unreadable or repeated records left out"),
    )
}

/** A board export: each open list is a task, its cards are the parts, checklist items theirs. */
private fun parseTrello(json: JSONObject, zone: ZoneId): ImportBundle {
    val lists = json.objects("lists").filter { !it.optBoolean("closed") }.sortedBy { it.optDouble("pos", 0.0) }
    val open = lists.mapTo(mutableSetOf()) { it.text("id") }
    val all = json.objects("cards")
    val cards = all.filter { !it.optBoolean("closed") && it.text("idList") in open }
        .sortedBy { it.optDouble("pos", 0.0) }
    val checklists = json.objects("checklists").sortedBy { it.optDouble("pos", 0.0) }.groupBy { it.text("idCard") }
    val out = mutableListOf<ImportedTask>()
    val inList = mutableMapOf<String, MutableList<ImportedTask>>()
    var blank = 0
    for (card in cards) {
        val name = title(card.text("name"))
        if (name == null || card.text("id").isEmpty()) {
            blank++
            continue
        }
        fun items(checklist: JSONObject): List<ImportedTask> =
            checklist.objects("checkItems").sortedBy { it.optDouble("pos", 0.0) }.mapNotNull { item ->
                val text = title(item.text("name"))
                if (text == null || item.text("id").isEmpty()) {
                    blank++
                    null
                } else ImportedTask(
                    importId("trello", item.text("id")), text, completed = item.text("state") == "complete",
                    deadline = parseWhen(item.text("due"), zone, true),
                )
            }
        val own = checklists[card.text("id")].orEmpty()
        val parts = if (own.size == 1) {
            items(own.single()).also { out += it }
        } else {
            own.mapNotNull { checklist ->
                val under = items(checklist)
                if (under.isEmpty()) return@mapNotNull null
                out += under
                ImportedTask(
                    importId("trello", checklist.text("id")), title(checklist.text("name")) ?: "Checklist",
                    completed = under.all { it.completed }, parts = under.map { it.id }, container = true,
                ).also { out += it }
            }
        }
        val task = ImportedTask(
            importId("trello", card.text("id")), name, notes = cleanNotes(card.text("desc")),
            start = parseWhen(card.text("start"), zone, false), deadline = parseWhen(card.text("due"), zone, true),
            completed = card.optBoolean("dueComplete"),
            tags = cleanTags(card.objects("labels").map { it.text("name").ifBlank { it.text("color") } }),
            parts = parts.map { it.id },
        )
        out += task
        inList.getOrPut(card.text("idList")) { mutableListOf() } += task
    }
    for (list in lists) {
        val under = inList[list.text("id")] ?: continue
        out += ImportedTask(
            importId("trello", list.text("id")), title(list.text("name")) ?: "List",
            completed = under.all { it.completed }, parts = under.map { it.id }, container = true,
        )
    }
    val archived = all.size - cards.size
    return ImportBundle(
        "Trello board", out,
        (if (archived == 0) emptyList() else listOf("$archived archived cards left out")) + untitled(blank),
    )
}

/** Issues as `gh issue list --json` or the REST API give them. Milestones become tasks with
 * parts, as does an issue another names as its parent. */
private fun parseIssues(json: JSONArray, zone: ZoneId): ImportBundle {
    val issues = json.objects().filter { !it.has("pull_request") }
    require(issues.isEmpty() || issues.any { it.has("title") }) { UNKNOWN }
    fun url(issue: JSONObject) = issue.text("html_url").ifBlank { issue.text("url") }
    fun key(issue: JSONObject) = url(issue).ifBlank { "${issue.opt("number")} ${issue.text("title")}" }

    var blank = 0
    val kept = issues.filter { (title(it.text("title")) != null).also { named -> if (!named) blank++ } }
    val byUrl = kept.filter { url(it).isNotBlank() }.associateBy(::url)
    val children = mutableMapOf<String, MutableList<String>>()
    val milestones = linkedMapOf<String, Pair<JSONObject, MutableList<ImportedTask>>>()
    val tasks = kept.map { issue ->
        val id = importId("github", key(issue))
        val parent = issue.optJSONObject("parent")?.let { byUrl[url(it)] }
        if (parent != null && parent !== issue) children.getOrPut(key(parent)) { mutableListOf() } += id
        val closed = issue.text("state").equals("closed", true)
        val task = ImportedTask(
            id, title(issue.text("title"))!!, notes = cleanNotes(listOf(url(issue), issue.text("body"))
                .filter { it.isNotBlank() }.joinToString("\n\n")),
            completed = closed,
            completedAt = parseWhen(issue.text("closedAt").ifBlank { issue.text("closed_at") }, zone, true),
            createdAt = parseWhen(issue.text("createdAt").ifBlank { issue.text("created_at") }, zone, false),
            tags = cleanTags(issue.objects("labels").map { it.text("name") }),
        )
        issue.optJSONObject("milestone")?.let { milestone ->
            if (milestone.text("title").isNotBlank()) {
                // Two repositories may each have a "v1".
                val group = url(issue).substringBeforeLast("/issues/", "") + " " + milestone.text("title")
                milestones.getOrPut(group) { milestone to mutableListOf() }.second += task
            }
        }
        key(issue) to task
    }
    val out = tasks.map { (key, task) -> children[key]?.let { task.copy(parts = it) } ?: task }
    val groups = milestones.map { (group, found) ->
        val (milestone, under) = found
        ImportedTask(
            importId("github-milestone", group), title(milestone.text("title"))!!,
            deadline = parseWhen(milestone.text("dueOn").ifBlank { milestone.text("due_on") }, zone, true),
            completed = under.all { it.completed }, parts = under.map { it.id }, container = true,
        )
    }
    return ImportBundle("GitHub issues", (out + groups).distinctBy { it.id }, untitled(blank))
}

private val DONE_WORDS = setOf("done", "complete", "completed", "closed", "true", "yes", "x", "1")

/** Columns whose value names the task a row is part of. */
private val WHOLE_COLUMNS = listOf("part of", "parent", "parent issue", "parent task", "list", "milestone", "epic")

private val DUE_COLUMNS = arrayOf("due", "deadline", "due date", "due on", "target date", "end date")

private fun priorityOf(text: String): Int = when (val word = text.trim().lowercase()) {
    "low", "p3" -> -1
    "high", "p1" -> 1
    "asap", "urgent", "p0" -> 2
    else -> word.toIntOrNull()?.coerceIn(-1, 2) ?: 0
}

private class Row(val cells: Map<String, String>) {
    operator fun get(vararg names: String): String =
        names.firstNotNullOfOrNull { cells[it]?.takeIf(String::isNotBlank) }.orEmpty().trim()
}

private fun ids(cell: String) = cell.split(';').map { it.trim() }.filter { it.isNotEmpty() }

/** CSV, a LifeOps CSV export, or a GitHub Projects TSV: a header row, then a task a row. */
private fun parseTable(text: String, zone: ZoneId): ImportBundle {
    val first = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    val delimiter = if ('\t' in first) '\t' else if (first.count { it == ';' } > first.count { it == ',' }) ';' else ','
    val table = parseDelimited(text, delimiter)
    val header = table.firstOrNull().orEmpty().map { it.trim().lowercase() }
    val named = listOf("title", "name", "task", "summary")
    require(header.any { it in named }) { "The first row needs a Title or Name column" }
    val rows = table.drop(1).map { cells -> Row(header.zip(cells.map(::unguarded)).toMap()) }

    var blank = 0
    var badDates = 0
    val seen = mutableMapOf<String, Int>()
    val kept = mutableListOf<Pair<Row, ImportedTask>>()
    for (row in rows) {
        val name = title(row["title", "name", "task", "summary"])
        if (name == null) {
            blank++
            continue
        }
        fun date(endOfDay: Boolean, vararg columns: String): Long? {
            val cell = row.get(*columns)
            return parseWhen(cell, zone, endOfDay).also { if (it == null && cell.isNotEmpty()) badDates++ }
        }
        val given = row["id"]
        val key = row["url"].ifEmpty {
            // Another file's "1" is another task, so its number counts with the title.
            listOf(given, name, row.get(*WHOLE_COLUMNS.toTypedArray())).joinToString("\u0001")
        }
        val times = seen.merge(key, 1) { a, b -> a + b }!!
        val id = if (given.startsWith("local:") || given.startsWith("flowsavvy:")) given
        else importId("table", if (times == 1) key else "$key\u0001$times")
        val status = row["done", "completed", "status", "state"].lowercase()
        kept += row to ImportedTask(
            id, name,
            notes = cleanNotes(row["notes", "description", "body", "desc"].ifEmpty { row["url"] }),
            start = date(false, "start", "start date", "available from"),
            deadline = date(true, *DUE_COLUMNS),
            completed = status in DONE_WORDS,
            minutes = row["minutes"].toLongOrNull()?.takeIf { it in 1..525_600 },
            priority = priorityOf(row["priority"]),
            tags = cleanTags(row["tags", "labels"].split(';', ',', '\n')),
            parts = ids(row["parts"]),
            waitsFor = ids(row["waits for"]),
            container = row["only parts"].lowercase() in DONE_WORDS,
            partsInOrder = row["in order"].lowercase() in DONE_WORDS,
        )
    }

    // What another row can call a row by.
    val names = mutableMapOf<String, String>()
    for ((row, task) in kept) {
        val url = row["url"]
        val number = url.substringAfterLast('/').toIntOrNull()
        val repo = url.substringBeforeLast("/issues/", "").substringAfter("github.com/", "")
        listOfNotNull(
            row["id"].ifEmpty { null }, url.ifEmpty { null },
            number?.takeIf { repo.isNotEmpty() }?.let { "$repo#$it" }, task.title,
        ).forEach { names.putIfAbsent(it.lowercase(), task.id) }
    }
    val under = mutableMapOf<String, MutableList<String>>()
    val groups = linkedMapOf<String, String>()
    for ((row, task) in kept) {
        for (column in WHOLE_COLUMNS) {
            val value = row[column]
            if (value.isEmpty()) continue
            val whole = names[value.lowercase()]
                ?: importId("table-group", value.lowercase()).also { groups.putIfAbsent(it, value) }
            if (whole != task.id) under.getOrPut(whole) { mutableListOf() } += task.id
        }
    }
    val tasks = kept.map { (_, task) ->
        under[task.id]?.let { task.copy(parts = (task.parts + it).distinct()) } ?: task
    }.distinctBy { it.id }
    val done = tasks.filter { it.completed }.mapTo(mutableSetOf()) { it.id }
    val made = groups.mapNotNull { (id, value) ->
        val parts = under[id].orEmpty().distinct()
        title(value)?.let { ImportedTask(id, it, completed = done.containsAll(parts), parts = parts, container = true) }
    }
    return ImportBundle(
        if (delimiter == '\t') "TSV" else "CSV", tasks + made,
        untitled(blank) + if (badDates == 0) emptyList() else listOf("$badDates dates not understood, left empty"),
    )
}

private val BULLET = Regex("""^(?:[-*+•]|\d+[.)])(?:\s+|$)""")
private val BOX = Regex("""^\[([ xX]?)](?:\s+|$)""")

/** Typed or pasted lines: one indented further than the one above is a part of it. Bullets,
 * numbers and check boxes are read and dropped. [newId] names each. */
fun parseLines(text: String, newId: () -> String): ImportBundle {
    val tasks = mutableListOf<ImportedTask>()
    val parts = mutableMapOf<Int, MutableList<String>>()
    // Indent and place in [tasks] of the lines this one could be under.
    val above = ArrayDeque<Pair<Int, Int>>()
    for (line in text.replace("\u0000", "").lineSequence()) {
        var rest = line.trimStart()
        val indent = line.take(line.length - rest.length).fold(0) { width, c -> width + if (c == '\t') 4 else 1 }
        rest = rest.replaceFirst(BULLET, "")
        val box = BOX.find(rest)
        if (box != null) rest = rest.substring(box.value.length)
        val name = title(rest) ?: continue
        while (above.isNotEmpty() && above.last().first >= indent) above.removeLast()
        val task = ImportedTask(newId(), name, completed = box?.groupValues?.get(1)?.equals("x", true) == true)
        above.lastOrNull()?.let { parts.getOrPut(it.second) { mutableListOf() } += task.id }
        above.addLast(indent to tasks.size)
        tasks += task
        require(tasks.size <= MAX_IMPORT) { "More than $MAX_IMPORT lines" }
    }
    return ImportBundle("Pasted lines", tasks.mapIndexed { i, task -> parts[i]?.let { task.copy(parts = it) } ?: task })
}
