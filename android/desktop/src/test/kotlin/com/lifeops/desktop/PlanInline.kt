package com.lifeops.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.lifeops.briefing.ui.LocalPlanContext
import kotlin.coroutines.EmptyCoroutineContext

/** Plans on the composition's own thread, so that waiting for idle covers it. */
@Composable
fun PlanInline(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPlanContext provides EmptyCoroutineContext, content = content)
