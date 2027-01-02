package com.lifeops.briefing.ui

import androidx.compose.ui.graphics.Color
import com.lifeops.briefing.data.MoneyDisplayMode
import com.lifeops.briefing.data.NotableEvent
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class SoloStatPresentation(
    val label: String,
    val value: String,
    val status: String,
    val accent: Color,
    val secondary: String? = null,
)

fun severityDotColor(severity: String): Color = when (severity) {
    "fucked" -> Color(0xFFB3261E)
    "risk" -> Color(0xFFC25100)
    "watch" -> Color(0xFF8A5A00)
    else -> COLOR_OK
}

/** Shared with GymBar's on/off-target color and StaleIndicator's warning
 * color -- all three signal "this is fine" vs. "this needs attention" with
 * the same two colors, so they're defined once here rather than as three
 * independently-typed hex literals that could silently drift apart. */
val COLOR_OK = Color(0xFF276B5E)

/** Builds the money tile according to the per-widget display mode. The mode
 * chooses the headline number; missing data falls back to the next useful
 * money value rather than blanking the tile. */
fun moneyStatPresentation(
    dollars: Int,
    severity: String?,
    todayDollars: Int? = null,
    currentDollars: Int? = null,
    compact: Boolean = false,
    displayMode: MoneyDisplayMode = MoneyDisplayMode.YNAB_CURRENT,
    currentLabel: String = "YNAB",
): SoloStatPresentation {
    val todayAvailable = todayDollars != null && todayDollars > 0
    val selected = when (displayMode) {
        MoneyDisplayMode.YNAB_CURRENT -> if (currentDollars != null) {
            Triple(currentLabel.uppercase(), currentDollars,
                if (!compact && currentDollars != dollars) "PLAN ${formatMoney(dollars)}" else null)
        } else if (todayAvailable) {
            Triple("TODAY", todayDollars, if (!compact) "FUTURE ${formatMoney(dollars)}" else null)
        } else {
            Triple("SPEND", dollars, null)
        }
        MoneyDisplayMode.TODAY -> if (todayAvailable) {
            Triple("TODAY", todayDollars, if (!compact) {
                currentDollars?.let { "${currentLabel.uppercase()} ${formatMoney(it)}" }
                    ?: "FUTURE ${formatMoney(dollars)}"
            } else null)
        } else if (currentDollars != null) {
            Triple(currentLabel.uppercase(), currentDollars,
                if (!compact && currentDollars != dollars) "PLAN ${formatMoney(dollars)}" else null)
        } else {
            Triple("SPEND", dollars, null)
        }
        MoneyDisplayMode.PROJECTED -> Triple("SPEND", dollars, if (!compact && currentDollars != null) {
            "${currentLabel.uppercase()} ${formatMoney(currentDollars)}"
        } else null)
    }
    val displayedDollars = selected.second
    val isNegative = displayedDollars < 0
    val status = when {
        isNegative -> "OVER"
        severity == "watch" -> "LOW"
        severity == "risk" || severity == "fucked" -> "RISK"
        else -> "LEFT"
    }
    val accent = when {
        isNegative || severity == "risk" || severity == "fucked" -> MONEY_SOLO_RISK_ACCENT
        severity == "watch" -> MONEY_SOLO_WATCH_ACCENT
        else -> MONEY_SOLO_OK_ACCENT
    }
    return SoloStatPresentation(selected.first, formatMoney(selected.second), status, accent, secondary = selected.third)
}

fun formatMoney(dollars: Int): String = if (dollars < 0) "-$${-dollars}" else "$$dollars"

fun gymFallbackStatPresentation(completed: Int, target: Int): SoloStatPresentation {
    val color = gymFallbackColor(completed, target)
    return SoloStatPresentation("GYM", "$completed/$target", "7 DAYS", gymAccent(color))
}

fun gymFallbackColor(completed: Int, target: Int): String = when {
    completed <= 0 -> "red"
    completed >= target -> "green"
    else -> "yellow"
}

fun gymAccent(color: String): Color = when (color) {
    "green" -> MONEY_SOLO_OK_ACCENT
    "yellow" -> MONEY_SOLO_WATCH_ACCENT
    else -> MONEY_SOLO_RISK_ACCENT
}

val MONEY_SOLO_OK_ACCENT = Color(0xFFB9C0C8)

val MONEY_SOLO_WATCH_ACCENT = Color(0xFFFFCC00)

val MONEY_SOLO_RISK_ACCENT = Color(0xFFFF8A7A)

val EVENT_TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a")

/** 3-letter day abbreviation, the first of the two "when" pieces -- kept
 * separate from [notableEventTime] (rather than one combined "Thu 6:00 PM"
 * string) so callers render each in its OWN fixed-width column. That's the
 * only way to get real pixel alignment down a scrollable list with a
 * proportional font: matching character COUNT at the same string index
 * ("Thu "/"Fri "/"Sat " are all 4 characters) still doesn't guarantee the
 * same x-coordinate once rendered, since a proportional font's glyphs
 * aren't equal-width (confirmed 2026-07-15 research: real agenda/calendar
 * widgets, and tabular/monospaced-figure typography generally, solve
 * exactly this by giving numeric/date columns their own fixed width
 * rather than relying on character count within one string). */
fun notableEventDay(event: NotableEvent): String = event.weekday.take(3)

/** "6:00 PM", or null if [event]'s start is missing/unparseable -- same
 * "show it anyway rather than drop it" reasoning as the widget's eventTime. */
fun notableEventTime(event: NotableEvent): String? = event.start?.let {
    try {
        LocalDateTime.parse(it).format(EVENT_TIME_FORMAT)
    } catch (e: DateTimeParseException) {
        null
    }
}
