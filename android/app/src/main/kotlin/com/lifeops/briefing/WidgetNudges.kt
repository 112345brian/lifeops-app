package com.lifeops.briefing

import androidx.compose.runtime.compositionLocalOf
import com.lifeops.briefing.data.WidgetSection

/** The rule script's words for routine state, by routine id, for tiles deep in the widget. */
internal val LocalRuleLabels = compositionLocalOf { emptyMap<String, String>() }

/** A script label cut to what a tile's one-line status can hold. */
internal fun tileWord(label: String?): String? = label?.trim()?.takeIf { it.isNotEmpty() }?.take(12)?.uppercase()

internal const val NUDGE_LINE_DP = 20
internal const val MAX_NUDGE_LINES = 2
private const val MEDIUM_NUDGE_HEIGHT_DP = 190

/**
 * How many nudge lines the sign has room for. Nudges come last: they only get
 * height nothing else wants. [spareDp] is what a LARGE widget has left after its
 * lists; a MEDIUM one shows one line only when it is tall and holds tiles alone.
 */
internal fun nudgeLineCount(
    bucket: WidgetSizeBucket, heightDp: Int, spareDp: Int, sections: List<WidgetSection>, available: Int,
): Int = when (bucket) {
    WidgetSizeBucket.SMALL -> 0
    WidgetSizeBucket.MEDIUM -> {
        val tilesOnly = WidgetSection.WEATHER !in sections && WidgetSection.SOCIAL !in sections
        minOf(if (tilesOnly && heightDp >= MEDIUM_NUDGE_HEIGHT_DP) 1 else 0, available)
    }
    WidgetSizeBucket.LARGE -> minOf((spareDp / NUDGE_LINE_DP).coerceIn(0, MAX_NUDGE_LINES), available)
}
