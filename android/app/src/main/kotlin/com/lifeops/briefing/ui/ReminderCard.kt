package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lifeops.briefing.TaskReminder
import com.lifeops.briefing.taskReminders
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The "before the due date" choices, in minutes. */
private val REMINDER_OFFSETS = listOf(0L, 10L, 60L, 24 * 60L, 7 * 24 * 60L)

internal fun beforeWords(minutes: Long): String {
    if (minutes == 0L) return "At the due time"
    val (count, unit) = when {
        minutes % (7 * 24 * 60) == 0L -> minutes / (7 * 24 * 60) to "week"
        minutes % (24 * 60) == 0L -> minutes / (24 * 60) to "day"
        minutes % 60 == 0L -> minutes / 60 to "hour"
        else -> minutes to "minute"
    }
    return "$count $unit${if (count == 1L) "" else "s"} before"
}

/** Every readable reminder, those waiting for a due date too. With the deadline
 * taken as 0, one before it falls due at minus its offset. */
internal fun listedReminders(json: String): List<TaskReminder> = taskReminders(json, 0L)

internal fun reminderWords(reminder: TaskReminder, hasDeadline: Boolean, zone: ZoneId): String =
    if (reminder.relative) {
        beforeWords(-reminder.due / 60_000) + if (hasDeadline) "" else " (needs a due date)"
    } else {
        DateTimeFormatter.ofPattern("EEE MMM d, h:mm a").format(Instant.ofEpochMilli(reminder.due).atZone(zone))
    }

/** The offsets still worth offering: none without a due date, and none twice. */
internal fun offeredOffsets(json: String, hasDeadline: Boolean): List<Long> {
    if (!hasDeadline) return emptyList()
    val held = listedReminders(json).mapTo(mutableSetOf()) { it.spec }
    return REMINDER_OFFSETS.filter { "before$it" !in held }
}

/** The stored entries as they are, readable or not; null when the text is not a list. */
private fun entries(json: String): List<Any?>? = try {
    JSONArray(json).let { array -> (0 until array.length()).map { array.opt(it) } }
} catch (e: JSONException) {
    null
}

private fun stored(entries: List<Any?>): String = JSONArray().also { array -> entries.forEach { array.put(it) } }.toString()

private fun spec(entry: Any?): String? = (entry as? JSONObject)?.let { listedReminders("[$it]").firstOrNull()?.spec }

private fun adding(json: String, entry: JSONObject): String {
    val added = spec(entry) ?: return json
    val held = entries(json).orEmpty()
    return if (held.any { spec(it) == added }) json else stored(held + entry)
}

internal fun withReminderAt(json: String, millis: Long): String = adding(json, JSONObject().put("at", millis))

internal fun withReminderBefore(json: String, minutes: Long): String = adding(json, JSONObject().put("before", minutes))

/** Takes out the reminder [spec] names and leaves every other entry as it was. */
internal fun withoutReminder(json: String, spec: String): String {
    val held = entries(json) ?: return json
    return stored(held.filter { spec(it) != spec })
}

/** A saved task's reminders. Each change is saved at once, as an edit of the stored text. */
@Composable
internal fun ReminderCard(
    json: String,
    hasDeadline: Boolean,
    now: Instant,
    enabled: Boolean,
    zone: ZoneId,
    onChange: ((String) -> String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // The time being picked, as text so that rotating keeps it.
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    FormCard {
        FieldRow("Remind me") {
            Box {
                TextButton(enabled = enabled, onClick = { menu = true }) { Text("Add reminder") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    offeredOffsets(json, hasDeadline).forEach { minutes ->
                        DropdownMenuItem(text = { Text(beforeWords(minutes)) }, onClick = {
                            menu = false
                            onChange { withReminderBefore(it, minutes) }
                        })
                    }
                    DropdownMenuItem(text = { Text("At a time") }, onClick = {
                        menu = false
                        picking = LocalDateTime.ofInstant(now, zone).toLocalDate().plusDays(1).atTime(9, 0).toString()
                    })
                }
            }
        }
        listedReminders(json).forEach { reminder ->
            val words = reminderWords(reminder, hasDeadline, zone)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(words, Modifier.weight(1f))
                IconButton(enabled = enabled, onClick = { onChange { withoutReminder(it, reminder.spec) } }) {
                    Icon(Icons.Default.Close, contentDescription = "Remove reminder: $words")
                }
            }
        }
        picking?.let { text ->
            val at = LocalDateTime.parse(text)
            val moment = at.atZone(zone).toInstant()
            val ahead = moment.isAfter(now)
            FieldRow("At") {
                DateButton(at.toLocalDate(), "Date", plain = true) { picking = it.atTime(at.toLocalTime()).toString() }
                TimeButton(at.toLocalTime(), plain = true) { picking = at.toLocalDate().atTime(it).toString() }
            }
            if (!ahead) Text("Pick a time ahead.", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { picking = null }) { Text("Cancel") }
                TextButton(enabled = enabled && ahead, onClick = {
                    picking = null
                    onChange { withReminderAt(it, moment.toEpochMilli()) }
                }) { Text("Set reminder") }
            }
        }
    }
}
