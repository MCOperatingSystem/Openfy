// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import javax.swing.Icon

/** The shape of an icon, drawn on a square of 24 by 24. */
class Glyph(path: String) {
    val shape = Path2D.Double().also { p ->
        for (part in Regex("([MLCQZ])([^MLCQZ]*)").findAll(path)) {
            val n = part.groupValues[2].trim().split(" ").filter { it.isNotEmpty() }.map { it.toDouble() }
            when (part.groupValues[1]) {
                "M" -> p.moveTo(n[0], n[1])
                "L" -> p.lineTo(n[0], n[1])
                "C" -> p.curveTo(n[0], n[1], n[2], n[3], n[4], n[5])
                "Q" -> p.quadTo(n[0], n[1], n[2], n[3])
                else -> p.closePath()
            }
        }
    }

    /** [colour]: null is the colour of the text next to it. */
    fun icon(size: Int = 20, colour: (() -> Color)? = null): Icon = object : Icon {
        override fun getIconWidth() = size
        override fun getIconHeight() = size
        override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
            val d = g.create() as Graphics2D
            d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            d.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            d.color = if (c.isEnabled) colour?.invoke() ?: c.foreground else Theme.muted
            d.translate(x, y)
            d.scale(size / 24.0, size / 24.0)
            d.fill(shape)
            d.dispose()
        }
    }
}

