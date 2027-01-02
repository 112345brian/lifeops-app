package com.lifeops.briefing.io

import com.lifeops.briefing.sync.SyncTask
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** One task as a file describes it. [parts] and [waitsFor] are ids, of this file or already here. */
data class ImportedTask(
    val id: String,
    val title: String,
    val notes: String? = null,
    val start: Long? = null,
    val deadline: Long? = null,
    val completed: Boolean = false,
    val completedAt: Long? = null,
    val createdAt: Long? = null,
    val minutes: Long? = null,
    val priority: Int = 0,
    val tags: List<String> = emptyList(),
    val parts: List<String> = emptyList(),
    val waitsFor: List<String> = emptyList(),
    /** A list or milestone: no time of its own. */
    val container: Boolean = false,
    val partsInOrder: Boolean = false,
    /** The whole record, from a LifeOps export; the other fields then only describe it. */
    val full: SyncTask? = null,
)

/** What one file or paste holds. */
data class ImportBundle(
    val format: String,
    val tasks: List<ImportedTask>,
    /** What was left out and why, to show before importing. */
    val warnings: List<String> = emptyList(),
    /** Of [tasks], those that are a part of no other one in it. */
    val roots: List<String> = tasks.map { it.id }.let { all ->
        val held = tasks.flatMapTo(mutableSetOf()) { it.parts }
        all.filter { it !in held }
    },
)

/** The same for the same thing in the same file, which is how a second import adds nothing. */
internal fun importId(source: String, key: String): String = "local:imp-" +
    MessageDigest.getInstance("SHA-256").digest("$source\u0001$key".toByteArray()).take(12)
        .joinToString("") { "%02x".format(it) }

private val WORDY = listOf("MMM d, yyyy", "MMMM d, yyyy", "d MMM yyyy", "d MMMM yyyy", "yyyy/M/d")
    .map { DateTimeFormatter.ofPattern(it, Locale.US) }

/** A date or date and time as exports write it; a date alone is the end or start of that day.
 * Null for anything else, slashed day and month included: their order cannot be told. */
internal fun parseWhen(text: String, zone: ZoneId, endOfDay: Boolean): Long? {
    val value = text.trim()
    if (value.isEmpty()) return null
    fun <T> attempt(parse: () -> T): T? = try {
        parse()
    } catch (e: DateTimeParseException) {
        null
    }
    attempt { OffsetDateTime.parse(value).toInstant().toEpochMilli() }?.let { return it }
    val local = attempt { LocalDateTime.parse(value.replace(' ', 'T')) }
        ?: (attempt { LocalDate.parse(value) } ?: WORDY.firstNotNullOfOrNull { format -> attempt { LocalDate.parse(value, format) } })
            ?.let { if (endOfDay) it.atTime(23, 59) else it.atStartOfDay() }
    return local?.atZone(zone)?.toInstant()?.toEpochMilli()
}
