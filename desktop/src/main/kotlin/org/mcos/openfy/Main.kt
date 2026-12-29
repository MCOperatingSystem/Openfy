// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

private lateinit var lock: Any  // (kept until the app closes)

/** Whether this is the only Openfy running. A second one only shows the window of the first. */
private fun first(folder: File, show: () -> Unit): Boolean {
    folder.mkdirs()
    val port = File(folder, "port")
    val mine = try { RandomAccessFile(File(folder, "lock"), "rw").channel.also { lock = it }.tryLock() } catch (e: Exception) { return true }
    if (mine == null) {
        try { Socket(InetAddress.getLoopbackAddress(), port.readText().toInt()).use { it.getOutputStream().write(1) } } catch (e: Exception) { App.log("Openfy runs already", e) }
        return false
    }
    try {
        val door = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        port.writeText("${door.localPort}")
        thread(isDaemon = true, name = "door") { while (true) try { door.accept().close(); show() } catch (e: Exception) { Thread.sleep(1000) } }
    } catch (e: Exception) { App.log("Couldn't open the door for a second start", e) }
    return true
}

fun main(args: Array<String>) {
    if ("--version" in args) return println("Openfy ${App.version}")
    // (for the packages: openfy --icon FILE.png SIZE)
    if (args.size == 3 && args[0] == "--icon") {
        System.setProperty("java.awt.headless", "true")
        javax.imageio.ImageIO.write(Window.standInIcon(args[2].toInt()), "png", File(args[1]))
        return
    }
    System.setProperty("awt.useSystemAAFontSettings", "on")
    System.setProperty("apple.awt.application.name", "Openfy")
    System.setProperty("apple.awt.application.appearance", "system")
    System.setProperty("flatlaf.menuBarEmbedded", "true")
    // (so that the panel knows which program the window belongs to)
    if (Computer.kind == Computer.Kind.LINUX) try {
        val kit = java.awt.Toolkit.getDefaultToolkit()
        kit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(kit, "openfy")
    } catch (e: Exception) { }
    var window: Window? = null
    if (!first(Computer.data) { SwingUtilities.invokeLater { window?.let { it.extendedState = it.extendedState and JFrame.ICONIFIED.inv(); it.toFront(); it.requestFocus() } } }) return
    SwingUtilities.invokeLater {
        Theme.start()
        val app = App()
        window = Window(app).apply { isVisible = true }
        if (Computer.kind == Computer.Kind.LINUX) thread(isDaemon = true, name = "panel") { Panel.start(app, window) }
        if (Computer.kind == Computer.Kind.MAC) {
            try { java.awt.Desktop.getDesktop().setQuitHandler { _, answer -> answer.cancelQuit(); window.leave() } } catch (e: Exception) { App.log("No quit handler", e) }
            if (app.settings.getProperty("mac") == null) {
                app.settings["mac"] = "told"
                app.saveSettings()
                try {
                    ProcessBuilder("osascript", "-e", "display dialog \"The Mac version of Openfy is not tested. Nobody has tried it on a real Mac, so parts of it may not work.\" " +
                        "with title \"Openfy\" buttons {\"OK\"} default button 1").start()
                } catch (e: Exception) { App.log("Couldn't show the note", e) }
            }
        }
    }
}
