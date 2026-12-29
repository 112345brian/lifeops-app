package com.lifeops.briefing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** Where the phone keeps its planned costs, and word that they changed. */
object PhoneCosts {
    private val changes = MutableStateFlow(0)
    val version = changes.asStateFlow()

    fun file(context: Context) = CostFile(File(context.filesDir, "costs.json"))

    fun changed() = changes.update { it + 1 }
}
