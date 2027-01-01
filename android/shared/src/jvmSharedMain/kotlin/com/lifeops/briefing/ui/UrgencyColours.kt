package com.lifeops.briefing.ui

import androidx.compose.ui.graphics.Color
import com.lifeops.briefing.calendar.Urgency

/* The one green, orange and red for how close a task is to its due time. */

/** For blocks and marks. */
internal val Urgency.fill: Color
    get() = when (this) {
        Urgency.ON_TIME -> Color(0xFF3FAE6A)
        Urgency.SOON -> Color(0xFFF08C2E)
        Urgency.LATE -> Color(0xFFE5484D)
    }

/** The same hues, readable as text on a light or [dark] surface. */
internal fun Urgency.text(dark: Boolean): Color = when (this) {
    Urgency.ON_TIME -> if (dark) Color(0xFF7FD59A) else Color(0xFF1E6B45)
    Urgency.SOON -> if (dark) Color(0xFFFFB870) else Color(0xFF9A5200)
    Urgency.LATE -> if (dark) Color(0xFFFF8589) else Color(0xFFB3261E)
}
