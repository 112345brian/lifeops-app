package com.lifeops.briefing.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.lifeops.briefing.shared.R

internal actual val Overpass: FontFamily = FontFamily(
    Font(R.font.overpass_400, FontWeight.Normal),
    Font(R.font.overpass_600, FontWeight.SemiBold),
    Font(R.font.overpass_700, FontWeight.Bold),
    Font(R.font.overpass_800, FontWeight.ExtraBold),
    Font(R.font.overpass_900, FontWeight.Black),
)