/** Google's Material icons (Apache 2.0). */
object Icons {
    val home = Glyph("M10 20L10 14L14 14L14 20L19 20L19 12L22 12L12 3L2 12L5 12L5 20L10 20Z")
    val search = Glyph("M15.5 14L14.71 14L14.43 13.73C15.44 12.55 16 11.05 16 9.5C16 5.91 13.09 3 9.5 3C5.91 3 3 5.91 3 9.5C3 13.09 5.91 16 9.5 16C11.11 16 12.59 15.41 13.73 14.43L14 14.71L14 15.5L19 20.49L20.49 19L15.5 14ZM9.5 14C7.01 14 5 11.99 5 9.5C5 7.01 7.01 5 9.5 5C11.99 5 14 7.01 14 9.5C14 11.99 11.99 14 9.5 14Z")
    val libraryMusic = Glyph("M20 2L8 2C6.9 2 6 2.9 6 4L6 16C6 17.1 6.9 18 8 18L20 18C21.1 18 22 17.1 22 16L22 4C22 2.9 21.1 2 20 2ZM18 7L15 7L15 12.5C15 13.88 13.88 15 12.5 15C11.12 15 10 13.88 10 12.5C10 11.12 11.12 10 12.5 10C13.07 10 13.58 10.19 14 10.51L14 5L18 5L18 7ZM4 6L2 6L2 20C2 21.1 2.9 22 4 22L18 22L18 20L4 20L4 6Z")
    val playArrow = Glyph("M8 5L8 19L19 12L8 5Z")
    val pause = Glyph("M6 19L10 19L10 5L6 5L6 19ZM14 5L14 19L18 19L18 5L14 5Z")
    val skipNext = Glyph("M6 18L14.5 12L6 6L6 18ZM16 6L16 18L18 18L18 6L16 6Z")
    val skipPrevious = Glyph("M6 6L8 6L8 18L6 18L6 6ZM9.5 12L18 18L18 6L9.5 12Z")
    val favorite = Glyph("M12 21.35L10.55 20.03C5.4 15.36 2 12.28 2 8.5C2 5.42 4.42 3 7.5 3C9.24 3 10.91 3.81 12 5.09C13.09 3.81 14.76 3 16.5 3C19.58 3 22 5.42 22 8.5C22 12.28 18.6 15.36 13.45 20.04L12 21.35Z")
    val favoriteBorder = Glyph("M16.5 3C14.76 3 13.09 3.81 12 5.09C10.91 3.81 9.24 3 7.5 3C4.42 3 2 5.42 2 8.5C2 12.28 5.4 15.36 10.55 20.04L12 21.35L13.45 20.03C18.6 15.36 22 12.28 22 8.5C22 5.42 19.58 3 16.5 3ZM12.1 18.55L12 18.65L11.9 18.55C7.14 14.24 4 11.39 4 8.5C4 6.5 5.5 5 7.5 5C9.04 5 10.54 5.99 11.07 7.36L12.94 7.36C13.46 5.99 14.96 5 16.5 5C18.5 5 20 6.5 20 8.5C20 11.39 16.86 14.24 12.1 18.55Z")
    val add = Glyph("M19 13L13 13L13 19L11 19L11 13L5 13L5 11L11 11L11 5L13 5L13 11L19 11L19 13Z")
    val moreVert = Glyph("M12 8C13.1 8 14 7.1 14 6C14 4.9 13.1 4 12 4C10.9 4 10 4.9 10 6C10 7.1 10.9 8 12 8ZM12 10C10.9 10 10 10.9 10 12C10 13.1 10.9 14 12 14C13.1 14 14 13.1 14 12C14 10.9 13.1 10 12 10ZM12 16C10.9 16 10 16.9 10 18C10 19.1 10.9 20 12 20C13.1 20 14 19.1 14 18C14 16.9 13.1 16 12 16Z")
    val close = Glyph("M19 6.41L17.59 5L12 10.59L6.41 5L5 6.41L10.59 12L5 17.59L6.41 19L12 13.41L17.59 19L19 17.59L13.41 12L19 6.41Z")
    val delete = Glyph("M6 19C6 20.1 6.9 21 8 21L16 21C17.1 21 18 20.1 18 19L18 7L6 7L6 19ZM19 4L15.5 4L14.5 3L9.5 3L8.5 4L5 4L5 6L19 6L19 4Z")
    val edit = Glyph("M3 17.25L3 21L6.75 21L17.81 9.94L14.06 6.19L3 17.25ZM20.71 7.04C20.9 6.85 21 6.6 21 6.34C21 6.07 20.9 5.82 20.71 5.63L18.37 3.29C18.18 3.1 17.93 3 17.66 3C17.4 3 17.15 3.1 16.96 3.29L15.13 5.12L18.88 8.87L20.71 7.04Z")
    val arrowBack = Glyph("M20 11L7.83 11L13.42 5.41L12 4L4 12L12 20L13.41 18.59L7.83 13L20 13L20 11Z")
    val queueMusic = Glyph("M15 6L3 6L3 8L15 8L15 6ZM15 10L3 10L3 12L15 12L15 10ZM3 16L11 16L11 14L3 14L3 16ZM17 6L17 14.18C16.69 14.07 16.35 14 16 14C14.34 14 13 15.34 13 17C13 18.66 14.34 20 16 20C17.66 20 19 18.66 19 17L19 8L22 8L22 6L17 6Z")
    val volumeUp = Glyph("M3 9L3 15L7 15L12 20L12 4L7 9L3 9ZM16.5 12C16.5 10.29 15.53 8.73 14 7.97L14 16.02C15.48 15.29 16.5 13.77 16.5 12ZM14 3.23L14 5.29C16.89 6.15 19 8.83 19 12C19 15.17 16.89 17.85 14 18.71L14 20.77C18.01 19.86 21 16.28 21 12C21 7.72 18.01 4.14 14 3.23Z")
    val volumeOff = Glyph("M16.5 12C16.5 10.29 15.53 8.73 14 7.97L14 10.18L16.45 12.63C16.48 12.43 16.5 12.22 16.5 12ZM19 12C19 12.94 18.8 13.82 18.46 14.64L19.97 16.15C20.65 14.87 21 13.45 21 12C21 7.72 18.01 4.14 14 3.23L14 5.29C16.89 6.15 19 8.83 19 12ZM4.27 3L3 4.27L7.73 9L3 9L3 15L7 15L12 20L12 13.27L16.25 17.52C15.58 18.04 14.83 18.45 14 18.7L14 20.76C15.35 20.45 16.62 19.83 17.69 18.95L19.73 21L21 19.73L12 10.73L4.27 3ZM12 4L9.91 6.09L12 8.18L12 4Z")
    val sync = Glyph("M12 4L12 1L8 5L12 9L12 6C15.31 6 18 8.69 18 12C18 13.01 17.75 13.97 17.3 14.8L18.76 16.26C19.54 15.03 20 13.57 20 12C20 7.58 16.42 4 12 4ZM12 18C8.69 18 6 15.31 6 12C6 10.99 6.25 10.03 6.7 9.2L5.24 7.74C4.46 8.97 4 10.43 4 12C4 16.42 7.58 20 12 20L12 23L16 19L12 15L12 18Z")
    val star = Glyph("M12 17.27L18.18 21L16.54 13.97L22 9.24L14.81 8.63L12 2L9.19 8.63L2 9.24L7.46 13.97L5.82 21L12 17.27Z")
    val starBorder = Glyph("M22 9.24L14.81 8.62L12 2L9.19 8.63L2 9.24L7.46 13.97L5.82 21L12 17.27L18.18 21L16.55 13.97L22 9.24ZM12 15.4L8.24 17.67L9.24 13.39L5.92 10.51L10.3 10.13L12 6.1L13.71 10.14L18.09 10.52L14.77 13.4L15.77 17.68L12 15.4Z")
    val musicNote = Glyph("M12 3L12 13.55C11.41 13.21 10.73 13 10 13C7.79 13 6 14.79 6 17C6 19.21 7.79 21 10 21C12.21 21 14 19.21 14 17L14 7L18 7L18 3L12 3Z")
    val download = Glyph("M5 20L19 20L19 18L5 18L5 20ZM19 9L15 9L15 3L9 3L9 9L5 9L12 16L19 9Z")
    val autoAwesome = Glyph("M19 9L20.25 6.25L23 5L20.25 3.75L19 1L17.75 3.75L15 5L17.75 6.25L19 9ZM11.5 9.5L9 4L6.5 9.5L1 12L6.5 14.5L9 20L11.5 14.5L17 12L11.5 9.5ZM19 15L17.75 17.75L15 19L17.75 20.25L19 23L20.25 20.25L23 19L20.25 17.75L19 15Z")
}
