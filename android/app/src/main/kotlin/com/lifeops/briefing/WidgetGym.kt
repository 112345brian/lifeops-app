package com.lifeops.briefing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.GymRing
import kotlin.math.roundToInt
import com.lifeops.briefing.ui.COLOR_OK
import com.lifeops.briefing.ui.gymAccent

internal const val BASE_GYM_BAR_WIDTH_DP = 60

/** Compact proportional meter: filled portion in teal once at/above target,
 * amber while short of it -- same two colors the stat text already used, now
 * a shape instead of just a fraction. Glance's RowScope only exposes an
 * equal (1x) weight modifier, not an arbitrary numeric one, so the fill
 * ratio is expressed as two explicit dp widths instead of weights. */
@Composable
internal fun GymBar(completed: Int, target: Int, scale: Float) {
    val barWidthDp = BASE_GYM_BAR_WIDTH_DP * scale
    val ratio = if (target > 0) (completed.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f
    val filledDp = (barWidthDp * ratio).toInt()
    val barColor = if (completed >= target) COLOR_OK else COLOR_WARN

    // Wrapped in a Column so this whole fallback counts as ONE child of
    // whatever row/column calls it (see the container-child-limit note on
    // AttentionHeader) -- rare path, only used before nextTasks.gymRing has
    // loaded for the first time.
    Column {
        Text(
            text = "Gym ${completed}/${target}",
            // Straight on the screen, not a dark panel, so not the panel's pale ink.
            style = TextStyle(color = Sign.Muted),
        )
        val segments = gymSegments(completed, target)
        if (segments != null) {
            val each = (barWidthDp / target).toInt()
            // Padding rather than spacers: a Glance row holds ten children at most.
            Row(modifier = GlanceModifier.height(6.dp).padding(top = 2.dp)) {
                segments.forEach { filled ->
                    Box(modifier = GlanceModifier.width(each.dp).height(6.dp).padding(end = 2.dp)) {
                        Box(modifier = GlanceModifier.fillMaxSize()
                            .background(if (filled) ColorProvider(barColor) else Sign.Board)) {}
                    }
                }
            }
        } else {
            Row(modifier = GlanceModifier.height(6.dp).padding(top = 2.dp)) {
                if (filledDp > 0) {
                    Box(modifier = GlanceModifier.width(filledDp.dp).height(6.dp)
                        .background(ColorProvider(barColor))) {}
                }
                if (filledDp < barWidthDp.toInt()) {
                    Box(modifier = GlanceModifier.width((barWidthDp.toInt() - filledDp).dp).height(6.dp)
                        .background(Sign.Board)) {}
                }
            }
        }
    }
}

// 48dp matches Material's large-icon / minimum-touch-target size. This is the height of the
// ring and the word under it together, which is what WidgetHeights budgets for the row.
// Stroke is ~10% of the diameter, as fitness-ring widgets weight their rings.
internal const val BASE_GYM_RING_SIZE_DP = 48

internal const val BASE_GYM_RING_STROKE_DP = 5

internal const val GYM_RING_MIN_DP = 28f

// Enough pixels for the largest ring on a dense screen; 96 drew it soft.
internal const val GYM_PROGRESS_RING_BITMAP_PX = 288

internal const val GYM_PROGRESS_RING_STROKE_PX = 30f

/** Track of the ring drawn straight on [Sign.Screen], which is light or dark
 * with the theme: a translucent mid grey shows on both. The white track on
 * the blue gym card would vanish on the light screen. */
internal val GYM_RING_SCREEN_TRACK = Color(0x80808890)

@Composable
internal fun SoloGymTile(gymRing: GymRing, scale: Float, modifier: GlanceModifier, appPackage: String = "") {
    GymProgressCard(gymRing, scale, modifier, appPackage = appPackage, solo = true)
}

@Composable
internal fun SoloGymFallbackTile(
    completed: Int, target: Int, scale: Float, modifier: GlanceModifier, appPackage: String = "",
) {
    GymFallbackProgressCard(completed, target, scale, modifier, appPackage = appPackage, solo = true)
}

@Composable
internal fun GymProgressCard(
    gymRing: GymRing,
    scale: Float,
    modifier: GlanceModifier,
    cornerRadiusDp: Dp = WIDGET_OUTER_RADIUS_DP.dp,
    statusVerticalPaddingDp: Dp = 5.dp,
    appPackage: String = "",
    compact: Boolean = false,
    solo: Boolean = false,
) {
    GymProgressCard(
        solo = solo,
        action = gymStatus(gymRing),
        completed = gymRing.gymLast7d,
        target = gymRing.gymTarget,
        fill = gymRing.fill,
        color = gymRing.color,
        needDescription = gymNeedDescription(gymRing.color),
        scale = scale,
        modifier = modifier,
        cornerRadiusDp = cornerRadiusDp,
        statusVerticalPaddingDp = statusVerticalPaddingDp,
        appPackage = appPackage,
        compact = compact,
    )
}

@Composable
internal fun GymFallbackProgressCard(
    completed: Int,
    target: Int,
    scale: Float,
    modifier: GlanceModifier,
    cornerRadiusDp: Dp = WIDGET_OUTER_RADIUS_DP.dp,
    statusVerticalPaddingDp: Dp = 5.dp,
    appPackage: String = "",
    compact: Boolean = false,
    solo: Boolean = false,
) {
    val fill = if (target > 0) (completed.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f
    GymProgressCard(
        solo = solo,
        action = null,
        completed = completed,
        target = target,
        fill = fill,
        color = "neutral",
        needDescription = "today status unavailable",
        scale = scale,
        modifier = modifier,
        cornerRadiusDp = cornerRadiusDp,
        statusVerticalPaddingDp = statusVerticalPaddingDp,
        appPackage = appPackage,
        compact = compact,
    )
}

@Composable
internal fun GymProgressCard(
    completed: Int,
    target: Int,
    fill: Float,
    color: String,
    needDescription: String,
    scale: Float,
    modifier: GlanceModifier,
    cornerRadiusDp: Dp,
    statusVerticalPaddingDp: Dp,
    appPackage: String = "",
    compact: Boolean = false,
    /** The ring is the whole widget, so it takes what the words leave of the placed size. */
    solo: Boolean = false,
    /** Today's action word; null when today's status is unknown. A rule script's word replaces it. */
    action: String? = null,
) {
    val verticalPadding = if (compact) 1.dp else statusVerticalPaddingDp
    val textSp = widgetSp(WIDGET_MIN_TEXT_SP, scale)
    val word = tileWord(LocalRuleLabels.current["gym"]) ?: action
    var age = if (solo) staleAge() else null
    var showHeading = !compact
    var showWord = word != null
    val ringSizeDp = if (solo) {
        val size = LocalSize.current
        val line = lineDp(textSp, systemFontScale())
        val height = size.height.value - 2 * verticalPadding.value
        // Words fit around a full ring in this order: a stale age, today's word, the heading.
        var spare = height - 36
        fun take(): Boolean = (spare >= line).also { if (it) spare -= line }
        if (age != null && !take()) age = null
        showWord = word != null && take()
        showHeading = take()
        val words = listOf(age != null, showWord, showHeading).count { it } * line
        minOf(size.width.value - 16, height - words).coerceIn(GYM_RING_MIN_DP, 112f)
    } else if (compact) {
        36f * scale
    } else {
        56f * scale
    }
    val healthPercent = (fill.coerceIn(0f, 1f) * 100).roundToInt()
    val bitmap = renderGymRingBitmap(
        sizePx = GYM_PROGRESS_RING_BITMAP_PX,
        strokeWidthPx = GYM_PROGRESS_RING_STROKE_PX,
        fill = fill,
        trackColor = Color(0x33FFFFFF).toArgb(),
        fillColor = gymRingColor(color).toArgb(),
        done = completed,
        target = target,
    )
    fun text(ink: ColorProvider, sp: Float = textSp) =
        TextStyle(fontWeight = FontWeight.Bold, fontSize = sp.sp, color = ink, textAlign = TextAlign.Center)
    Column(
        modifier = externalAppClick(modifier, OpenExternalAppAction.TARGET_GYM, appPackage)
            .cornerRadius(cornerRadiusDp)
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(vertical = verticalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.Top,
    ) {
        Spacer(modifier = GlanceModifier.defaultWeight())
        if (showHeading) {
            Text(text = "GYM", maxLines = 1, style = text(Sign.PanelMuted), modifier = GlanceModifier.fillMaxWidth())
        }
        Box(
            modifier = GlanceModifier.size(ringSizeDp.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = "Gym health $healthPercent%, $needDescription",
                modifier = GlanceModifier.fillMaxSize(),
            )
            Text(text = "$completed/$target", maxLines = 1,
                style = text(Sign.PanelInk, maxOf(textSp, minOf(ringSizeDp * 0.28f, 22f))))
        }
        if (showWord) {
            val ink = if (color == "yellow" || color == "red") ColorProvider(gymAccent(color)) else Sign.PanelMuted
            Text(text = word.orEmpty(), maxLines = 1, style = text(ink), modifier = GlanceModifier.fillMaxWidth())
        }
        age?.let {
            Text(text = it, maxLines = 1, style = text(Sign.Time), modifier = GlanceModifier.fillMaxWidth())
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
    }
}

/** One stretch of the ring; [whole] when the ring is not split into sessions. */
internal data class GymArc(val start: Float, val sweep: Float, val filled: Boolean, val whole: Boolean)

private const val GYM_ARC_GAP_DEGREES = 12f

/** The ring from the top, clockwise: one arc per session, else a plain ring filled to [fill]. */
internal fun gymArcs(fill: Float, done: Int, target: Int): List<GymArc> {
    val part = fill.coerceIn(0f, 1f)
    val segments = gymSegments(done, target)
    if (segments == null) {
        return listOfNotNull(
            GymArc(0f, 360f, filled = false, whole = true),
            GymArc(-90f, 360f * part, filled = true, whole = true).takeIf { part > 0f },
        )
    }
    val step = 360f / segments.size
    return segments.mapIndexed { i, filled ->
        GymArc(-90f + i * step + GYM_ARC_GAP_DEGREES / 2, step - GYM_ARC_GAP_DEGREES, filled, whole = false)
    }
}

internal fun gymRingColor(color: String): Color = when (color) {
    "neutral", GYM_SKIPPED -> Color(0xFF7D8AA8)
    else -> gymAccent(color)
}

internal fun gymNeedDescription(color: String): String = when (color) {
    "yellow" -> "needs gym today"
    "green" -> "no gym needed today"
    GYM_SKIPPED -> "skipped today"
    else -> "gym drought"
}

/** Draws the ring as a bitmap via plain android.graphics.Canvas/Paint --
 * Glance has no native arc/canvas composable, so this is the standard
 * workaround: render once per recomposition, then display through Glance's
 * Image(ImageProvider(bitmap)). Sweeps clockwise from 12 o'clock (-90deg),
 * matching the conventional progress-ring orientation. */
internal fun renderGymRingBitmap(
    sizePx: Int, strokeWidthPx: Float, fill: Float, trackColor: Int, fillColor: Int, done: Int = 0, target: Int = 0,
): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val inset = strokeWidthPx / 2f
    val rect = RectF(inset, inset, sizePx - inset, sizePx - inset)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    for (arc in gymArcs(fill, done, target)) {
        // A round cap would close the gaps between sessions.
        paint.strokeCap = if (arc.whole) Paint.Cap.ROUND else Paint.Cap.BUTT
        paint.color = if (arc.filled) fillColor else trackColor
        canvas.drawArc(rect, arc.start, arc.sweep, false, paint)
    }
    return bitmap
}

/** The full widget's ring: fill = trailing-7-day adherence ratio (grows only as real
 * sessions accumulate), color = same-day action signal, intentionally decoupled, see
 * GymRing's docstring. The count sits inside and today's word under it, so neither is
 * carried by colour alone. */
@Composable
internal fun GymRingIndicator(gymRing: GymRing, scale: Float) {
    val density = LocalContext.current.resources.displayMetrics.density
    val textSp = widgetSp(WIDGET_MIN_TEXT_SP, scale)
    val word = tileWord(LocalRuleLabels.current["gym"]) ?: gymStatus(gymRing)
    val ringSizeDp = maxOf(GYM_RING_MIN_DP, BASE_GYM_RING_SIZE_DP * scale - lineDp(textSp, systemFontScale()))
    val strokePx = BASE_GYM_RING_STROKE_DP * (ringSizeDp / BASE_GYM_RING_SIZE_DP) * density
    val bitmap = renderGymRingBitmap(
        sizePx = (ringSizeDp * density).roundToInt(),
        strokeWidthPx = strokePx,
        fill = gymRing.fill,
        trackColor = GYM_RING_SCREEN_TRACK.toArgb(),
        fillColor = gymRingColor(gymRing.color).toArgb(),
        done = gymRing.gymLast7d,
        target = gymRing.gymTarget,
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = GlanceModifier.size(ringSizeDp.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = "Gym ${gymRing.gymLast7d}/${gymRing.gymTarget}, ${gymRing.color}",
                modifier = GlanceModifier.fillMaxSize(),
            )
            Text(text = "${gymRing.gymLast7d}/${gymRing.gymTarget}", maxLines = 1,
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = textSp.sp, color = Sign.Ink))
        }
        Text(text = word, maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = textSp.sp, color = Sign.Muted))
    }
}
