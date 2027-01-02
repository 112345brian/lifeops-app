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
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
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
import kotlin.math.min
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
            text = "Gym ${completed}/${target} (7d)",
            // Straight on the screen, not a dark panel, so not the panel's pale ink.
            style = TextStyle(color = Sign.Muted),
        )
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

// 48dp matches Material's large-icon / minimum-touch-target size (the ring
// sits inside BriefingContent's clickable OpenPanelAction area, so this also
// gives it its own reasonably-sized tap target). Stroke is ~10% of the
// diameter -- in line with how fitness-ring widgets (Google Fit, Apple
// Fitness) weight their rings so the fill is legible at a glance instead of
// reading as a thin hairline. Emoji size is scaled up with it to keep the
// same visual proportion the previous 44dp/20sp pairing had.
internal const val BASE_GYM_RING_SIZE_DP = 48

internal const val BASE_GYM_RING_STROKE_DP = 5

internal const val BASE_GYM_RING_EMOJI_SP = 22f

// Enough pixels for the largest ring on a dense screen; 96 drew it soft.
internal const val GYM_PROGRESS_RING_BITMAP_PX = 288

internal const val GYM_PROGRESS_RING_STROKE_PX = 30f

/** Track of the ring drawn straight on [Sign.Screen], which is light or dark
 * with the theme: a translucent mid grey shows on both. The white track on
 * the blue gym card would vanish on the light screen. */
internal val GYM_RING_SCREEN_TRACK = Color(0x80808890)

internal const val GYM_PROGRESS_ICON = "🏋"

@Composable
internal fun SoloGymTile(gymRing: GymRing, scale: Float, modifier: GlanceModifier, appPackage: String = "") {
    GymProgressCard(gymRing, scale, modifier, appPackage = appPackage, ringDp = soloRingDp())
}

/** The ring of a widget that holds nothing else takes what its word leaves of the placed size. */
@Composable
private fun soloRingDp(): Float {
    val size = LocalSize.current
    val word = lineDp(SOLO_GYM_WORD_SP, systemFontScale())
    return minOf(size.width.value - 16, size.height.value - word - 16).coerceIn(36f, 112f)
}

private const val SOLO_GYM_WORD_SP = 11f

@Composable
internal fun SoloGymFallbackTile(
    completed: Int, target: Int, scale: Float, modifier: GlanceModifier, appPackage: String = "",
) {
    GymFallbackProgressCard(completed, target, scale, modifier, appPackage = appPackage, ringDp = soloRingDp())
}

