package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.words
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** The most to work in a day, across all scheduling hours: for every day, for
 * each weekday that differs, and days off. [addDayOff] is the platform's way to pick a date. */
@Composable
fun WorkHoursEditor(
    hours: WorkHours,
    today: LocalDate,
    onChange: (WorkHours) -> Unit,
    addDayOff: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    val step = Duration.ofHours(1)
    val most = Duration.ofHours(16)
    Column {
        Text("Daily max", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Every day", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(enabled = hours.perDay > step,
                onClick = { onChange(hours.withEveryDay(hours.perDay - step)) }) { Text("−") }
            Text(hours.perDay.words())
            TextButton(enabled = hours.perDay < most,
                onClick = { onChange(hours.withEveryDay(hours.perDay + step)) }) { Text("+") }
        }
        DayOfWeek.entries.forEach { day ->
            val time = hours.weekly[day] ?: hours.perDay
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(day.getDisplayName(TextStyle.SHORT, Locale.US), Modifier.weight(1f))
                TextButton(enabled = time > Duration.ZERO,
                    onClick = { onChange(hours.withDay(day, maxOf(Duration.ZERO, time - step))) }) { Text("−") }
                Text(if (time.isZero) "Off" else time.words())
                TextButton(enabled = time < most,
                    onClick = { onChange(hours.withDay(day, minOf(most, time + step))) }) { Text("+") }
            }
        }
        Text("Days off", style = MaterialTheme.typography.titleSmall)
        // Days already gone are dropped the next time the list is changed.
        val upcoming = hours.daysOff.filter { it >= today }.sorted()
        upcoming.forEach { date ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(date.format(DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)), Modifier.weight(1f))
                TextButton(onClick = { onChange(hours.copy(daysOff = upcoming.toSet() - date)) }) { Text("Remove") }
            }
        }
        addDayOff { date -> onChange(hours.copy(daysOff = upcoming.toSet() + date)) }
    }
}
