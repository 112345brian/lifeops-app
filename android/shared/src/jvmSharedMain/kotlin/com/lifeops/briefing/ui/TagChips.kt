package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.tags.matchTags

/** Every tag, for rows, blocks and pickers. Empty where none is provided. */
val LocalTags = staticCompositionLocalOf<List<TagInfo>> { emptyList() }

/** The colour of the first of [tagged] that has one, or null. */
fun List<TagInfo>.colourOf(tagged: List<String>): Long? =
    tagged.firstNotNullOfOrNull { name -> firstOrNull { it.name == name }?.argb }

/** The tags a picker offers: all of them, the unused ones too. */
@Composable
fun allTagNames(tasks: List<SyncTask>): List<String> =
    (LocalTags.current.map { it.name } + tagNames(tasks)).distinct().sortedBy { it.lowercase() }

/**
 * What a form's tag chips changed, as two newline separated lists so that it can
 * be saved. A tag held or typed in the line is on until taken off.
 */
data class TagPick(val added: String = "", val removed: String = "") {
    /** [held] first, then those typed, then those picked: where two disagree the earlier wins. */
    fun applied(held: List<String>, typed: List<String>, known: List<String>): List<String> {
        val off = removed.split('\n').toSet()
        return matchTags(held + typed + added.split('\n'), known).filter { it !in off }
    }

    fun toggled(tag: String, on: Boolean): TagPick {
        fun String.with(name: String) = split('\n').filter { it.isNotEmpty() && it != name } + name
        fun String.without(name: String) = split('\n').filter { it.isNotEmpty() && it != name }
        return if (on) TagPick(added.with(tag).joinToString("\n"), removed.without(tag).joinToString("\n"))
        else TagPick(added.without(tag).joinToString("\n"), removed.with(tag).joinToString("\n"))
    }
}

/** A chip for each tag, on or off, and one that takes a new name. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagChips(
    chosen: List<String>, known: List<String>,
    /** A name typed and not yet confirmed, which the form saves too. */
    onTyping: (String) -> Unit = {},
    onToggle: (tag: String, on: Boolean) -> Unit,
) {
    var typing by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    val tags = LocalTags.current
    fun add() {
        cleanTag(typed)?.let { name -> onToggle(matchTags(listOf(name), known + chosen).single(), true) }
        typed = ""
        typing = false
        onTyping("")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (known + chosen).distinct().forEach { tag ->
            val on = tag in chosen
            FilterChip(selected = on, onClick = { onToggle(tag, !on) }, label = { Text(tag) },
                leadingIcon = tags.colourOf(listOf(tag))?.let { colour ->
                    { Box(Modifier.size(10.dp).background(Color(colour), CircleShape)) }
                })
        }
        if (typing) {
            OutlinedTextField(typed, { typed = it; onTyping(it) }, Modifier.width(160.dp).align(Alignment.CenterVertically),
                singleLine = true, placeholder = { Text("Tag") },
                trailingIcon = { IconButton(onClick = { add() }) { Icon(Icons.Default.Check, contentDescription = "Add tag") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }))
        } else {
            FilterChip(selected = false, onClick = { typing = true },
                label = { Icon(Icons.Default.Add, contentDescription = "New tag", Modifier.size(18.dp)) })
        }
    }
}