@Composable
internal fun GymProgressCard(
    gymRing: GymRing,
    scale: Float,
    modifier: GlanceModifier,
    cornerRadiusDp: Dp = 14.dp,
    statusVerticalPaddingDp: Dp = 5.dp,
    appPackage: String = "",
    compact: Boolean = false,
    ringDp: Float? = null,
) {
    GymProgressCard(
        ringDp = ringDp,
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
    cornerRadiusDp: Dp = 14.dp,
    statusVerticalPaddingDp: Dp = 5.dp,
    appPackage: String = "",
    compact: Boolean = false,
    ringDp: Float? = null,
) {
    val fill = if (target > 0) (completed.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f
    GymProgressCard(
        ringDp = ringDp,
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
    ringDp: Float? = null,
) {
    // [ringDp] is already sized to the widget, so the user's scale is not applied again.
    val ringSizeDp = ringDp ?: if (compact) 36f * scale else 56f * scale
    val labelSp = if (ringDp != null) SOLO_GYM_WORD_SP else 10f
    val iconSp = if (ringDp != null) ringDp * 0.36f / scale else if (compact) 14f else 20f
    val verticalPadding = if (compact) 1.dp else statusVerticalPaddingDp
    val ringColor = gymRingColor(color)
    val healthPercent = (fill.coerceIn(0f, 1f) * 100).roundToInt()
    val bitmap = renderGymRingBitmap(
        sizePx = GYM_PROGRESS_RING_BITMAP_PX,
        strokeWidthPx = GYM_PROGRESS_RING_STROKE_PX,
        fill = fill,
        trackColor = Color(0x33FFFFFF).toArgb(),
        fillColor = ringColor.toArgb(),
    )
    Column(
        modifier = externalAppClick(modifier, OpenExternalAppAction.TARGET_GYM, appPackage)
            .cornerRadius(cornerRadiusDp)
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(vertical = verticalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.Top,
    ) {
        Spacer(modifier = GlanceModifier.defaultWeight())
        if (!compact) {
            Text(
                text = tileWord(LocalRuleLabels.current["gym"]) ?: "GYM",
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (labelSp * scale).sp,
                    color = Sign.PanelMuted,
                    textAlign = TextAlign.Center,
                ),
                modifier = GlanceModifier.fillMaxWidth(),
            )
        }
        Box(
            modifier = GlanceModifier.size(ringSizeDp.dp).padding(top = if (compact) 0.dp else 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = "Gym health $healthPercent%, $needDescription",
                modifier = GlanceModifier.fillMaxSize(),
            )
            Text(
                text = GYM_PROGRESS_ICON,
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (iconSp * scale).sp,
                    color = Sign.PanelInk,
                    textAlign = TextAlign.Center,
                ),
            )
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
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
internal fun renderGymRingBitmap(sizePx: Int, strokeWidthPx: Float, fill: Float, trackColor: Int, fillColor: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val inset = strokeWidthPx / 2f
    val rect = RectF(inset, inset, sizePx - inset, sizePx - inset)
    val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        color = trackColor
    }
    canvas.drawArc(rect, 0f, 360f, false, trackPaint)
    val clampedFill = fill.coerceIn(0f, 1f)
    if (clampedFill > 0f) {
        val fillPaint = Paint(trackPaint).apply { color = fillColor }
        canvas.drawArc(rect, -90f, 360f * clampedFill, false, fillPaint)
    }
    return bitmap
}

// Only applied when the ring is a widget's SOLE content (the standalone
// "LifeOps Gym" preset) -- inside the shared combo-widget row it sits
// beside money/coursework/sleep tiles sized for BASE_GYM_RING_SIZE_DP, so
// scaling it up there would throw that row out of alignment (confirmed
// 2026-07-14: "I want it, by default, to be 1.5x the size" was about the
// standalone gym widget's icon specifically). Bumped 1.5f -> 1.875f, both
// confirmed via live-device feedback. 2f is NOT yet confirmed the same
// way -- it's an untested "just try doubling it, wanna see what happens"
// value; unlike the two before it, treat this one as provisional until
// checked on a real device. SOLO_GYM_RING_OVERHEAD_DP's clamp against the
// widget's real placed size means this is a ceiling the ring reaches for,
// not a guaranteed final size, which bounds how wrong an unvalidated value
// here can go (it'll just clamp down, not overflow), but doesn't make it
// correct.
internal const val SOLO_GYM_RING_SCALE = 2f

internal const val SOLO_GYM_RING_EMOJI_SCALE = 0.82f

// TileRow's own 4dp top padding on the Row wrapping this ring -- subtracted
// from the widget's REAL placed size (not the declared minWidth/minHeight in
// gym_widget_info.xml) before sizing the ring at SOLO_GYM_RING_SCALE.
// Samsung's launcher (confirmed via live-device testing, see
// android/CLAUDE.md) doesn't always honor a widget-info XML's declared
// size for the actual placed footprint, so a ring sized only off the XML
// constant clipped against the real, smaller rendered bounds (confirmed
// 2026-07-14: "that's a fantastic size, but it's clipping again" after
// bumping the XML alone). Reading LocalSize.current here instead makes
// this self-correcting regardless of what the launcher actually grants.
internal const val SOLO_GYM_RING_OVERHEAD_DP = 4f

internal const val SOLO_GYM_RING_MIN_SIZE_DP = 24f

/** Gym ring: fill = trailing-7-day adherence ratio (grows only as real
 * sessions accumulate), color = same-day action signal, intentionally
 * decoupled -- see GymRing's docstring. Rendered as a bitmap ring (see
 * renderGymRingBitmap) with the gym emoji layered on top via a centered Box.
 * [solo] (this ring is the widget's only content, e.g. the standalone
 * "LifeOps Gym" preset) applies [SOLO_GYM_RING_SCALE] on top of [scale],
 * clamped to the widget's actual placed size (see
 * [SOLO_GYM_RING_OVERHEAD_DP]) so it can never clip. */
@Composable
internal fun GymRingIndicator(gymRing: GymRing, scale: Float, solo: Boolean = false) {
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val effectiveScale = scale * (if (solo) SOLO_GYM_RING_SCALE else 1f)
    val desiredSizeDp = BASE_GYM_RING_SIZE_DP * effectiveScale
    val ringSizeDp = if (solo) {
        val placedSize = LocalSize.current
        val availableDp = minOf(placedSize.width.value, placedSize.height.value) - SOLO_GYM_RING_OVERHEAD_DP
        // maxOf(MIN, minOf(desired, available)), not coerceIn(MIN, available)
        // -- coerceIn throws if its max ends up below its min, which a
        // widget placed smaller than SOLO_GYM_RING_MIN_SIZE_DP would trigger
        // (availableDp could be < MIN). maxOf/minOf need no such precondition
        // and read directly as "never below MIN, never above available".
        maxOf(SOLO_GYM_RING_MIN_SIZE_DP, minOf(desiredSizeDp, availableDp))
    } else {
        desiredSizeDp
    }
    // Derived from the ring's actual (possibly clamped) size, not
    // effectiveScale directly -- keeps the stroke/emoji proportional even
    // when SOLO_GYM_RING_OVERHEAD_DP clamping shrunk the ring below its
    // desired size.
    val actualRingScale = ringSizeDp / BASE_GYM_RING_SIZE_DP
    val sizePx = (ringSizeDp * density).roundToInt()
    val strokePx = BASE_GYM_RING_STROKE_DP * actualRingScale * density
    val ringColor = gymRingColor(gymRing.color)
    val bitmap = renderGymRingBitmap(
        sizePx = sizePx,
        strokeWidthPx = strokePx,
        fill = gymRing.fill,
        trackColor = GYM_RING_SCREEN_TRACK.toArgb(),
        fillColor = ringColor.toArgb(),
    )
    Box(
        modifier = GlanceModifier.size(ringSizeDp.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = "Gym ${gymRing.gymLast7d}/${gymRing.gymTarget}, ${gymRing.color}",
            modifier = GlanceModifier.fillMaxSize(),
        )
        val emojiScale = if (solo) SOLO_GYM_RING_EMOJI_SCALE else 1f
        Text(text = "🏋", style = TextStyle(fontSize = (BASE_GYM_RING_EMOJI_SP * actualRingScale * emojiScale).sp))
    }
}
