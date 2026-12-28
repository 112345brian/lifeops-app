package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.clockText
import com.lifeops.briefing.scheduling.namesSets
import java.time.LocalTime

private val TIME = Regex("""(\d{1,2}):(\d{2})""")

/**
 * The one way to say when: "Default", several scheduling hours, or "Any time".
 * [value] and what [onPick] gets are the stored form. Weekly hours typed before
 * show as a chip of their own, and stay until another is picked. A routine has no
 * default to follow, so it passes [hasDefault] false and blank is "Any time".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HourChips(sets: HourSets, value: String, onPick: (String) -> Unit, hasDefault: Boolean = true) {
    val named = namesSets(value)
    val picked = if (named) sets.picked(value).map { it.id }.toSet() else emptySet()
    val none = value.isBlank() || (named && picked.isEmpty())
    val own = value.takeIf { it.isNotBlank() && !named && it != ANY_TIME }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasDefault) FilterChip(selected = none, onClick = { onPick("") }, label = { Text("Default") })
        sets.sets.forEach { set ->
            FilterChip(selected = set.id in picked, onClick = { onPick(sets.toggled(value, set.id)) },
                label = { Text(set.name) })
        }
        FilterChip(selected = value == ANY_TIME || (none && !hasDefault),
            onClick = { onPick(if (hasDefault) ANY_TIME else "") }, label = { Text("Any time") })
        if (own != null) FilterChip(selected = true, onClick = {}, label = {
            // Stored as "mon 09:00-10:00"; times read the same everywhere.
            Text(TIME.replace(own) { clockText(LocalTime.of(it.groupValues[1].toInt() % 24, it.groupValues[2].toInt() % 60)) })
        })
    }
}
