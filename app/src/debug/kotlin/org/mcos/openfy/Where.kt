// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder

/** The pretend YouTube of tests/pretend.py, on the computer that runs the emulator. */
fun musicSource(): Source = object : Source {
    private val home = "http://10.0.2.2:8765"
    private fun ask(what: String, words: String): JSONArray =
        JSONArray(URL("$home/$what?q=${URLEncoder.encode(words, "UTF-8")}").openConnection()
            .apply { connectTimeout = 5000; readTimeout = 15000 }.getInputStream().use { it.readBytes().decodeToString() })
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
    override fun audio(id: String) = ask("audio", id).getString(0)
}
