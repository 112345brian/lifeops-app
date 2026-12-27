package com.lifeops.briefing

import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.ui.Signboard

/** Signboard colours for the home screen widgets (Glance cannot use the app's Overpass font). */
internal object Sign {
    val Screen = ColorProvider(day = Color(0xFFECEEEA), night = Color(0xFF121417))
    val Ink = ColorProvider(day = Signboard.Charcoal, night = Signboard.BoardInk)
    val Muted = ColorProvider(day = Color(0xFF4C535B), night = Color(0xFFAAB1B9))
    val Header = ColorProvider(day = Signboard.Yellow, night = Color(0xFF26292E))
    val HeaderInk = ColorProvider(day = Signboard.Charcoal, night = Signboard.Yellow)
    val Board = ColorProvider(day = Signboard.Charcoal, night = Color(0xFF1C2025))
    val PanelInk = ColorProvider(Color.White)
    val PanelMuted = ColorProvider(Color(0xFFCFDAF2))
    val Time = ColorProvider(Signboard.Yellow)

    /** Text colour on a tile filled by [severity]: yellow tiles need dark text. */
    fun tileInk(severity: String?): Color = if (severity == "watch") Signboard.Charcoal else Color.White
}

private val SEVERITY_SYMBOLS = mapOf("ok" to "●", "watch" to "▲", "risk" to "◆", "fucked" to "■")

/** Once gym is done or skipped today the widget stops asking for it, as the Today screen does. */
internal fun quietGym(state: BriefingState, gym: GymRing?): BriefingState {
    if (gym == null || !(gym.todayDone || gym.color == GYM_SKIPPED)) return state
    val kept = state.reasons.filterNot { it.domain == "gym" }
    if (kept.size == state.reasons.size) return state
    val worst = kept.maxByOrNull { SEVERITY_RANK[it.severity] ?: 0 }?.severity ?: "ok"
    return state.copy(
        reasons = kept, attentionState = worst, attentionLabel = worst.uppercase(),
        attentionSymbol = SEVERITY_SYMBOLS[worst],
    )
}

internal const val GYM_SKIPPED = "skipped"
