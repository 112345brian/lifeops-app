package com.lifeops.briefing

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.ui.Signboard
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.gymAccent
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT
import com.lifeops.briefing.ui.MONEY_SOLO_WATCH_ACCENT
import com.lifeops.briefing.ui.MONEY_SOLO_RISK_ACCENT

// The words, figures and colours of the single-stat tiles.

internal val MONEY_TILE_OK_BG = Signboard.Blue
internal val MONEY_TILE_WATCH_BG = Signboard.Yellow
internal val MONEY_TILE_RISK_BG = Color(0xFFAE281C)
internal val MONEY_SOLO_BG = Signboard.Blue

// One opaque background behind the whole combo grid.
internal val COMBO_BG = MONEY_SOLO_BG
internal val COMBO_OUTER_RADIUS = 22.dp
internal val COMBO_DIVIDER_COLOR = Color(0x33FFFFFF)

// The events cell is a dense agenda list, so it has its own smaller sizes.
internal const val COMBO_TILE_VALUE_SP = 14f
internal const val COMBO_EVENTS_HEADER_SP = 11f

internal fun courseworkStatPresentation(hours: Double, severity: String?): SoloStatPresentation {
    val status = when (severity) {
        "risk", "fucked" -> "HEAVY"
        "watch" -> "WATCH"
        else -> "LOAD"
    }
    val accent = when (severity) {
        "risk", "fucked" -> MONEY_SOLO_RISK_ACCENT
        "watch" -> MONEY_SOLO_WATCH_ACCENT
        else -> MONEY_SOLO_OK_ACCENT
    }
    return SoloStatPresentation("COURSEWORK", "${hours}h", status, accent)
}

// Mirrors lifeops/config.py's SLEEP_OK_MIN ("min minutes of real sleep to
// count 'rested'"); sleep has no attention.compute() domain of its own.
private const val SLEEP_OK_MIN = 330

internal fun sleepSeverity(minutes: Int): String = if (minutes < SLEEP_OK_MIN) "watch" else "ok"

internal fun sleepStatPresentation(minutes: Int): SoloStatPresentation {
    val severity = sleepSeverity(minutes)
    val status = if (severity == "watch") "LOW" else "SLEEP"
    val accent = if (severity == "watch") MONEY_SOLO_WATCH_ACCENT else MONEY_SOLO_OK_ACCENT
    return SoloStatPresentation("SLEEP", formatSleepDuration(minutes), status, accent)
}

/** "6h42m" / "6h". */
internal fun formatSleepDuration(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (m == 0) "${h}h" else "${h}h${m}m"
}

internal fun gymStatPresentation(gymRing: GymRing, label: String? = null): SoloStatPresentation {
    val status = tileWord(label) ?: gymStatus(gymRing)
    return SoloStatPresentation("GYM", "${gymRing.gymLast7d}/${gymRing.gymTarget}", status,
        gymAccent(gymRing.color))
}

private fun gymStatus(gymRing: GymRing): String = when {
    gymRing.todayDone -> "DONE"
    gymRing.color == GYM_SKIPPED -> "SKIPPED"
    gymRing.color == "yellow" -> "TODAY"
    gymRing.color == "red" -> "START"
    else -> "OK TODAY"
}

/** The partner and friends routines the social tiles are judged against. */
internal data class SocialCadence(val partner: Routine = partnerRoutine(), val friends: Routine = friendsRoutine())

/** The saved routines, or the defaults where one is missing or unreadable. */
internal fun socialCadence(routines: List<RoutineEntity>): SocialCadence {
    fun saved(default: Routine) = routines.firstOrNull { it.id == default.id }
        ?.let { runCatching { it.toRoutine() }.getOrNull() } ?: default
    return SocialCadence(saved(partnerRoutine()), saved(friendsRoutine()))
}

