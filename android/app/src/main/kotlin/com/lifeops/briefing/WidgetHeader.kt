package com.lifeops.briefing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.ui.severityDotColor

internal const val BASE_BADGE_FONT_SP = 17f

// Glance enforces a hard "no more than 10 direct children per
// Column/Row container" limit when translating to RemoteViews on a real
// device (NOT enforced by runGlanceAppWidgetUnitTest's Robolectric harness
// -- confirmed the hard way: unit tests all green, real device threw
// "IllegalArgumentException: Column container cannot have more than 10
// elements" and silently kept showing the last successfully-rendered
// content instead of the crash being visible anywhere). A composable that
// doesn't wrap its own emissions in a Column/Row/Box flattens them into
// direct children of whatever container calls it -- so every logical
// section below gets its own wrapping Column specifically to keep
// BriefingContent's outer Column under that limit regardless of how many
// sections are enabled, hidden, or reordered.
@Composable
internal fun AttentionHeader(
    state: BriefingState, compact: Boolean, showInlineDots: Boolean, scale: Float, reasonLines: Boolean,
    signLines: List<String>,
) {
    // A good day has no badge, and no sign at all with nothing else to say.
    val quiet = state.attentionState.equals("ok", ignoreCase = true)
    // Without a sign, and before the first tick, the add button stands alone.
    if (state.attentionState == null || (quiet && state.reasons.isEmpty() && signLines.isEmpty())) {
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            AddButton(Sign.Ink, scale)
        }
        return
    }
    Column {
        Column(
            modifier = GlanceModifier.fillMaxWidth().cornerRadius(10.dp).background(Sign.Header)
                .padding(horizontal = 10.dp, vertical = if (compact) 2.dp else 6.dp),
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!quiet) {
                    Text(
                        text = "${state.attentionSymbol ?: "●"} ${state.attentionLabel ?: state.attentionState!!.uppercase()}",
                        style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (BASE_BADGE_FONT_SP * scale).sp,
                            color = Sign.HeaderInk),
                    )
                    if (showInlineDots && state.reasons.isNotEmpty()) {
                        Spacer(modifier = GlanceModifier.width(8.dp))
                        SeverityDots(state.reasons, scale)
                    }
                }
                Spacer(modifier = GlanceModifier.defaultWeight())
                AddButton(Sign.HeaderInk, scale, size = if (compact) 20 else 28)
            }
            if (reasonLines) {
                for (reason in state.reasons.take(HEADER_REASON_LINES)) {
                    Text(
                        text = reason.title.orEmpty(), maxLines = 1,
                        style = TextStyle(fontSize = (13f * scale).sp, color = Sign.HeaderInk),
                    )
                }
            }
            // One child, so a full sign stays under Glance's ten per container.
            if (signLines.isNotEmpty()) {
                Column {
                    for (nudge in signLines) {
                        Text(
                            text = nudge, maxLines = 1,
                            style = TextStyle(fontSize = (12f * scale).sp, color = Sign.HeaderInk),
                        )
                    }
                }
            }
        }
        if (!compact) {
            Spacer(modifier = GlanceModifier.height(4.dp))
        }
    }
}

internal const val HEADER_REASON_LINES = 2

internal fun isQuietSign(state: BriefingState, signLines: List<String>): Boolean = state.attentionState == null ||
    (state.attentionState.equals("ok", ignoreCase = true) && state.reasons.isEmpty() && signLines.isEmpty())

/** What [AttentionHeader] takes without its nudge lines. */
internal fun headerDp(state: BriefingState, bucket: WidgetSizeBucket, scale: Float, fontScale: Float): Int {
    if (isQuietSign(state, emptyList())) return (28 * scale).toInt()
    val compact = bucket == WidgetSizeBucket.SMALL
    val badge = maxOf(lineDp(BASE_BADGE_FONT_SP * scale, fontScale), ((if (compact) 20 else 28) * scale).toInt())
    val reasons = if (bucket != WidgetSizeBucket.LARGE) 0 else
        minOf(state.reasons.size, HEADER_REASON_LINES) * lineDp(13f * scale, fontScale)
    return badge + reasons + if (compact) 4 else 16
}

/** Severity dots rendered as their own standalone row -- used when the user
 * has moved [WidgetSection.SEVERITY_DOTS] out of its default inline
 * position (see [BriefingContent]'s docstring). Wrapped in a Column so it
 * counts as one child of whatever container calls it. */
@Composable
internal fun StandaloneSeverityDots(reasons: List<AttentionReason>, scale: Float) {
    if (reasons.isEmpty()) return
    Column(modifier = GlanceModifier.padding(top = 4.dp)) {
        SeverityDots(reasons, scale)
    }
}

internal const val BASE_DOT_SIZE_DP = 7

internal fun renderDotBitmap(sizePx: Int, colorArgb: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = colorArgb }
    val radius = sizePx / 2f
    canvas.drawCircle(radius, radius, radius, paint)
    return bitmap
}

