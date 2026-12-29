// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import javax.swing.SwingUtilities

@DBusInterfaceName("org.mpris.MediaPlayer2")
interface MediaPlayer2 : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
interface MediaPlayer2Player : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(by: Long)
    fun SetPosition(track: DBusPath, position: Long)
    fun OpenUri(uri: String)

    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

/** The media keys, the lock screen and the player in the panel of Linux desktops (MPRIS). */
class Panel private constructor(private val app: App, private val window: Window, private val bus: DBusConnection) : MediaPlayer2, MediaPlayer2Player, Properties {
    private val music = app.music
    private var told = mapOf<String, String>()

    private fun later(what: () -> Unit) = SwingUtilities.invokeLater(what)
    private fun <T> now(what: () -> T): T { var out: Result<T>? = null; SwingUtilities.invokeAndWait { out = runCatching(what) }; return out!!.getOrThrow() }

    override fun getObjectPath() = PATH
    override fun isRemote() = false
    override fun Raise() = later { window.toFront(); window.requestFocus() }
    override fun Quit() = later { window.leave() }
    override fun Next() = later { music.next() }
    override fun Previous() = later { music.previous() }
    override fun Pause() = later { music.pause() }
    override fun PlayPause() = later { music.toggle() }
    override fun Stop() = later { music.pause() }
    override fun Play() = later { if (!music.wanted) music.resume() }
    override fun Seek(by: Long) = later { music.seek(music.position + by / 1000) }
    override fun SetPosition(track: DBusPath, position: Long) = later { if (track.path == trackPath()) music.seek(position / 1000) }
    override fun OpenUri(uri: String) {}

    private fun trackPath() = music.song?.let { s -> "/org/mcos/openfy/song/" + s.id.map { if (it.isLetterOrDigit()) "$it" else "_%x".format(it.code) }.joinToString("") } ?: "/org/mpris/MediaPlayer2/TrackList/NoTrack"

    private fun app() = mapOf<String, Variant<*>>("CanQuit" to Variant(true), "CanRaise" to Variant(true), "HasTrackList" to Variant(false), "Identity" to Variant("Openfy"),
        "DesktopEntry" to Variant("openfy"), "SupportedUriSchemes" to Variant(arrayOf<String>(), "as"), "SupportedMimeTypes" to Variant(arrayOf<String>(), "as"))

    private fun player(): Map<String, Variant<*>> {
        val song = music.song
        val data = HashMap<String, Variant<*>>()
        data["mpris:trackid"] = Variant(DBusPath(trackPath()))
        if (song != null) {
            data["mpris:length"] = Variant(song.seconds * 1_000_000L)
            data["mpris:artUrl"] = Variant(song.cover)
            data["xesam:title"] = Variant(song.title)
            data["xesam:artist"] = Variant(arrayOf(song.artist), "as")
        }
        return mapOf("PlaybackStatus" to Variant(if (song == null) "Stopped" else if (music.wanted) "Playing" else "Paused"),
            "Metadata" to Variant(data, "a{sv}"), "Position" to Variant(music.position * 1000), "Volume" to Variant(music.volume.toDouble()), "Rate" to Variant(1.0),
            "MinimumRate" to Variant(1.0), "MaximumRate" to Variant(1.0), "CanGoNext" to Variant(song != null && !music.quiz), "CanGoPrevious" to Variant(song != null && !music.quiz),
            "CanPlay" to Variant(true), "CanPause" to Variant(true), "CanSeek" to Variant(song != null), "CanControl" to Variant(true))
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A : Any?> Get(which: String, name: String): A = GetAll(which)[name] as A
    override fun <A : Any?> Set(which: String, name: String, value: A) {
        val v = (value as? Variant<*>)?.value ?: value
        if (name == "Volume" && v is Double) later { music.volume = v.toFloat().coerceIn(0f, 1f); app.changed() }
    }
    override fun GetAll(which: String): Map<String, Variant<*>> = if (which == "org.mpris.MediaPlayer2") app() else now(::player)

    /** Tells the desktop what's different now. */
    private fun tell() {
        val all = player() - "Position"
        val new = all.mapValues { "${it.value}" + if (it.key == "Metadata") trackPath() else "" }
        val changed = all.filterKeys { new[it] != told[it] }
        told = new
        if (changed.isNotEmpty()) send(Properties.PropertiesChanged(PATH, "org.mpris.MediaPlayer2.Player", changed, emptyList()))
    }
    private fun send(signal: DBusSignal) = try { bus.sendMessage(signal) } catch (e: Exception) { App.log("Couldn't tell the panel", e) }

    companion object {
        private const val PATH = "/org/mpris/MediaPlayer2"

        fun start(app: App, window: Window) {
            try {
                if (System.getenv("DBUS_SESSION_BUS_ADDRESS") == null) return
                val bus = DBusConnectionBuilder.forSessionBus().withShared(false).build()
                val panel = Panel(app, window, bus)
                bus.requestBusName("org.mpris.MediaPlayer2.openfy")
                bus.exportObject(PATH, panel)
                SwingUtilities.invokeLater {
                    val before = app.changed
                    app.changed = { before(); panel.tell() }
                    app.music.jumped = { panel.send(MediaPlayer2Player.Seeked(PATH, app.music.position * 1000)) }
                    panel.tell()
                }
            } catch (e: Throwable) { App.log("No media keys", e) }
        }
    }
}
