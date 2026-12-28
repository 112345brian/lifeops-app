package com.lifeops.desktop

import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** Drawn per size, so Windows picks one for the title bar and taskbar instead of shrinking one. */
internal val WINDOW_ICON_SIZES = listOf(16, 20, 24, 32, 48, 64, 256)

/** The launcher mark on its dark tile, from resources/icon. */
internal fun windowIcons(): List<BufferedImage> = WINDOW_ICON_SIZES.map { size ->
    val source = checkNotNull(WindowIcons::class.java.getResource("/icon/$size.png")) { "missing icon $size" }
    ImageIO.read(source)
}

private object WindowIcons
