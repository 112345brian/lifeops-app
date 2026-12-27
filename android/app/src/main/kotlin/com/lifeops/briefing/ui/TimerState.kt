package com.lifeops.briefing.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** Changes whenever a timer or Pomodoro block does, also while the app was away, and on
 * each return, so what is shown is read again. */
@Composable
internal fun rememberTimerTick(context: Context): Int {
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ }
        val watched = listOf("task_timers", "pomodoro").map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        watched.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
        // Anything that changed before the listener was in place.
        tick++
        onDispose { watched.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) } }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return tick
}
