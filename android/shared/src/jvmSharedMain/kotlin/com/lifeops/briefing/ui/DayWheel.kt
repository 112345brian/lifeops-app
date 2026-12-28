package com.lifeops.briefing.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.pastDayName
import com.lifeops.briefing.pickerDays
import java.time.LocalDate
import kotlinx.coroutines.launch

private val ROW = 44.dp
private const val ROWS = 5

/** A wheel of days, today at the top and nothing later. The middle row is the choice. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MoveDayDialog(current: LocalDate, today: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val days = remember(current, today) { pickerDays(current, today) }
    val state = rememberLazyListState(days.indexOf(current).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    // The padding lets the first and last day reach the middle.
    val middle by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val centre = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - centre) }?.index
                ?: state.firstVisibleItemIndex
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Done on") },
        text = {
            Box(Modifier.fillMaxWidth().height(ROW * ROWS), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().height(ROW).background(Signboard.Yellow, RoundedCornerShape(6.dp)))
                LazyColumn(
                    state = state,
                    flingBehavior = rememberSnapFlingBehavior(state),
                    contentPadding = PaddingValues(vertical = ROW * (ROWS / 2)),
                    modifier = Modifier.fillMaxWidth().height(ROW * ROWS),
                ) {
                    itemsIndexed(days, key = { _, day -> day.toEpochDay() }) { index, day ->
                        Box(
                            Modifier.fillMaxWidth().height(ROW).semantics { selected = index == middle }
                                .clickable { scope.launch { state.animateScrollToItem(index) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            val name = pastDayName(day, today).replaceFirstChar { it.uppercase() }
                            Text(
                                name,
                                color = if (index == middle) Signboard.Charcoal else androidx.compose.ui.graphics.Color.Unspecified,
                                fontWeight = if (index == middle) FontWeight.Black else FontWeight.SemiBold,
                                fontSize = 18.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val day = days[middle.coerceIn(days.indices)]
                if (day != current) onPick(day)
                onDismiss()
            }) { Text("Move") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
