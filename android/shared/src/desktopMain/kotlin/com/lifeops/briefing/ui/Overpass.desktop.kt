package com.lifeops.briefing.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

// The same files the phone uses; the build adds Android's res folder to the
// desktop resources so there is one copy of each.
internal actual val Overpass: FontFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold, FontWeight.Black)
        .map { Font("font/overpass_${it.weight}.ttf", it) },
)