// A fixed source-bitmap resolution, not device density -- Image scales the
// bitmap to the target dp box regardless of the source's raw pixel
// dimensions, so (unlike the ring, whose stroke width must scale with its
// dp size) a plain filled circle needs no density lookup at all.
internal const val DOT_BITMAP_PX = 32

@Composable
internal fun SeverityDots(reasons: List<AttentionReason>, scale: Float) {
    val worstByDomain = worstSeverityByDomain(reasons)
    val dotSizeDp = (BASE_DOT_SIZE_DP * scale).dp
    Row {
        DOT_DOMAIN_ORDER.forEachIndexed { index, domain ->
            if (index > 0) {
                Spacer(modifier = GlanceModifier.width(5.dp))
            }
            val severity = worstByDomain[domain] ?: "ok"
            val bitmap = renderDotBitmap(DOT_BITMAP_PX, severityDotColor(severity).toArgb())
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = "$domain: $severity",
                modifier = GlanceModifier.size(dotSizeDp),
            )
        }
    }
}

/** Full LLM-generated briefing text -- each source line becomes a Row of
 * bold/non-bold Text runs, stacked in a Column to preserve line breaks. Only
 * shown at the LARGE bucket: it's the least essential content relative to
 * the deterministic status/stats above it, and the first thing that should
 * drop away as the widget shrinks. */
internal const val BASE_PARAGRAPH_FONT_SP = 15f

@Composable
internal fun BriefingParagraph(text: String, scale: Float) {
    Column {
        for (line in text.split("\n")) {
            if (line.isBlank()) {
                // A blank line marks a paragraph break in the source text --
                // a small fixed Spacer reads as a paragraph gap without the
                // extra height a full blank Text row's line-height added.
                Spacer(modifier = GlanceModifier.height(4.dp))
            } else {
                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    for ((segment, isBold) in parseMarkupLine(line)) {
                        Text(
                            text = segment,
                            style = TextStyle(
                                fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal,
                                fontSize = (BASE_PARAGRAPH_FONT_SP * scale).sp,
                                color = Sign.Ink,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** "as of" info line -- when this snapshot was received, if known. A stale
 * snapshot is worse than a missing one (it looks current but isn't), so
 * anything past STALE_THRESHOLD_MINUTES gets a warning glyph ahead of the
 * age, not just the age itself. Not a user-configurable [WidgetSection] --
 * it's a freshness indicator, not content -- so it's pinned to render right
 * after the section loop finishes, regardless of section order. */
@Composable
internal fun StaleIndicator(fetchedAtEpochMillis: Long?) {
    val fetchedAt = fetchedAtEpochMillis ?: return
    val ageMinutes = (System.currentTimeMillis() - fetchedAt) / 60_000L
    val label = if (ageMinutes >= STALE_THRESHOLD_MINUTES) {
        "⚠ stale, as of ${relativeTime(fetchedAt)}"
    } else {
        "as of ${relativeTime(fetchedAt)}"
    }
    Text(
        text = label,
        maxLines = 1,
        style = TextStyle(
            // Smaller than the content: it is about the snapshot, not part of it.
            fontSize = 11.sp,
            color = if (ageMinutes >= STALE_THRESHOLD_MINUTES) {
                ColorProvider(COLOR_WARN)
            } else {
                Sign.Muted
            },
        ),
    )
}

internal const val STALE_THRESHOLD_MINUTES = 120L

/**
 * Splits [line] into (text, isBold) runs on `**...**` pairs.
 *
 * Examples:
 *  - "Hello **world**!" -> [("Hello ", false), ("world", true), ("!", false)]
 *  - "**Bold start** then normal" -> [("Bold start", true), (" then normal", false)]
 *  - "Just plain text" -> [("Just plain text", false)]
 *  - "" -> [("", false)]
 */
internal fun parseMarkupLine(line: String): List<Pair<String, Boolean>> {
    val boldRegex = Regex("\\*\\*(.+?)\\*\\*")
    val result = mutableListOf<Pair<String, Boolean>>()
    var lastIndex = 0
    for (match in boldRegex.findAll(line)) {
        if (match.range.first > lastIndex) {
            result.add(line.substring(lastIndex, match.range.first) to false)
        }
        result.add(match.groupValues[1] to true)
        lastIndex = match.range.last + 1
    }
    if (lastIndex < line.length) {
        result.add(line.substring(lastIndex) to false)
    }
    if (result.isEmpty()) {
        result.add(line to false)
    }
    return result
}

/** Coarse "Xm/Xh/Xd ago" label from an epoch-millis timestamp to now. */
internal fun relativeTime(fetchedAtEpochMillis: Long): String {
    val diffMinutes = (System.currentTimeMillis() - fetchedAtEpochMillis) / 60_000L
    return when {
        diffMinutes < 1 -> "just now"
        diffMinutes < 60 -> "${diffMinutes}m ago"
        diffMinutes < 60 * 24 -> "${diffMinutes / 60}h ago"
        else -> "${diffMinutes / (60 * 24)}d ago"
    }
}
