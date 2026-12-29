package com.lifeops.briefing.ui

import android.view.Choreographer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.ContinuationInterceptor

/**
 * Lets Compose respond in a test that ran after others. Robolectric drops the message an
 * earlier test's Compose was waiting for, and the one dispatcher they all share then never
 * runs again; running it by hand frees it.
 */
internal fun wakeCompose() {
    Snapshot.sendApplyNotifications()
    val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher
    val callback = AndroidUiDispatcher::class.java.getDeclaredField("dispatchCallback").apply { isAccessible = true }
    val queued = callback.get(dispatcher)
    // Both kinds of work it can be left holding: ordinary tasks, then frames.
    (queued as Runnable).run()
    (queued as Choreographer.FrameCallback).doFrame(System.nanoTime())
}
