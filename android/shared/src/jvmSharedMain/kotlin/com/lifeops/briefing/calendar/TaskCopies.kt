package com.lifeops.briefing.calendar

import com.lifeops.briefing.sync.SyncTask
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/*
 * One-way copies of tasks in the phone's calendars: which calendar a task goes
 * to, which entries it should have there, and which of the entries found are
 * ours. Everything here is pure; the phone reads and writes.
 *
 * The choice is a task's [SyncTask.syncCalendar], else the first of its tags
 * that has a setting, else the default; [NO_CALENDAR] at any of these means
 * the task is not copied. A calendar is named by [calendarRef], which is the
 * same on every phone signed in to the account, unlike its row id, and holds
 * no address.
 *
 * An entry is ours only if its description carries our [CopyMarker]. The user's
 * other entries are never changed.
 */

const val NO_CALENDAR = "none"

/** Synced settings, beside the tags' own. A blank value says "not set". */
const val DEFAULT_CALENDAR_KEY = "calendar:default"
const val TAG_CALENDAR_KEY = "tagcalendar:"
/** Names this user's entries, so that another person's LifeOps is left alone. */
const val CALENDAR_OWNER_KEY = "calendar:owner"
/** "true" to book one planned block at a time, see [booked]. */
const val ONE_BLOCK_KEY = "calendar:oneBlock"

/** How far ahead entries are written. */
val COPIES_AHEAD: Duration = Duration.ofDays(28)

/** A planned time that moved by less than this has not moved. */
private val SAME: Long = Duration.ofMinutes(5).toMillis()

private fun hash(text: String, bytes: Int): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(bytes).joinToString("") { "%02x".format(it) }

fun calendarHash(accountType: String, account: String, owner: String): String =
    hash("$accountType\n${account.lowercase()}\n${owner.lowercase()}", 8)

/** What is stored for a calendar; [name] is only for showing it where it is missing. */
fun calendarRef(hash: String, name: String): String = "cal:$hash:${name.takeIf { '@' !in it }.orEmpty()}"

fun refHash(ref: String): String? = ref.split(':', limit = 3).takeIf { it.size == 3 && it[0] == "cal" }?.get(1)

fun refName(ref: String): String = ref.split(':', limit = 3).getOrNull(2).orEmpty().ifBlank { "Another calendar" }

/** The calendar [task] is copied to, as a ref; null when it is not copied. */
fun chosenCalendar(task: SyncTask, settings: Map<String, String>): String? {
    fun String?.set() = this?.takeIf { it.isNotBlank() }
    val choice = task.syncCalendar.set()
        ?: task.tags.firstNotNullOfOrNull { settings[TAG_CALENDAR_KEY + it].set() }
        ?: settings[DEFAULT_CALENDAR_KEY].set()
    return choice?.takeIf { it != NO_CALENDAR }
}

/** Whether anything was ever chosen. Until then no calendar is looked at. */
fun copiesConfigured(tasks: List<SyncTask>, settings: Map<String, String>): Boolean =
    !settings[CALENDAR_OWNER_KEY].isNullOrBlank() || !settings[DEFAULT_CALENDAR_KEY].isNullOrBlank() ||
        settings.any { (key, value) -> key.startsWith(TAG_CALENDAR_KEY) && value.isNotBlank() } ||
        tasks.any { !it.syncCalendar.isNullOrBlank() }

/** One entry a task should have. A [fixed] time is the user's and is kept to the minute. */
data class WantedCopy(
    val task: String, val title: String, val start: Long, val end: Long, val location: String = "",
    val fixed: Boolean = false,
)

/** The entries [plan] asks for: work blocks and fixed times that are not over or done. */
fun wantedCopies(plan: CalendarPlan, now: Instant): List<WantedCopy> {
    val until = now.plus(COPIES_AHEAD)
    return plan.items.mapNotNull { item ->
        val task = item.task ?: return@mapNotNull null
        if (item.done || item.span.end <= now || item.span.start >= until) return@mapNotNull null
        WantedCopy(
            task.id, item.title, item.span.start.toEpochMilli(), item.span.end.toEpochMilli(),
            task.location.orEmpty(), item.pinned,
        )
    }
}

/**
 * Which of [wanted] are written: all, or with [oneBlock] every fixed time and
 * only one planned block of all tasks and calendars, the one under way or next
 * up. Blocks that start together are told apart by end, then task, so that two
 * phones agree.
 */
fun booked(wanted: List<WantedCopy>, oneBlock: Boolean): List<WantedCopy> {
    if (!oneBlock) return wanted
    val (fixed, planned) = wanted.partition { it.fixed }
    return fixed + listOfNotNull(planned.minWithOrNull(compareBy({ it.start }, { it.end }, { it.task })))
}

/**
 * The line in an entry's description that makes it ours: whose it is, which
 * task, which calendar it was written to (a copy the user made elsewhere is
 * theirs), when it was to end, and a print of what was written (an edit shows).
 */
data class CopyMarker(val owner: String, val task: String, val calendar: String, val end: Long, val print: String) {
    fun line(): String =
        "[lifeops-sync owner=$owner task=${URLEncoder.encode(task, "UTF-8")} cal=$calendar end=$end print=$print]"

    fun description(): String = "Copied from LifeOps. Change it there: edits here are overwritten.\n${line()}"

