// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import com.formdev.flatlaf.FlatDarkLaf
import com.formdev.flatlaf.FlatLaf
import com.formdev.flatlaf.FlatLightLaf
import java.awt.Color
import java.util.concurrent.TimeUnit

/** The colours of the MCOS apps: dark, unless the computer asks for light. */
object Theme {
    var dark = true
        private set
    val background get() = if (dark) Color(0x1C221E) else Color(0xF8FAF5)
    val card get() = if (dark) Color(0x262D28) else Color(0xFFFFFF)
    val raised get() = if (dark) Color(0x2D3831) else Color(0xE3ECDE)
    val line get() = if (dark) Color(0x39433C) else Color(0xD7E0D3)
    val text get() = if (dark) Color(0xE8EEE8) else Color(0x1D2A21)
    val muted get() = if (dark) Color(0x9AA89D) else Color(0x5F6D62)
    val accent get() = if (dark) Color(0x4FB077) else Color(0x2D7A4B)
    val onAccent get() = if (dark) Color(0x0D1510) else Color(0xFFFFFF)

    fun start() {
        dark = System.getenv("MCOS_THEME")?.let { it != "light" } ?: !wantsLight()
        fun Color.hex() = "#%06x".format(rgb and 0xffffff)
        FlatLaf.setGlobalExtraDefaults(mapOf("@background" to background.hex(), "@foreground" to text.hex(), "@accentColor" to accent.hex()))
        if (dark) FlatDarkLaf.setup() else FlatLightLaf.setup()
        for ((key, value) in mapOf(
            "Button.arc" to 999, "Component.arc" to 12, "TextComponent.arc" to 999, "ProgressBar.arc" to 999, "ScrollBar.thumbArc" to 999,
            "ScrollBar.width" to 12, "ScrollBar.showButtons" to false, "Component.focusWidth" to 1, "TitlePane.unifiedBackground" to true,
            "Button.default.foreground" to onAccent, "Button.default.background" to accent, "Slider.trackWidth" to 4,
            "ToolTip.background" to raised, "ToolTip.foreground" to text, "PopupMenu.background" to card, "MenuItem.background" to card,
        )) javax.swing.UIManager.put(key, value)
    }

    private fun ask(vararg command: String): String = try {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        p.outputStream.close()
        if (p.waitFor(3, TimeUnit.SECONDS)) p.inputStream.readAllBytes().decodeToString() else { p.destroy(); "" }
    } catch (e: Exception) { "" }

    private fun wantsLight(): Boolean = when (Computer.kind) {
        Computer.Kind.WINDOWS -> "0x1" in ask("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme")
        Computer.Kind.MAC -> "Dark" !in ask("defaults", "read", "-g", "AppleInterfaceStyle")
        // (0: no wish, 1: dark, 2: light)
        Computer.Kind.LINUX -> "uint32 2" in ask("gdbus", "call", "--session", "--timeout", "2", "--dest", "org.freedesktop.portal.Desktop", "--object-path",
            "/org/freedesktop/portal/desktop", "--method", "org.freedesktop.portal.Settings.Read", "org.freedesktop.appearance", "color-scheme")
    }
}
