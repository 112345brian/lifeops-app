package com.lifeops.desktop

import com.lifeops.briefing.ui.EveryStepper
import com.lifeops.briefing.ui.TimesStepper
import com.lifeops.briefing.ui.ReadTint
import com.lifeops.briefing.ui.REPEAT_PRESETS
import com.lifeops.briefing.ui.HabitChoices
import com.lifeops.briefing.ui.NextStart
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.details
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The rest of what the add and edit forms save. Null leaves a field as it is. */
data class TaskExtras(
    val hours: String? = null,
    val wholeBlock: Boolean? = null,
    val minimumBlockMillis: Long? = null,
    val dropIfMissed: Boolean? = null,
    /** A repeat rule; blank for none. */
    val repeat: String? = null,
    val details: TaskDetails? = null,
    /** What an edit form held when it opened; null writes every field given. */
    val opened: TaskFormResult? = null,
    /** Locked times, as SyncTask.pinnedBlocksJson; null leaves them. */
    val pins: String? = null,
    /** Chosen from the form's menu or checkbox; [TaskStore.edit] carries it out. */
    val action: FormAction? = null,
    /** A new task the user asked to have broken down. */
    val breakDown: Boolean = false,
    /** What the task waits for; null leaves it. */
    val waitsFor: List<String>? = null,
    /** A new task's priority was chosen, Normal included, so no tag gives one. */
    val priorityPicked: Boolean = false,
    /** For a new task: the one it is to be a part of. */
    val partOf: String? = null,
) {
    /** What differs from [was]; details are taken one by one onto those of [current]. */
    internal fun changedFrom(was: TaskExtras, current: SyncTask?): TaskExtras {
        fun <T> picked(old: T, new: T, there: T) = if (old != new) new else there
        val old = was.details
        val new = details
        val merged = if (old == null || new == null || current == null) new else current.details.let { now ->
            if (old == new) null else TaskDetails(
                picked(old.notes, new.notes, now.notes), picked(old.location, new.location, now.location),
                picked(old.colour, new.colour, now.colour),
                picked(old.bufferBeforeMinutes, new.bufferBeforeMinutes, now.bufferBeforeMinutes),
                picked(old.bufferAfterMinutes, new.bufferAfterMinutes, now.bufferAfterMinutes),
            )
        }
        return TaskExtras(
            hours.takeIf { it != was.hours }, wholeBlock, minimumBlockMillis,
            // With a new repeat the flag is a choice about it, even when it reads the same.
            dropIfMissed.takeIf { it != was.dropIfMissed || repeat != was.repeat }, repeat.takeIf { it != was.repeat }, merged,
            pins = pins.takeIf { it != was.pins }, action = action,
            waitsFor = waitsFor.takeIf { it != was.waitsFor },
        )
    }
}

enum class FormAction { DUPLICATE, DELETE, COMPLETE, REOPEN }

/** [picked] for a task due at [deadline], keeping how early the [old] rule opened each one.
 * A monthly rule keeps its day while the due date does not move: the 31st stays the
 * 31st when changed in a short month. */
internal fun repeatFor(picked: String, old: String?, oldDeadline: Long?, deadline: Long?, zone: ZoneId): String? {
    if (picked.isBlank()) return null
    val rule = requireNotNull(Recurrence.parse(picked)) { "Unreadable repeat" }
    fun date(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val before = Recurrence.parse(old)
    val unmoved = oldDeadline != null && deadline != null && date(oldDeadline) == date(deadline)
    // A day given with the rule wins; one copied over to a new date does not.
    val kept = if (unmoved) rule.dayOfMonth ?: before?.takeIf { it.unit == Recurrence.Unit.MONTH }?.dayOfMonth else null
    return rule.copy(
        dayOfMonth = if (rule.unit == Recurrence.Unit.MONTH) kept ?: deadline?.let { date(it).dayOfMonth } ?: rule.dayOfMonth else null,
        leadMinutes = (rule.leadMinutes ?: before?.leadMinutes).takeIf { rule.times == 1 },
        // A typed or picked rule does not say what was already done.
        doneOn = if (rule.times > 1) rule.doneOn.ifEmpty { before?.doneOn.orEmpty() } else emptySet(),
    ).toJson()
}

/** The same repeat choices as the phone's form. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RepeatFields(
    repeat: Recurrence?, hasDeadline: Boolean, start: NextStart, offerNotBefore: Boolean,
    onStart: (NextStart) -> Unit, read: Boolean = false, onPick: (Recurrence?) -> Unit,
) {
    FieldRow("Repeat") {
        val current = repeat?.let { r -> r.unit to r.weekdays }
        ReadTint(read) {
            Pick(REPEAT_PRESETS.firstOrNull { it.first == current }?.second ?: "Custom", REPEAT_PRESETS) { picked ->
                // Picking what is already there keeps its interval, days and end.
                if (picked != current) onPick(picked?.let { (unit, weekdays) -> Recurrence(1, unit, afterDone = repeat?.afterDone == true, weekdays = weekdays) })
            }
        }
    }
    val rule = repeat ?: return
    HabitChoices(rule, start, hasDeadline, offerNotBefore, onAfterDone = { onPick(rule.copy(afterDone = it)) }, onStart = onStart)
    if (!rule.weekdays) EveryStepper(rule.every, rule.unit.name.lowercase()) { onPick(rule.copy(every = it)) }
    if (rule.unit == Recurrence.Unit.DAY && !rule.weekdays) TimesStepper(rule.times) { onPick(rule.timesPer(it)) }
    if (rule.unit == Recurrence.Unit.WEEK) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DayOfWeek.values().forEach { day ->
                FilterChip(selected = day in rule.days, label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.US)) },
                    onClick = { onPick(rule.copy(days = if (day in rule.days) rule.days - day else rule.days + day)) })
            }
        }
    }
}