internal data class SocialMetric(val daysSince: Int, val daysUntil: Int?, val routine: Routine) {
    val fullLabel: String =
        daysUntil?.let { "${daysSince}d ago · ${it}d next" } ?: "${daysSince}d ago"
    val compactLabel: String =
        daysUntil?.let { "${daysSince}d/${it}d" } ?: "${daysSince}d"
    val overdue: Boolean get() = socialOverdue(daysSince, daysUntil, routine)
    val severity: String get() = if (overdue) "watch" else "ok"
    val bgColor: Color
        get() = when (severity) {
            "watch" -> MONEY_TILE_WATCH_BG
            else -> if (daysUntil != null) MONEY_TILE_OK_BG else Color(0x00000000)
        }
}

internal data class SocialItem(
    val emoji: String, val label: String, val metric: SocialMetric,
    /** A rule script's word for this routine's state. */
    val word: String? = null,
)

/** Partner then friends; each is left out until it has ever been logged. */
internal fun socialItems(
    state: BriefingState, ruleLabels: Map<String, String>, cadence: SocialCadence,
): List<SocialItem> = listOfNotNull(
    state.partnerDaysSince?.let {
        SocialItem("💜", "PARTNER", SocialMetric(it, state.partnerDaysUntil, cadence.partner),
            tileWord(ruleLabels["partner"]))
    },
    state.friendDaysSince?.let {
        SocialItem("👥", "FRIENDS", SocialMetric(it, state.friendDaysUntil, cadence.friends),
            tileWord(ruleLabels["friends"]))
    },
)

internal fun socialFocusItem(items: List<SocialItem>): SocialItem? {
    if (items.isEmpty()) return null
    val unplanned = items.filter { it.metric.daysUntil == null }
    if (unplanned.isNotEmpty()) {
        return unplanned.maxByOrNull { it.metric.daysSince }
    }
    return items.minByOrNull { it.metric.daysUntil ?: Int.MAX_VALUE }
}

internal fun socialStatPresentation(items: List<SocialItem>, compact: Boolean): SoloStatPresentation? {
    if (items.isEmpty()) return null
    if (compact || items.size == 1) return socialFocusItem(items)?.let(::socialStatPresentation)
    val first = items[0]
    val second = items[1]
    val focus = socialFocusItem(items) ?: first
    val planned = focus.metric.daysUntil != null
    val accent = if (focus.metric.overdue) MONEY_SOLO_WATCH_ACCENT else MONEY_SOLO_OK_ACCENT
    return SoloStatPresentation(
        label = "SOCIAL",
        value = socialCompactValue(first),
        status = focus.word ?: if (planned) "NEXT" else "AGO",
        accent = accent,
        secondary = socialCompactValue(second),
    )
}

private fun socialCompactValue(item: SocialItem): String {
    val metric = item.metric
    val days = metric.daysUntil ?: metric.daysSince
    val suffix = if (metric.daysUntil != null) "next" else "ago"
    return "${item.label.take(1)} ${days}d $suffix"
}

internal fun socialStatPresentation(item: SocialItem): SoloStatPresentation {
    val metric = item.metric
    val planned = metric.daysUntil != null
    val accent = if (metric.overdue) MONEY_SOLO_WATCH_ACCENT else MONEY_SOLO_OK_ACCENT
    val value = if (planned) "${metric.daysUntil}d" else "${metric.daysSince}d"
    val status = item.word ?: if (planned) "NEXT" else "AGO"
    return SoloStatPresentation(item.label, value, status, accent)
}

/** NWS's free-text forecast as one glyph, by keyword. */
internal fun weatherEmoji(condition: String?): String {
    val c = (condition ?: "").lowercase()
    return when {
        "thunder" in c -> "⛈️"
        "snow" in c || "flurr" in c || "sleet" in c -> "❄️"
        "rain" in c || "shower" in c || "drizzle" in c -> "🌧️"
        "fog" in c || "haze" in c || "mist" in c -> "🌫️"
        "wind" in c -> "💨"
        "cloud" in c || "overcast" in c -> "☁️"
        "clear" in c || "sunny" in c -> "☀️"
        else -> "🌤️"
    }
}
