package com.lifeops.briefing.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far ahead a fling looks for where to come to rest. */
private const val FLING_SECONDS = 0.15f
/** A trackpad that has sent nothing for this long has let go. */
private const val WHEEL_IDLE_MILLIS = 150L

/**
 * Where a sideways movement comes to rest, in columns from where it began:
 * a whole number of [unit]s. [travelled] is how far the content has gone
 * (positive: to the right, toward earlier days) and [velocity] is in columns a
 * second. Where a unit fills the screen (a day, or a week), a sixth of it is
 * enough to turn the page and a fling turns only one; else the nearest day.
 */
internal fun settleColumns(travelled: Float, velocity: Float, unit: Int, shown: Int): Int {
    val fling = (velocity * FLING_SECONDS).coerceIn(-shown.toFloat(), shown.toFloat())
    val units = (travelled + fling) / unit
    val page = unit == shown
    var count = floor(abs(units) + 1 - if (page) 1f / 6 else 0.5f).toInt()
    if (page) count = count.coerceAtMost(max(1, ceil(abs(travelled) / unit).toInt()))
    return (if (units < 0) -count else count) * unit
}

/**
 * The calendar's sideways position while it is being moved, shared by the day
 * names, the all-day row and the hours. [offset] is in columns and always less
 * than one [unit] (a day, or seven in week view): each whole one crossed is
 * handed to [step] at once. At rest it is zero and only the days shown are drawn.
 */
internal class DayPan(
    val shown: Int,
    val unit: Int,
    private val scope: CoroutineScope,
    private val step: (forward: Boolean) -> Unit,
) {
    var offset by mutableStateOf(0f)
        private set
    var moving by mutableStateOf(false)
        private set
    private var travelled = 0f
    private var wheeling = false
    private var job: Job? = null

    /** Days to draw on each side of the ones shown. */
    val buffer: Int get() = if (moving) unit else 0

    fun start() {
        job?.cancel()
        wheeling = false
        travelled = offset
        moving = true
    }

    fun drag(columns: Float) {
        offset += columns
        travelled += columns
        while (offset >= unit) { step(false); offset -= unit }
        while (offset <= -unit) { step(true); offset += unit }
    }

    /** Lets go: the calendar glides to a whole day, or week. */
    fun release(velocity: Float = 0f) {
        wheeling = false
        val rest = settleColumns(travelled, velocity, unit, shown) - travelled
        job = scope.launch {
            var last = 0f
            animate(0f, rest, animationSpec = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.001f)) { value, _ ->
                drag(value - last)
                last = value
            }
            // The last step can fall a rounding error short of a whole unit.
            if (abs(offset) > unit / 2f) step(offset < 0)
            offset = 0f
            moving = false
        }
    }

    /** A trackpad's scroll, which has no end of its own: it ends when it pauses. */
    fun wheel(columns: Float) {
        if (wheeling) job?.cancel() else start()
        wheeling = true
        drag(columns)
        job = scope.launch {
            delay(WHEEL_IDLE_MILLIS)
            release()
        }
    }

    /** Back to rest where it is, for a jump to another date. */
    fun stop() {
        job?.cancel()
        wheeling = false
        offset = 0f
        moving = false
    }
}

/** The part of a row that moves sideways; what leaves it is cut off. */
@Composable
internal fun PanViewport(pan: DayPan, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.then(if (pan.moving) Modifier.clipToBounds() else Modifier)) { content() }
}

/** Lays [columns] day columns across a viewport that holds [DayPan.shown], centred and moved by the pan. */
internal fun Modifier.panned(pan: DayPan, columns: Int): Modifier = layout { measurable, constraints ->
    val column = constraints.maxWidth / pan.shown.toFloat()
    val width = (column * columns).roundToInt()
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    val before = (columns - pan.shown) / 2
    layout(constraints.maxWidth, placeable.height) {
        placeable.place(((pan.offset - before) * column).roundToInt(), 0)
    }
}
