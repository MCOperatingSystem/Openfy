// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class CopiesTest {
    @get:Rule val folder = TemporaryFolder()
    private fun played(title: String, artist: String, seconds: Int, plays: Double) = Played(Song("$title/$artist", title, artist, seconds, ""), plays.toLong())

    /** (what YouTube Music really said on January 2, 2027) */
    @Test fun `tells a copy from the real song`() {
        val spectre = listOf(played("The Spectre", "Alan Walker", 194, 1.9e9), played("The Spectre", "Ray-X", 193, 2.4e6), played("The Spectre", "Metrixx", 192, 53e3), played("The Spectre", "Jackson C. Frank", 123, 46e3))
        val alone = listOf(played("Alone", "Marshmello", 274, 2.7e9), played("Alone", "Heart", 219, 667e6), played("Alone", "Alan Walker", 162, 2.2e9), played("Alone", "Rod Wave", 192, 106e6))
        val silence = listOf(played("The Sound of Silence", "Disturbed", 249, 1.6e9), played("The Sound of Silence", "Simon & Garfunkel", 185, 111e6), played("The Sound Of Silence", "Sonara", 250, 17e3), played("The Sound Of Silence", "Christopher Phillips", 207, 1e6))
        val love = listOf(played("I Will Always Love You", "Whitney Houston", 264, 2.6e9), played("I Will Always Love You", "Dolly Parton", 177, 33e6))
        val hallelujah = listOf(played("Hallelujah", "Jeff Buckley", 414, 252e6), played("Hallelujah", "Pentatonix", 269, 996e6), played("Hallelujah", "Leonard Cohen", 278, 47e6))
        for ((all, copies) in listOf(spectre to listOf("Ray-X", "Metrixx"), alone to emptyList(), silence to listOf("Sonara", "Christopher Phillips"), love to emptyList(), hallelujah to emptyList()))
            for (p in all) assertEquals("${p.song}", if (p.song.artist in copies) all[0].song else null, realOne(p.song, all))
        // (not in the list: nobody plays it)
        assertEquals("Alan Walker", realOne(Song("", "The Spectre (Lyrics)", "Some channel", 196, "", "House"), spectre)?.artist)
        assertEquals("House", realOne(Song("", "The Spectre", "Some channel", 196, "", "House"), spectre)?.genre)
        assertEquals(null, realOne(Song("", "The Spectre", "Some band", 300, ""), spectre))
        assertEquals(null, realOne(Song("", "Another one", "Some band", 194, ""), spectre))
        assertEquals(null, realOne(Song("", "The Spectre", "Alan Walker, Somebody", 300, ""), spectre))
        assertTrue(sameArtist("K-391 & Alan Walker", "Alan Walker") && !sameArtist("Alan Walker", "Ray-X") && !sameArtist("X", "Ray-X"))
        assertTrue(Song("", "The Spectre", "SuperFitness Workout", 200, "").version && Song("", "The Spectre (Workout Mix 132 bpm)", "x", 200, "").version && Song("", "The Spectre (made popular by Alan Walker) [backing version]", "Party Tyme", 188, "").version)
    }

    /** Half of everything is a copy by nobody; the real ones are found by their title. */
    private class Shop(val world: World) : Source by world {
        private fun List<Song>.copied() = mapIndexed { i, s -> if (i % 2 == 0) s.copy(id = "copy-${s.id}", artist = "Ray-X") else s }
        override fun genre(genre: Genre) = world.genre(genre).copied()
        override fun similar(song: Song) = listOf(song.copy(id = "copy-${song.id}", artist = "Ray-X"), song.copy(id = "live-${song.id}", title = song.title + " (Live)")) + world.similar(song).copied()
        override fun versions(title: String) = world.songs.filter { it.title == title }.flatMap { listOf(Played(it, 1_900_000_000), Played(it.copy(id = "copy-${it.id}", artist = "Ray-X"), 2_400_000)) }
    }
    private val ear = { w: World -> Ear { w.listen(it.copy(id = it.id.removePrefix("copy-").removePrefix("live-"))) } }

    @Test fun `the real song plays, and never the one it goes well with`() {
        for (seed in 1L..4L) {
            val world = World(seed)
            val lib = Library(File(folder.root, "$seed.json"))
            val loved = world.songs.filter { world.genreOf(it) == "House" }.take(4)
            for (s in loved) { lib.happened(s, What.RATED, 9.0); lib.heard(s, world.listen(s)) }
            val dj = Dj(lib, Shop(world), ear(world), Random(seed))
            val queue = ArrayList<Song>()
            repeat(20) { queue += dj.pick(1, queue).single().also { p -> assertTrue("$p", loved.none { p.why == "Goes well with ${it.title}" && p.song.title.startsWith(it.title) && p.song.title.removePrefix(it.title).let { r -> r.isEmpty() || r[0] == ' ' } }) }.song }
            assertEquals(emptyList<Song>(), queue.filter { it.artist == "Ray-X" })
            assertEquals(20, queue.map { it.key }.distinct().size)
            val list = Dj(lib, Shop(world), ear(world), Random(seed)).playlist(15)
            assertTrue("$list", list.size == 15 && list.none { it.artist == "Ray-X" })
            val quiz = Quiz(Library(File(folder.root, "quiz$seed.json")), Shop(world), ear(world), Random(seed))
            repeat(15) { assertTrue(quiz.next().also { quiz.rate(it, 8) }.artist != "Ray-X") }
        }
    }

    @Test fun `a copy plays for who asks for it, or when YouTube doesn't answer`() {
        val world = World(7)
        val shop = Shop(world)
        val lib = Library(File(folder.root, "asked.json"))
        val wishes = Wishes(lib)
        val source = object : Source by shop { override fun byCreator(name: String) = if (name == "Ray-X") world.songs.take(20).map { it.copy(id = "copy-${it.id}", artist = "Ray-X") } else shop.byCreator(name) }
        wishes.say("more Ray-X")
        assertEquals("Ray-X", Dj(lib, source, ear(world), Random(7), wishes = wishes).pick(1).single().song.artist)
        val silent = object : Source by shop { override fun versions(title: String): List<Played> = throw java.io.IOException("no") }
        val slow = object : Source by shop { override fun versions(title: String): List<Played> { Thread.sleep(60_000); return emptyList() } }
        val start = System.nanoTime()
        Dj(Library(File(folder.root, "slow.json")), slow, ear(world), Random(7)).also { it.hurry = true }.pick(1)
        assertTrue((System.nanoTime() - start) / 1e9 < 8)
        assertEquals(5, Dj(Library(File(folder.root, "silent.json")), silent, ear(world), Random(7)).pick(5).size)
    }
}
