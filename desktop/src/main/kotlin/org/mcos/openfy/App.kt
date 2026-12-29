// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.net.NetworkInterface
import java.util.Properties

/** Everything of the app that isn't a window. Its functions are for the window's thread. */
class App(data: File = Computer.data, cache: File = Computer.cache, music: File = Computer.music) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Tells the window that something may look different now. */
    var changed: () -> Unit = {}
    /** Shows a short message to the person. */
    var say: (String) -> Unit = {}

    private val settingsFile = File(data.apply { mkdirs() }, "settings.properties")
    val settings = Properties().apply { if (settingsFile.exists()) settingsFile.inputStream().use(::load) }
    fun saveSettings() = try { settingsFile.outputStream().use { settings.store(it, null) } } catch (e: Exception) { log("Couldn't save the settings", e) }

    val source: Source = System.getProperty("openfy.source")?.let(::Pretend) ?: YouTube(aac = true)
    val files = SongFiles(File(cache, "songs"), source)
    val ear = ComputerEar(files)
    val library = Library(File(data, "library.json")).also { it.changed = { scope.launch { changed(); downloads.sync() } } }
    private val djs = HashMap<Long, Dj>()
    /** The DJ of the mood they're in. */
    val dj: Dj get() = synchronized(djs) { val mood = library.mood; djs.getOrPut(mood) { Dj(library, source, ear, mood = mood) } }
    val music = Music(this)
    val downloads = Downloads(this, File(music, "Openfy"))

    init {
        // (and for songs that couldn't be downloaded, or an internet that came back)
        scope.launch { while (true) { downloads.sync(); delay(5 * 60_000L) } }
    }

    val offline: Boolean get() = try { NetworkInterface.networkInterfaces().noneMatch { it.isUp && !it.isLoopback } } catch (e: Exception) { false }

    // -- moods: a separate DJ for each
    fun chooseMood(id: Long) {
        if (id == library.mood) return
        library.chooseMood(id)
        music.moodChanged()
    }
    fun newMood(name: String) = chooseMood(library.newMood(name).id)
    fun deleteMood(id: Long) {
        if (id == library.mood) chooseMood(0)
        library.deleteMood(id)
    }

    /** What went wrong, in words that help. */
    fun explain(e: Throwable?): String = generateSequence(e) { it.cause }.toList().let { all ->
        when {
            all.any { it is NoSound } -> "No speakers or headphones found. Connect some, then press play."
            offline -> "No internet. Your downloaded songs still play."
            all.any { "bot" in it.javaClass.simpleName.lowercase() || "ReCaptcha" in it.javaClass.simpleName } ->
                "YouTube wants to check that you're not a robot. Turn a VPN off if you use one, or try again later."
            else -> "YouTube didn't answer. Try again in a moment."
        }
    }

    companion object {
        val version: String by lazy { App::class.java.getResource("/version.txt")!!.readText().trim() }
        fun log(what: String, e: Throwable? = null) = System.err.println("Openfy: $what" + (e?.let { ": " + it.stackTraceToString().lines().take(12).joinToString("\n") } ?: ""))
    }
}

/** The pretend YouTube of tests/pretend.py. */
private class Pretend(private val home: String) : Source {
    private fun ask(what: String, words: String) = org.json.JSONArray(java.net.URI("$home/$what?q=${java.net.URLEncoder.encode(words, "UTF-8")}&kind=m4a").toURL().readText())
    private fun songs(what: String, words: String) = ask(what, words).let { all ->
        (0 until all.length()).map { all.getJSONObject(it) }.map {
            Song(it.getString("id"), it.getString("title"), it.getString("artist"), it.getInt("seconds"), "$home/cover?q=${it.getString("id")}")
        }
    }
    override fun search(words: String) = songs("search", words)
    override fun creators(words: String) = ask("creators", words).let { all -> (0 until all.length()).map { all.getString(it) } }
    override fun byCreator(name: String) = songs("search", name)
    override fun similar(song: Song) = songs("similar", song.id)
    override fun genre(genre: Genre) = songs("genre", genre.name)
    override fun audio(id: String): String = ask("audio", id).getString(0)
}