    companion object {
        /** What a search for entries of ours looks for. */
        const val TAG = "[lifeops-sync "
        private val LINE = Regex(
            """\[lifeops-sync owner=([A-Za-z0-9-]+) task=([A-Za-z0-9%+._*-]+) cal=([0-9a-f]+) end=(\d+) print=([0-9a-f]+)]""",
        )

        fun parse(description: String?): CopyMarker? {
            val found = LINE.find(description ?: return null) ?: return null
            val (owner, task, calendar, end, print) = found.destructured
            return runCatching {
                CopyMarker(owner, java.net.URLDecoder.decode(task, "UTF-8"), calendar, end.toLong(), print)
            }.getOrNull()
        }

        fun print(title: String, start: Long, end: Long): String = hash("$start\n$end\n$title", 6)
    }
}

/** An entry found on the phone. */
data class FoundEntry(
    val id: Long, val calendarId: Long, val title: String, val start: Long, val end: Long,
    val location: String, val description: String?, val repeats: Boolean,
)

data class OwnedEntry(val entry: FoundEntry, val marker: CopyMarker) {
    val untouched: Boolean get() = CopyMarker.print(entry.title, entry.start, entry.end) == marker.print
}

/**
 * Which of [found] we wrote. [calendars] are the hashes of the phone's
 * calendars by id. An entry is ours if its marker names the calendar it is in
 * and either [owner] or, after an owner id was lost, a task in [known]. We never
 * write repeating events. Of entries with one and the same marker, those still
 * as written are ours, and a changed one is a copy the user made.
 */
fun ownedEntries(
    found: List<FoundEntry>, calendars: Map<Long, String>, owner: String?, known: Set<String>,
): List<OwnedEntry> = found.mapNotNull { entry ->
    val marker = CopyMarker.parse(entry.description)?.takeIf {
        !entry.repeats && calendars[entry.calendarId] == it.calendar && (it.owner == owner || it.task in known)
    } ?: return@mapNotNull null
    OwnedEntry(entry, marker)
}.groupBy { it.entry.calendarId to it.marker }.values.flatMap { twins ->
    if (twins.size == 1) twins else twins.filter { it.untouched }.ifEmpty { twins.take(1) }
}

/** An entry as it is to be written. */
data class CopyWrite(
    val calendarId: Long, val title: String, val start: Long, val end: Long, val location: String,
    val description: String,
)

data class CopyChanges(
    val insert: List<CopyWrite> = emptyList(),
    val update: List<Pair<Long, CopyWrite>> = emptyList(),
    val delete: List<Long> = emptyList(),
)

/**
 * What brings [owned] in line with [wanted]. [targets] holds, for each task
 * there is, the calendar it goes to on this phone, or null. A task that is gone
 * or not copied loses all its entries, as does a calendar it left. Otherwise an
 * entry that is over stays as a record, and the ones ahead are moved, added or
 * removed to match.
 */
fun copyChanges(
    wanted: List<WantedCopy>, owned: List<OwnedEntry>, targets: Map<String, Long?>,
    calendars: Map<Long, String>, owner: String, now: Instant,
): CopyChanges {
    val at = now.toEpochMilli()
    val insert = mutableListOf<CopyWrite>()
    val update = mutableListOf<Pair<Long, CopyWrite>>()
    val delete = mutableListOf<Long>()
    val byTask = owned.groupBy { it.marker.task }
    val wantedBy = wanted.groupBy { it.task }
    for (task in byTask.keys + wantedBy.keys) {
        val target = targets[task]
        val (here, elsewhere) = byTask[task].orEmpty().partition { it.entry.calendarId == target }
        delete += elsewhere.map { it.entry.id }
        val calendar = target?.let(calendars::get) ?: continue
        val ahead = here.filter { it.marker.end > at }.sortedBy { it.entry.start }.toMutableList()
        val open = wantedBy[task].orEmpty().sortedBy { it.start }.toMutableList()

        fun write(w: WantedCopy, start: Long, end: Long) = CopyWrite(
            target, w.title, start, end, w.location,
            CopyMarker(owner, task, calendar, end, CopyMarker.print(w.title, start, end)).description(),
        )
        fun keep(had: OwnedEntry, w: WantedCopy) {
            val e = had.entry
            var start = w.start
            var end = w.end
            if (had.untouched && !w.fixed) {
                // A block under way keeps the start it had; planning again starts at now.
                if (e.start <= at && w.start <= at + SAME) start = e.start
                if (abs(start - e.start) <= SAME) start = e.start
                if (abs(end - e.end) <= SAME) end = e.end
            }
            val next = write(w, start, end)
            if (e.title != next.title || e.start != next.start || e.end != next.end ||
                e.location != next.location || had.marker != CopyMarker.parse(next.description)
            ) update += e.id to next
        }

        // Entries already right are matched first, so that one new block does not shift the rest.
        for (w in open.toList()) {
            val same = ahead.firstOrNull { it.entry.start == w.start && it.entry.end == w.end } ?: continue
            keep(same, w)
            ahead -= same
            open -= w
        }
        ahead.zip(open).forEach { (had, w) -> keep(had, w) }
        delete += ahead.drop(open.size).map { it.entry.id }
        insert += open.drop(ahead.size).map { write(it, it.start, it.end) }
    }
    return CopyChanges(insert, update, delete)
}
