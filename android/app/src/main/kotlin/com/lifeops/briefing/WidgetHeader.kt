package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.glance.color.ColorProvider
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.ui.Signboard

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
private const val NARROW_HEADER_DP = 220

@Composable
internal fun AttentionHeader(
    state: BriefingState, compact: Boolean, showInlineDots: Boolean, scale: Float, reasonLines: Boolean,
    signLines: List<String>,
) {
    // A good day has no badge, and no sign at all with nothing else to say.
    val quiet = state.attentionState.equals("ok", ignoreCase = true)
    // Without a sign the add button still has words beside it: never a lone "+".
    // The due counts sit beside the +; in a narrow widget, under the words.
    val narrow = LocalSize.current.width.value < NARROW_HEADER_DP
    val counted = !LocalDueBadges.current.none
    if (isQuietSign(state, signLines)) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = if (state.attentionState == null) "LifeOps" else ALL_CLEAR,
                    maxLines = 1,
                    style = TextStyle(fontWeight = FontWeight.Bold,
                        fontSize = scaledSp(DEFAULT_SP, scale).sp, color = Sign.Muted),
                )
                if (narrow) DueBadgesPill()
            }
            if (!narrow) DueBadgesPill()
            AddButton(Sign.Ink, scale)
        }
        return
    }
    Column {
        Column(
            modifier = GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp).background(Sign.Header)
                .padding(start = 10.dp, end = 10.dp, bottom = if (compact) 0.dp else 4.dp),
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = if (quiet) ALL_CLEAR else
                            "${state.attentionSymbol ?: "●"} ${state.attentionLabel ?: state.attentionState!!.uppercase()}",
                        maxLines = 1,
                        style = TextStyle(fontWeight = FontWeight.Bold, fontSize = scaledSp(BASE_BADGE_FONT_SP, scale).sp,
                            color = if (quiet) Sign.HeaderInk
                                else ColorProvider(Sign.severityAccent(state.attentionState?.lowercase()))),
                    )
                    val problems = problemDomains(state.reasons)
                    if (narrow && counted) {
                        DueBadgesPill()
                    } else if (showInlineDots && problems != null) {
                        Text(
                            text = problems, maxLines = 1,
                            style = TextStyle(fontSize = scaledSp(DOMAIN_FONT_SP, scale).sp, color = Sign.HeaderInk),
                        )
                    }
                }
                if (!narrow) DueBadgesPill()
                AddButton(Sign.HeaderInk, scale)
            }
            if (reasonLines) {
                for (reason in state.reasons.take(HEADER_REASON_LINES)) {
                    Text(
                        text = reason.title.orEmpty(), maxLines = 1,
                        style = TextStyle(fontSize = scaledSp(13f, scale).sp, color = Sign.HeaderInk),
                    )
                }
            }
            // One child, so a full sign stays under Glance's ten per container.
            if (signLines.isNotEmpty()) {
                Column {
                    for (nudge in signLines) {
                        Text(
                            text = nudge, maxLines = 1,
                            style = TextStyle(fontSize = scaledSp(12f, scale).sp, color = Sign.HeaderInk),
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

private const val ALL_CLEAR = "All clear"

internal const val HEADER_REASON_LINES = 2

internal fun isQuietSign(state: BriefingState, signLines: List<String>): Boolean = state.attentionState == null ||
    (state.attentionState.equals("ok", ignoreCase = true) && state.reasons.isEmpty() && signLines.isEmpty())

/** What [AttentionHeader] takes without its nudge lines. */
internal fun headerDp(state: BriefingState, bucket: WidgetSizeBucket, scale: Float, fontScale: Float): Int {
    if (isQuietSign(state, emptyList())) return addButtonDp(scale)
    val compact = bucket == WidgetSizeBucket.SMALL
    val words = lineDp(scaledSp(BASE_BADGE_FONT_SP, scale), fontScale) +
        if (problemDomains(state.reasons) == null) 0 else lineDp(scaledSp(DOMAIN_FONT_SP, scale), fontScale)
    val badge = maxOf(words, addButtonDp(scale))
    val reasons = if (bucket != WidgetSizeBucket.LARGE) 0 else
        minOf(state.reasons.size, HEADER_REASON_LINES) * lineDp(scaledSp(13f, scale), fontScale)
    return badge + reasons + if (compact) 0 else 8
}

internal const val DOMAIN_FONT_SP = 12f

/** The domains with a problem, worst first, each with how bad it is; null when none has one. */
internal fun problemDomains(reasons: List<AttentionReason>): String? {
    val problems = worstSeverityByDomain(reasons).filterValues { (SEVERITY_RANK[it] ?: 0) > 0 }
    if (problems.isEmpty()) return null
    val order = { domain: String -> DOT_DOMAIN_ORDER.indexOf(domain).let { if (it < 0) DOT_DOMAIN_ORDER.size else it } }
    return problems.entries
        .sortedWith(compareByDescending<Map.Entry<String, String>> { SEVERITY_RANK[it.value] }.thenBy { order(it.key) })
        .joinToString(" · ") { (domain, severity) -> "${domain.replaceFirstChar(Char::uppercaseChar)} $severity" }
}

/** The problem domains as their own section, used when the user has moved
 * [WidgetSection.SEVERITY_DOTS] out of its default inline position (see
 * [BriefingContent]'s docstring). Wrapped in a Column so it counts as one
 * child of whatever container calls it. */
@Composable
internal fun StandaloneSeverityDots(reasons: List<AttentionReason>, scale: Float) {
    val problems = problemDomains(reasons) ?: return
    Column(modifier = GlanceModifier.padding(top = 4.dp)) {
        Text(
            text = problems, maxLines = 2,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = scaledSp(DOMAIN_FONT_SP, scale).sp,
                color = Sign.Ink),
        )
    }
}

/** Full LLM-generated briefing text, one Text per source line. Glance has no styled
 * spans, and runs laid side by side in a Row squash each other, so a line wraps as one
 * text and is bold only when all of it is. Only shown at the LARGE bucket: it's the
 * least essential content relative to the deterministic status/stats above it, and
 * the first thing that should drop away as the widget shrinks. */
internal const val BASE_PARAGRAPH_FONT_SP = 15f

/** A line's words without their markup, and whether all of them are bold. */
internal fun paragraphLine(line: String): Pair<String, Boolean> {
    val runs = parseMarkupLine(line)
    return runs.joinToString("") { it.first } to runs.all { it.second || it.first.isBlank() }
}

@Composable
internal fun BriefingParagraph(text: String, scale: Float) {
    Column {
        // Grouped in tens, Glance's most per container.
        for (group in text.split("\n").chunked(10).take(10)) {
            Column {
                for (line in group) {
                    if (line.isBlank()) {
                        // A blank line marks a paragraph break in the source text --
                        // a small fixed Spacer reads as a paragraph gap without the
                        // extra height a full blank Text row's line-height added.
                        Spacer(modifier = GlanceModifier.height(4.dp))
                    } else {
                        val (words, isBold) = paragraphLine(line)
                        Text(
                            text = words,
                            modifier = GlanceModifier.fillMaxWidth(),
                            style = TextStyle(
                                fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal,
                                fontSize = scaledSp(BASE_PARAGRAPH_FONT_SP, scale).sp,
                                color = Sign.Ink,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** The stale warning's colour by day and by night, each at least 4.5:1 on [Sign.Screen]. */
internal val STALE_DAY = Color(0xFF7A5200)
internal val STALE_NIGHT = Signboard.Yellow

/** "as of" info line -- when this snapshot was received, if known. A stale
 * snapshot is worse than a missing one (it looks current but isn't), so
 * anything past STALE_THRESHOLD_MINUTES says it is stale ahead of the
 * age, not just the age itself. Not a user-configurable [WidgetSection] --
 * it's a freshness indicator, not content -- so it's pinned to render right
 * after the section loop finishes, regardless of section order. */
@Composable
internal fun StaleIndicator(fetchedAtEpochMillis: Long?) {
    val fetchedAt = fetchedAtEpochMillis ?: return
    val ageMinutes = (System.currentTimeMillis() - fetchedAt) / 60_000L
    val label = if (ageMinutes >= STALE_THRESHOLD_MINUTES) {
        "Stale, as of ${relativeTime(fetchedAt)}"
    } else {
        "as of ${relativeTime(fetchedAt)}"
    }
    Text(
        text = label,
        maxLines = 1,
        style = TextStyle(
            // Smaller than the content: it is about the snapshot, not part of it.
            fontSize = WIDGET_MIN_TEXT_SP.sp,
            fontWeight = if (ageMinutes >= STALE_THRESHOLD_MINUTES) FontWeight.Bold else FontWeight.Normal,
            color = if (ageMinutes >= STALE_THRESHOLD_MINUTES) {
                ColorProvider(day = STALE_DAY, night = STALE_NIGHT)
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
