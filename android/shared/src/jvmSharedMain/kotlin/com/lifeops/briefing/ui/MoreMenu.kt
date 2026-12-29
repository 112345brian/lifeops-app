package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.staticCompositionLocalOf

/** Tests read a menu's items here: an open popup never lets Robolectric go idle. */
val LocalMenuItems = staticCompositionLocalOf<((List<Pair<String, () -> Unit>>) -> Unit)?> { null }

/** The less used of a screen's actions, behind one button. */
@Composable
fun MoreMenu(items: List<Pair<String, () -> Unit>>, enabled: Boolean = true) {
    LocalMenuItems.current?.invoke(items)
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "More" }) { Text("⋮") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { (label, act) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; act() })
            }
        }
    }
}
