// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class NeverTest {
    @get:Rule val folder = TemporaryFolder()
    private fun library(name: String = "library") = Library(File(folder.root, "$name.json"))

    @Test fun `understands what somebody hates`() {
        val song = Song("x", "Faded", "Alan Walker", 200, "")
        for ((text, meant) in listOf(
            "never rap" to "never hip hop", "I hate rap" to "never hip hop", "i don't like rap" to "never hip hop", "I dont like rap music" to "never hip hop",
            "no rap ever" to "never hip hop", "never play rap or metal" to "never hip hop|never heavy metal", "I hate rap, metal, country" to "never hip hop|never heavy metal|never country",
            "never rap, happy songs" to "never hip hop|happy", "I like jazz but hate rap" to "never hip hop|more jazz", "never Drake, more walker" to "never Drake|more walker",
            "I can't stand sad songs" to "never sad", "never again country" to "never country", "I don't want rap" to "less hip hop", "never remixes" to "never remixes",
        )) library(text.filter { it.isLetter() }).let { lib -> Wishes(lib).say(text, song); assertEquals(text, meant.split("|").toSet(), Wishes(lib).shown().map { it.words }.toSet() + Wishes(lib).also { it.say(text, song) }.shown().map { it.words }) }
    }

    @Test fun `it stays until they take it back`() {
        val lib = library()
        lib.chooseKinds(listOf("Hip hop", "Jazz"))
        val wishes = Wishes(lib)
        wishes.say("never rap")
        assertEquals(listOf("Jazz"), lib.kinds())
        repeat(30) { wishes.played() }
        assertEquals(listOf("hip hop"), library().never())
        // each mood has its own DJ
        assertTrue(lib.never(lib.newMood("Party").id).isEmpty())
        wishes.forget(wishes.shown().single())
        assertTrue(library().never().isEmpty())
        wishes.say("I hate rap")
        wishes.say("more rap")
        assertTrue(lib.never().isEmpty() && wishes.shown().single().words == "more hip hop")
        wishes.say("never rap")
        assertEquals(listOf("never hip hop"), wishes.shown().map { it.words })
        lib.chooseKinds(listOf("Hip hop"))
        assertTrue(lib.never().isEmpty())
    }

    /** Hears genres as clearly as in real songs. */
    private fun ear(world: World) = Ear { s -> world.listen(s).also { x -> Genres[world.genreOf(s)]?.sound?.let { x[Sounds.NAMES.indexOf(it)] = 0.75f } } }

    /** Neither the title nor YouTube say what a song is here: only listening does. */
    private fun rap(world: World, s: Song) = world.genreOf(s) in setOf("Hip hop", "Rock")

    @Test fun `the DJ never plays it`() {
        for (seed in 1L..4L) {
            val world = World(seed)
            val lib = library("dj$seed")
            Wishes(lib).say("never rap, rock and Jazz artist 3")
            // (what's like a song they love is often rap)
            val source = object : Source by world { override fun similar(song: Song) = (world.songs.filter { rap(world, it) }.shuffled(Random(seed)).take(20) + world.similar(song)) }
            val dj = Dj(lib, source, ear(world), Random(seed))
            val played = (1..60).map { dj.pick(1).single().song.also { s -> lib.happened(s, if (it % 3 == 0) What.LIKED else What.FINISHED) } } + dj.playlist(25)
            assertTrue(played.filter { rap(world, it) || it.artist == "Jazz artist 3" }.joinToString { it.title }, played.none { rap(world, it) || it.artist == "Jazz artist 3" })
        }
    }

    @Test fun `find my taste doesn't ask about it`() {
        for (seed in 1L..4L) {
            val world = World(seed)
            val lib = library("quiz$seed")
            lib.chooseNever(listOf("Hip hop", "Rock"))
            val quiz = Quiz(lib, world, ear(world), Random(seed))
            val asked = (1..60).map { quiz.next().also { s -> quiz.rate(s, if (world.genreOf(s) in setOf("Pop", "Jazz")) 9 else 3) } }
            assertTrue(asked.filter { rap(world, it) }.joinToString { it.title }, asked.none { rap(world, it) })
        }
    }

    @Test fun `a playlist of theirs that's full of it still goes on, and a song they love stays`() {
        val world = World(3)
        val lib = library()
        val list = lib.newPlaylist("Rap", world.songs.filter { world.genreOf(it) == "Hip hop" }.take(8))
        lib.chooseNever(listOf("Hip hop"))
        val dj = Dj(lib, world, ear(world), Random(3))
        assertTrue((1..5).count { world.genreOf(dj.pick(1, emptyList(), lib.playlist(list.id)).single().song.also { s -> lib.add(list.id, s, byDj = true) }) == "Hip hop" } >= 3)
    }

    @Test fun `both devices know it, also with an older Openfy between`() {
        val (phone, pc) = library("phone") to library("pc")
        fun give(from: Library, to: Library, old: Boolean = false) {
            val all = from.toShare()
            if (old) all.getJSONArray("moods").let { m -> for (i in 0 until m.length()) { m.getJSONObject(i).remove("never"); m.getJSONObject(i).remove("refused") } }
            to.merge(all, from.soundsFor(to.toShare()), first = false)
        }
        phone.chooseNever(listOf("Hip hop", "sad"))
        give(phone, pc)
        assertEquals(listOf("hip hop", "sad"), pc.never())
        assertEquals(phone.fingerprint(), pc.fingerprint())
        pc.chooseNever(listOf("sad"))
        give(pc, phone)
        assertEquals(listOf("sad"), phone.never())
        pc.chooseKinds(listOf("Jazz"))
        give(pc, phone, old = true)
        assertEquals(listOf("sad"), phone.never())
        assertEquals(listOf("Jazz"), phone.kinds())
    }

    @Test fun `songs they name are heard and lead to more like them`() {
        val share = (1L..6L).map { seed ->
            val world = World(seed)
            val lib = library("love$seed")
            val love = world.songs.filter { world.genreOf(it) == "Trance" }.take(4)
            love.forEach { lib.happened(it, What.LIKED) }
            val dj = Dj(lib, world, ear(world), Random(seed))
            val songs = (1..12).map { dj.pick(1).single().song.also { s -> lib.happened(s, What.FINISHED) } }
            assertTrue(love.all { lib.sound(it.id) != null })
            val asked = Quiz(lib, world, ear(world), Random(seed)).let { q -> (1..12).map { q.next().also { s -> q.rate(s, 5) } } }
            assertTrue(asked.none { it.key in love.map(Song::key) } && asked.count { world.genreOf(it) == "Trance" } >= 3)
            songs.count { world.genreOf(it) == "Trance" } / 12.0
        }.average()
        println("like the songs they love: $share")
        assertTrue(share > 0.3)
    }
}
