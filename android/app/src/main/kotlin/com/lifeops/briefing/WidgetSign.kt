package com.lifeops.briefing

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.detail
import com.lifeops.briefing.ui.rankSign
import java.time.Instant
import java.time.ZoneId
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.ui.Signboard

/** Signboard colours for the home screen widgets (Glance cannot use the app's Overpass font). */
internal object Sign {
    val Screen = ColorProvider(day = Color(0xFFECEEEA), night = Color(0xFF121417))
    val Ink = ColorProvider(day = Signboard.Charcoal, night = Signboard.BoardInk)
    val Muted = ColorProvider(day = Color(0xFF4C535B), night = Color(0xFFAAB1B9))
    val Header = ColorProvider(day = Signboard.Charcoal, night = Color(0xFF1C2025))
    val HeaderInk = ColorProvider(Signboard.BoardInk)
    val Board = ColorProvider(day = Signboard.Charcoal, night = Color(0xFF1C2025))
    val PanelInk = ColorProvider(Color.White)
    val PanelMuted = ColorProvider(Color(0xFFC3C8CE))
    val Time = ColorProvider(Signboard.Yellow)

    /** The one surface every widget panel and tile sits on. */
    val PanelColor = Color(0xFF1C2025)

    /** Strong colour means "act on this": yellow for watch, red for risk, nothing otherwise. */
    fun severityAccent(severity: String?): Color = when (severity) {
        "watch" -> Signboard.Yellow
        "risk", "fucked" -> Color(0xFFFF8A7A)
        else -> Color.White
    }

    /** Text colour on a tile filled by [severity]: yellow tiles need dark text. */
    fun tileInk(severity: String?): Color = if (severity == "watch") Signboard.Charcoal else Color.White
}

/** Shared sizes: one outer and one inner corner, the smallest text and the smallest tap target. */
internal const val WIDGET_OUTER_RADIUS_DP = 22
internal const val WIDGET_INNER_RADIUS_DP = 14
internal const val WIDGET_MIN_TEXT_SP = 11f
internal const val WIDGET_TOUCH_DP = 48

/** When the shown snapshot was fetched, for a widget too small to carry the freshness line. */
internal val LocalSnapshotFetchedAt = compositionLocalOf<Long?> { null }

private val SEVERITY_SYMBOLS = mapOf("ok" to "●", "watch" to "▲", "risk" to "◆", "fucked" to "■")

/** Once gym is done or skipped today the widget stops asking for it, as the Today screen does. */
internal fun quietGym(state: BriefingState, gym: GymRing?): BriefingState {
    if (gym == null || !(gym.todayDone || gym.color == GYM_SKIPPED)) return state
    return state.without(setOf("gym"))
}

private const val WIDGET_REASONS = 6

/**
 * The widget's reasons in the Today sign's order, see [rankSign]. Events are left out,
 * as the widget lists them already. [remote] is whether there is a FlowSavvy.
 */
internal fun BriefingState.ranked(
    owned: List<OwnedTaskEntity>, hours: WorkHours, busy: List<TimeSpan>, remote: Boolean,
    now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
): BriefingState {
    // Nothing worked out yet stays nothing.
    if (attentionState == null) return this
    val tasks = owned.map { it.toSync() }
    val items = rankSign(reasons, tasks, ownedFits(owned, hours, now, zone, busy), emptyList(), remote, now, zone).items
    // Each other domain stays, for its tile's colour.
    val shown = (items.take(WIDGET_REASONS) + items.filter { it.domain != "coursework" }).distinct()
    return if (shown == reasons) this else withReasons(shown)
}

/** Drops the reasons for [domains] and re-derives the header from what is left. */
internal fun BriefingState.without(domains: Set<String>): BriefingState {
    val kept = reasons.filterNot { it.domain in domains }
    return if (kept.size == reasons.size) this else withReasons(kept)
}

/** [kept] as the reasons, with the header worked out from them. */
private fun BriefingState.withReasons(kept: List<AttentionReason>): BriefingState {
    val worst = kept.maxByOrNull { SEVERITY_RANK[it.severity] ?: 0 }
    val severity = worst?.severity ?: "ok"
    return copy(
        reasons = kept, attentionState = severity, attentionLabel = severity.uppercase(),
        attentionSymbol = SEVERITY_SYMBOLS[severity],
        attentionHeadline = worst?.let { it.detail() ?: it.title },
    )
}
