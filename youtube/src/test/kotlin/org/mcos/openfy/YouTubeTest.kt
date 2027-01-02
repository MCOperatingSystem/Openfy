// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.net.HttpURLConnection
import java.net.URL

/** Asks the real YouTube. YouTube refuses the sound (not the search) to many data centres. */
class YouTubeTest {
    private val youtube = YouTube()

    @Test fun search() {
        val songs = youtube.search("daft punk one more time")
        println("search: " + songs.take(5))
        assertTrue(songs.any { "Daft Punk" in it.artist && "One More Time" in it.title && it.pickable })
    }

    @Test fun creators() {
        val names = youtube.creators("daft punk")
        println("creators: $names")
        assertTrue(names.first() == "Daft Punk")
        assertTrue(youtube.byCreator("Daft Punk").count { it.pickable } >= 5)
    }

    @Test fun genres() {
        val bad = Genres.ALL.filter { g ->
            val songs = youtube.genre(g)
            println("${g.name}: ${songs.size} songs, ${songs.count { it.pickable }} pickable, " + songs.take(if (g.label == g.name) 3 else 12).map { "${it.artist}: ${it.title}" })
            songs.count { it.pickable } < 5
        }
        assertTrue("$bad", bad.isEmpty())
    }

    @Test fun similar() {
        val songs = youtube.similar(youtube.search("daft punk one more time").first())
        println("similar: " + songs.map { "${it.artist}: ${it.title}" })
        assertTrue(songs.count { it.pickable } >= 10)
    }

    /** What the DJ plays for "how to train your dragon": music from it, and not its trailer. */
    @Test fun `a film by its name`() {
        val songs = youtube.search("how to train your dragon")
        println("film: " + songs.take(5).map { "${it.artist}: ${it.title}" })
        assertTrue(songs.first { it.pickable && !it.version }.let { "$it" }, songs.take(5).any { "Powell" in it.artist })
    }

    @Test fun `how often songs were played`() {
        val all = youtube.versions("The Spectre")
        println("versions: " + all.take(5).map { "${it.song.artist}: ${it.song.title} ${it.song.seconds} s, ${it.plays}" })
        assertTrue(all.first { it.song.artist == "Alan Walker" }.plays > 1_000_000_000)
        assertTrue(Steady(youtube).original(Song("", "The Spectre", "Ray-X", 193, ""))?.artist == "Alan Walker")
    }

    @Test fun sound() {
        val song = youtube.search("daft punk one more time").first()
        val address = try {
            youtube.audio(song.id)
        } catch (e: SignInConfirmNotBotException) {
            println("sound: NOT TESTED, YouTube refuses this data centre: ${e.message}")
            assumeNoException(e)
            return
        }
        val c = URL(address).openConnection() as HttpURLConnection
        c.setRequestProperty("Range", "bytes=0-99999")
        println("sound: ${c.responseCode} ${c.contentType} ${c.inputStream.readBytes().size}")
        assertTrue(c.responseCode == 206)
    }
}
