package com.lifeops.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import kotlinx.coroutines.awaitCancellation

/**
 * The window's keys: C for a task, N for something new, / to search. Esc closes dialogs by
 * itself. A key press is held here until the page it is for has taken it.
 */
class Shortcuts {
    /** True while a text field has the keyboard, when letters are only letters. */
    var typing by mutableStateOf(false)
    var newWanted by mutableStateOf(false)
    var searchWanted by mutableStateOf(false)

    /**
     * Acts on the release, so the key's own character cannot land in the field
     * it opens. False when the key is not one of these.
     */
    fun handle(key: Key, type: KeyEventType, modified: Boolean, onPage: (Page) -> Unit): Boolean {
        if (typing || modified || type != KeyEventType.KeyUp) return false
        when (key) {
            Key.N -> askNew(onPage)
            // As in FlowSavvy: a task, wherever this is pressed.
            Key.C -> {
                onPage(Page.TASKS)
                newWanted = true
            }
            Key.Slash -> {
                onPage(Page.TASKS)
                searchWanted = true
            }
            else -> return false
        }
        return true
    }

    /** What N does, and the sidebar's button for it. */
    fun askNew(onPage: (Page) -> Unit) {
        onPage(Page.TASKS)
        newWanted = true
    }

    fun handle(event: KeyEvent, onPage: (Page) -> Unit): Boolean = handle(
        event.key, event.type,
        event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || event.isShiftPressed, onPage,
    )
}

/** Ctrl+K or Cmd+K, which searches even while typing. Not with Alt: AltGr arrives as Ctrl+Alt. */
internal fun isSearchKey(key: Key, type: KeyEventType, command: Boolean, alt: Boolean): Boolean =
    key == Key.K && type == KeyEventType.KeyDown && command && !alt

/** Notes in [shortcuts] while any text field under [content] is being typed in. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WatchTyping(shortcuts: Shortcuts, content: @Composable () -> Unit) {
    // How many fields have a session: moving between two must not read as neither.
    val fields = remember { intArrayOf(0) }
    InterceptPlatformTextInput(
        interceptor = { request, next ->
            fields[0]++
            shortcuts.typing = true
            try {
                next.startInputMethod(request)
                awaitCancellation()
            } finally {
                shortcuts.typing = --fields[0] > 0
            }
        },
        content = content,
    )
}
