// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.net.URI

/** Saves songs as MP3s in Music/Openfy, one after the other. */
class Downloads(private val app: App, val folder: File) {
    private val waiting = ArrayDeque<Song>()
    private var busy = false
    /** Song id to how much is done (0 to 1). */
    val progress = HashMap<String, Float>()

    fun start(songs: List<Song>) {
        val have = app.library.downloads()
        val new = songs.filter { it.id !in have && it.id !in progress }
        if (new.isEmpty()) return app.say("Already downloaded")
        app.say(if (new.size == 1) "Downloading ${new[0].title}" else "Downloading ${new.size} songs")
        waiting += new
        for (s in new) progress[s.id] = 0f
        app.changed()
        if (!busy) { busy = true; app.scope.launch { work() } }
    }

    val left get() = waiting.size

    private suspend fun work() {
        var done = 0
        while (waiting.isNotEmpty()) {
            val song = waiting.first()
            try {
                val file = runInterruptible(Dispatchers.IO) { save(song) { part -> app.scope.launch { if (song.id in progress) { progress[song.id] = part; app.changed() } } } }
                app.library.downloaded(song, file.path)
                done++
            } catch (e: Exception) {
                App.log("Couldn't download ${song.id}", e)
                app.say(when {
                    app.offline -> "No internet, so ${song.title} wasn't downloaded."
                    !folder.isDirectory || folder.usableSpace < 20_000_000 -> "There is no room to save songs in ${folder.path}."
                    else -> "${song.title} couldn't be downloaded. Try again in a moment."
                })
            }
            waiting.removeFirst()
            progress -= song.id
            app.changed()
        }
        if (done > 0) app.say(if (done == 1) "Saved in ${folder.path}" else "$done songs saved in ${folder.path}")
        busy = false
    }

    fun delete(song: Song) {
        app.library.downloads()[song.id]?.let { File(it).delete() }
        app.library.downloaded(song, null)
    }

    private fun save(song: Song, progress: (Float) -> Unit): File {
        folder.mkdirs()
        val name = Mp3.fileName(song)
        // (another song with the same name)
        val file = generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) name else name.removeSuffix(".mp3") + " ($it).mp3") }.first { !it.exists() }
        val part = File(folder, ".${song.id}.part")
        try {
            part.outputStream().buffered(1 shl 16).use { out ->
                var mp3: Mp3? = null
                var shown = 0f
                var heard = 0L
                AacDecoder(app.files.open(song.id)).use { decoder ->
                    decoder.decode(0) { pcm, n, rate, channels, time ->
                        val m = mp3 ?: Mp3(out, rate, channels, song, cover(song)).also { mp3 = it }
                        m.write(pcm, n)
                        heard = time
                        val done = (time / 1e6 / song.seconds).toFloat().coerceIn(0f, 1f)
                        if (done > shown + 0.02f) { shown = done; progress(done) }
                        true
                    }
                }
                // (a file that stops in the middle is not a download)
                if (heard < song.seconds * 0.9e6 - 3e6) throw IOException("Only ${heard / 1_000_000} of ${song.seconds} seconds arrived")
                mp3!!.finish()
            }
            if (!part.renameTo(file)) throw IOException("Couldn't name the file $file")
            return file
        } finally {
            part.delete()
        }
    }

    private fun cover(song: Song): ByteArray? = try {
        Covers.read(URI(song.cover).toURL()).takeIf { it.size > 4 && (it[0] == 0xFF.toByte() || it[0] == 0x89.toByte()) }
    } catch (e: Exception) { null }
}
