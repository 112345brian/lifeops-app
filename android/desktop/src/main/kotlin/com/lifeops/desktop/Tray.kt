package com.lifeops.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import java.awt.Frame

/** The notification-area icon: click or Open shows the window, Quit ends the app. */
@Composable
internal fun ApplicationScope.LifeOpsTray(onOpen: () -> Unit, onQuit: () -> Unit) {
    // 32 px covers the tray's 16 px up to 200% display scaling.
    val icon = remember {
        BitmapPainter(windowIcons()[WINDOW_ICON_SIZES.indexOf(32)].toComposeImageBitmap())
    }
    Tray(icon = icon, tooltip = "LifeOps", onAction = onOpen) {
        Item("Open LifeOps", onClick = onOpen)
        Item("Quit", onClick = onQuit)
    }
}

/** Also brings back a minimized window, keeping it maximized if it was. */
internal fun Frame.bringToFront() {
    extendedState = extendedState and Frame.ICONIFIED.inv()
    toFront()
    requestFocus()
}
