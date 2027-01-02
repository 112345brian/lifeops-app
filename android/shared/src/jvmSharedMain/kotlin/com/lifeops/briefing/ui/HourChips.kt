package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.clockText
import com.lifeops.briefing.scheduling.namesSets
import java.time.LocalTime

private val TIME = Regex("""(\d{1,2}):(\d{2})""")

private val WHEEL_ROW = 40.dp

/** [spec] as typed weekly hours, with the times read the same everywhere. */
private fun ownWords(spec: String) =
    TIME.replace(spec) { clockText(LocalTime.of(it.groupValues[1].toInt() % 24, it.groupValues[2].toInt() % 60)) }

/** The hours one of which can be picked, and which is picked now. A value not offered (several sets,
 * or typed hours) has a row of its own. */
internal fun hourOptions(sets: HourSets, value: String): Pair<List<Pair<String, String>>, Int> {
    val picked = if (namesSets(value)) sets.picked(value) else emptyList()
    val plain = listOf("" to "Default") + sets.sets.map { sets.toggled("", it.id) to it.name } + (ANY_TIME to "Any time")
    val at = when {
        value.isBlank() || (namesSets(value) && picked.isEmpty()) -> 0
        picked.size == 1 -> 1 + sets.sets.indexOfFirst { it.id == picked.single().id }
        value == ANY_TIME -> plain.lastIndex
        else -> -1
    }
    if (at >= 0) return plain to at
    val own = if (picked.size > 1) picked.joinToString(", ") { it.name } else ownWords(value)
    return plain + (value to own) to plain.size
}

/**
 * A task's hours as a wheel: scroll or tap, and the middle row is what is picked.
 * A value the wheel does not offer (several sets, or typed hours) has a row of its
 * own, so opening the form changes nothing.
 */
@Composable
fun HourWheel(sets: HourSets, value: String, onPick: (String) -> Unit) {
    val (options, selected) = hourOptions(sets, value)

    val state = rememberLazyListState(selected)
    val rowPx = with(LocalDensity.current) { WHEEL_ROW.toPx() }
    val current by rememberUpdatedState(selected)
    val offered by rememberUpdatedState(options)
    val pick by rememberUpdatedState(onPick)
    // With a row of padding above, the first visible row is the middle one.
    fun middle() = state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > rowPx / 2) 1 else 0
    LaunchedEffect(selected) { if (!state.isScrollInProgress && middle() != selected) state.scrollToItem(selected) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.drop(1).filter { !it }.collect {
            val stopped = middle().coerceIn(0, offered.lastIndex)
            if (stopped != current) pick(offered[stopped].first)
        }
    }
    Box(Modifier.width(180.dp).height(WHEEL_ROW * 3), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(WHEEL_ROW)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), RoundedCornerShape(6.dp)))
        LazyColumn(
            Modifier.fillMaxSize(), state, contentPadding = PaddingValues(vertical = WHEEL_ROW),
            flingBehavior = rememberSnapFlingBehavior(state),
        ) {
            itemsIndexed(options) { index, (spec, name) ->
                Box(
                    Modifier.fillMaxWidth().height(WHEEL_ROW)
                        .selectable(selected = index == selected, onClick = { onPick(spec) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (index == selected) 1f else 0.4f),
                        fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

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
            Text(ownWords(own))
        })
    }
}
