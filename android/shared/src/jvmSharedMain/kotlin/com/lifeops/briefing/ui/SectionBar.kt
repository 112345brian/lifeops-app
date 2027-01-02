package com.lifeops.briefing.ui

import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Text
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** An optional part of a form, opened by its icon. [has] is whether it holds anything. */
class FormSection(val key: String, val label: String, val icon: ImageVector, val has: Boolean)

/** Which parts are open. One that holds something is open, and stays open while it is being emptied. */
class OpenSections(private val open: Set<String>, val toggle: (String) -> Unit) {
    fun shows(section: FormSection) = section.has || section.key in open
}

@Composable
fun rememberOpenSections(key: String?, sections: List<FormSection>): OpenSections {
    var open by rememberSaveable(key) { mutableStateOf("") }
    val keys = open.split(' ').filter { it.isNotEmpty() }.toSet()
    val filled = sections.filter { it.has }.map { it.key }
    SideEffect { if (!keys.containsAll(filled)) open = (keys + filled).joinToString(" ") }
    return OpenSections(keys) { picked -> open = (if (picked in keys) keys - picked else keys + picked).joinToString(" ") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SectionBar(sections: List<FormSection>, open: OpenSections) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        sections.forEach { section ->
            FilledIconToggleButton(
                checked = open.shows(section),
                onCheckedChange = { open.toggle(section.key) },
                colors = IconButtonDefaults.filledIconToggleButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Both named: the default icon colour is the page's ink, which the light theme's primary is too.
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) { Icon(section.icon, contentDescription = section.label) }
        }
    }
}

// Material's own shapes: the icon set the app ships with lacks these.
private fun icon(name: String, path: String) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

object FormIcons {
    val Tag = icon("tag", "M17.63 5.84C17.27 5.33 16.67 5 16 5L5 5.01C3.9 5.01 3 5.9 3 7v10c0 1.1 0.9 1.99 2 1.99L16 19c0.67 0 1.27-0.33 1.63-0.84L22 12l-4.37-6.16zM16 17H5V7h11l3.55 5L16 17z")
    val Notes = icon("notes", "M14 17H4v2h10v-2zm6-8H4v2h16V9zM4 15h16v-2H4v2zM4 5v2h16V5H4z")
    val Repeat = icon("repeat", "M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z")
    val Waits = icon("waits", "M6 2v6h0.01L6 8.01 10 12l-4 4 0.01 0.01H6V22h12v-5.99h-0.01L18 16l-4-4 4-3.99-0.01-0.01H18V2H6zm10 14.5V20H8v-3.5l4-4 4 4zm-4-5l-4-4V4h8v3.5l-4 4z")
    val Place = Icons.Default.Place
    val Money = icon("money", "M21 7.28V5c0-1.1-0.9-2-2-2H5c-1.11 0-2 0.9-2 2v14c0 1.1 0.89 2 2 2h14c1.1 0 2-0.9 2-2v-2.28c0.59-0.35 1-0.98 1-1.72V9c0-0.74-0.41-1.37-1-1.72zM20 9v6h-7V9h7zM5 19V5h14v2h-6c-1.1 0-2 0.9-2 2v6c0 1.1 0.9 2 2 2h6v2H5z")
    val More = icon("more", "M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z")
    val Subtasks = icon("subtasks", "M22 7h-9v2h9V7zm0 8h-9v2h9v-2zM5.54 11L2 7.46l1.41-1.41 2.12 2.12 4.24-4.24 1.41 1.41L5.54 11zm0 8L2 15.46l1.41-1.41 2.12 2.12 4.24-4.24 1.41 1.41L5.54 19z")
    val Split = icon("split", "M22 11V3h-7v3H9V3H2v8h7V8h2v10h4v3h7v-8h-7v3h-2V8h2v3z")
    val Ruler = icon("ruler", "M21 6H3c-1.1 0-2 0.9-2 2v8c0 1.1 0.9 2 2 2h18c1.1 0 2-0.9 2-2V8c0-1.1-0.9-2-2-2zm0 10H3V8h2v4h2V8h2v4h2V8h2v4h2V8h2v4h2V8h2v8z")
    val Attach = icon("attach", "M16.5 6v11.5c0 2.21-1.79 4-4 4s-4-1.79-4-4V5c0-1.38 1.12-2.5 2.5-2.5s2.5 1.12 2.5 2.5v10.5c0 0.55-0.45 1-1 1s-1-0.45-1-1V6H10v9.5c0 1.38 1.12 2.5 2.5 2.5s2.5-1.12 2.5-2.5V5c0-2.21-1.79-4-4-4S7 2.79 7 5v12.5c0 3.04 2.46 5.5 5.5 5.5s5.5-2.46 5.5-5.5V6h-1.5z")
}

/** The form's main button, with a round one beside it that saves and starts another. */
@Composable
fun SaveBar(label: String, enabled: Boolean, modifier: Modifier = Modifier, onAnother: (() -> Unit)?, onSave: () -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onSave, enabled = enabled, modifier = Modifier.weight(1f)) { Text(label) }
        if (onAnother != null) FilledIconButton(onClick = onAnother, enabled = enabled) {
            Icon(Icons.Default.Add, contentDescription = "Save and add another")
        }
    }
}

/** One group of fields. */
@Composable
fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}
