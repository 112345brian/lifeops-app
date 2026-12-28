package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets

/**
 * Picks several scheduling hours, or "Default", or "Any time" on its own. [value]
 * and what [onPick] gets are the stored form; the menu stays open while sets are
 * ticked. [onCustom] adds "Custom" for typed weekly hours.
 */
@Composable
fun HoursPicker(sets: HourSets, value: String, onPick: (String) -> Unit, onCustom: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val picked = if (namesSets(value)) sets.picked(value).map { it.id }.toSet() else emptySet()
    val shown = when {
        value.isBlank() -> "Default"
        namesSets(value) && picked.isEmpty() -> "Default"
        else -> sets.label(value)
    }
    Box {
        TextButton(onClick = { open = true }) { Text(shown) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun item(name: String, on: Boolean, click: () -> Unit) = DropdownMenuItem(
                text = { Text(name) }, onClick = click,
                trailingIcon = if (on) ({ Text("\u2713") }) else null,
            )
            item("Default", shown == "Default") { open = false; onPick("") }
            item("Any time", value == ANY_TIME) { open = false; onPick(ANY_TIME) }
            sets.pools.forEach { set -> item(set.name, set.id in picked) { onPick(sets.toggled(value, set.id)) } }
            if (onCustom != null) item("Custom", false) { open = false; onCustom() }
        }
    }
}
