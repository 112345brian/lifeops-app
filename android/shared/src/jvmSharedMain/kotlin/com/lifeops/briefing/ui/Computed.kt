package com.lifeops.briefing.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where screens plan. Off the main thread: the planner runs people's scripts.
 * A UI test puts EmptyCoroutineContext here so that waiting for idle covers it. */
val LocalPlanContext = staticCompositionLocalOf<CoroutineContext> { Dispatchers.Default }

/** [work] redone off the main thread whenever a key changes; [initial] until the
 * first answer, and the last answer while the next one is worked out. */
@Composable
fun <T> computed(vararg keys: Any?, initial: T, work: () -> T): State<T> {
    val context = LocalPlanContext.current
    return produceState(initial, *keys) { value = withContext(context) { work() } }
}
