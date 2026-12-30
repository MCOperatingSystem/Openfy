// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class WishTest {
    @get:Rule val folder = TemporaryFolder()
    private fun library(name: String = "library") = Library(File(folder.root, "$name.json"))
    private val song = Song("x", "Faded", "Alan Walker", 200, "")

    @Test fun `understands what people type`() {
        val lib = library()
        lib.happened(Song("a", "Radioactive", "Imagine Dragons", 200, ""), What.RATED, 9.0)
        for ((text, meant) in listOf(
            "more jazz" to "more jazz",
            "more jazz, less jazz" to "less jazz",
            "more jazz less rap more walker less indila" to "more jazz|less hip hop|more walker|less indila",
            "Pick songs that are happy." to "happy",
            "happy" to "happy",
            "something happy but not pop" to "happy|less pop",
            "no more rap" to "less hip hop",
            "less rap and metal, happier songs" to "less hip hop|less heavy metal|happy",
            "I don't want sad songs" to "not sad",
            "a bit more film music please" to "more film music",
            "more drum and bass and R&B" to "more drum and bass|more R&B",
            "More Imagine Dragons and Indila" to "more Imagine Dragons|more Indila",
            "more Florence and the Machine" to "more Florence and the Machine",
            "play some calm piano" to "calm|more piano",
            "without singing" to "less singing",
            "instrumental" to "instrumental",
            "more like this" to "more like Faded",
            "less of this" to "less like Faded",
            "Alan Walker" to "more Alan Walker",
            "sea shanties" to "more sea shanties",
            "more Black Eyed Peas" to "more Black Eyed Peas",
            "game music" to "more game music",
            "Pop Evil" to "more Pop Evil",
            "please play something" to "", "" to "", ", ," to "",
        )) assertEquals(text, meant, Wishes(lib).say(text, song).joinToString("|") { it.words })
    }

    @Test fun `a wish fades, and a new one about the same replaces it`() {
        val wishes = Wishes(library())
        wishes.say("more jazz, happy")
        repeat(3) { wishes.played() }
        assertTrue(wishes.all.all { it.strength in 0.4..0.6 })
        wishes.say("less jazz")
        assertEquals(listOf("happy", "less jazz"), wishes.all.map { it.words })
        assertEquals(1.0, wishes.all.last().strength, 0.0)
        wishes.forget(wishes.all.first())
        assertEquals(1, wishes.all.size)
        repeat(12) { wishes.played() }
        assertTrue(wishes.all.isEmpty())
    }

    /** What plays, one song after the other, after somebody who likes a few genres wished for something. */
    private fun plays(seed: Long, wish: String, count: Int, ear: (World) -> Ear = { it }): Pair<World, List<Pick>> {
        val world = World(seed)
        val lib = library("$wish$seed")
        for (g in listOf("Rock", "Blues", "Pop", "Techno")) world.songs.filter { world.genreOf(it) == g }.take(5).forEach { lib.happened(it, What.RATED, 9.0); lib.heard(it, ear(world).listen(it)!!) }
        for (g in listOf("Reggae", "Funk", "Jazz")) world.songs.filter { world.genreOf(it) == g }.take(2).forEach { lib.happened(it, What.RATED, 4.0); lib.heard(it, ear(world).listen(it)!!) }
        val wishes = Wishes(lib)
        val dj = Dj(lib, world, ear(world), Random(seed), wishes = wishes)
        wishes.say(wish)
        val queue = ArrayList<Song>()
        return world to (1..count).map { dj.pick(1, queue).single().also { queue += it.song; lib.happened(it.song, What.FINISHED); wishes.played() } }
    }
    private fun share(wish: String, from: Int, to: Int, fits: (World, Song) -> Boolean) =
        (1L..6L).map { plays(it, wish, to).let { (w, p) -> p.drop(from).count { fits(w, it.song) } / (to - from).toDouble() } }.average()

    @Test fun `more of a genre comes at once, and passes`() {
        val jazz = { w: World, s: Song -> w.genreOf(s) == "Jazz" }
        val (first, later, never) = Triple(share("more jazz", 0, 4, jazz), share("more jazz", 14, 30, jazz), share("", 0, 20, jazz))
        println("jazz: $first at first, $later later, $never without the wish")
        assertTrue(first > 0.8 && later < 0.3)
        assertTrue(plays(1, "more jazz", 1).second.single().why == "You wished: more jazz")
    }

    @Test fun `less of what they like`() {
        val rock = { w: World, s: Song -> w.genreOf(s) == "Rock" }
        val (with, without) = share("less rock", 0, 4, rock) to share("", 0, 12, rock)
        println("rock: $with with the wish, $without without")
        assertTrue(with < 0.05 && without > 0.05)
    }

    @Test fun `more and less of somebody`() {
        val she = { _: World, s: Song -> s.artist == "Jazz artist 3" }
        assertTrue(share("more jazz artist 3", 0, 3, she) > 0.8)
        val (_, picks) = plays(2, "less Rock artist 3", 12)
        assertTrue(picks.take(5).none { it.song.artist == "Rock artist 3" })
    }

    @Test fun `happy songs are the ones that sound happy`() {
        val i = Sounds.NAMES.indexOf("Happy music")
        // every fourth song sounds happy, whatever its genre
        fun happy(s: Song) = s.id.substringAfterLast("-").toInt() % 4 == 0
        val ear = { w: World -> Ear { s -> w.listen(s).also { it[i] = if (happy(s)) 0.5f else 0.2f } } }
        val with = (1L..6L).map { plays(it, "pick songs that are happy", 5, ear).second.count { happy(it.song) } / 5.0 }.average()
        val without = (1L..6L).map { plays(it, "", 5, ear).second.count { happy(it.song) } / 5.0 }.average()
        println("happy: $with with the wish, $without without")
        assertTrue(with > 0.6 && with > without + 0.25)
    }

    /** A YouTube that knows some songs by name. */
    private class Named(val world: World, vararg val named: Pair<String, List<Song>>) : Source by world {
        override fun search(words: String) = named.firstOrNull { it.first.equals(words, ignoreCase = true) }?.second.orEmpty()
    }
    private fun song(title: String, artist: String, seconds: Int = 200) = Song("$title/$artist", title, artist, seconds, "")

    @Test fun `what is asked for by name is YouTube's first song for it`() {
        val drive = song("Test Drive (From How To Train Your Dragon)", "John Powell")
        val rick = song("Never Gonna Give You Up", "Rick Astley")
        val moon = song("Shut Up and Dance", "WALK THE MOON")
        val walker = song("Faded", "Alan Walker")
        val remix = song("Radioactive (Remix)", "Somebody")
        val real = song("Radioactive", "Imagine Dragons")
        for (seed in 1L..5L) {
            val world = World(seed)
            val source = Named(world, "how to train your dragon" to listOf(song("Dragon (Epic Remix)", "Somebody"), drive, song("How to Train Your Dragon Theme", "Samuel Kim")),
                "never gonna give you up" to listOf(rick), "shut up and dance" to listOf(moon), "alan walker" to listOf(walker), "radioactive" to listOf(remix, real), "radioactive remix" to listOf(remix, real))
            fun ask(text: String, playing: List<Song> = listOf(world.songs[0])): Triple<Library, Wishes, Dj> {
                val lib = library("$text$seed")
                val wishes = Wishes(lib)
                lib.chooseNever(listOf("country"))
                wishes.say(text, playing.lastOrNull())
                return Triple(lib, wishes, Dj(lib, source, world, Random(seed), wishes = wishes))
            }
            for ((text, right) in listOf("how to train your dragon" to drive, "Play how to train your dragon, please!" to drive, "Never gonna give you up" to rick, "play shut up and dance" to moon,
                "never gonna give you up by Rick Astley" to null, "radioactive" to real, "radioactive remix" to remix)) {
                val (lib, wishes, dj) = ask(text)
                val pick = dj.pick(1, listOf(world.songs[0])).single()
                if (right != null) assertEquals(text, right to true, pick.song to pick.why.startsWith("You asked for "))
                if (right == rick) { assertEquals(listOf("country"), lib.never()); assertEquals(listOf("Never Gonna Give You Up"), wishes.all.map { it.words }) }
                if (right != drive) continue
                // it stays the answer until it plays, and then it's over
                assertEquals(right, dj.pick(1, listOf(world.songs[0])).single().song)
                wishes.played()
                assertEquals(1, wishes.all.size)
                val next = dj.pick(1, listOf(world.songs[0], right)).single()
                assertTrue(next.why, next.song != right && !next.why.startsWith("You "))
                assertTrue(wishes.all.isEmpty())
            }
            // more of it is something else
            val (_, more, dj) = ask("more how to train your dragon")
            assertEquals(drive, dj.pick(1, listOf(world.songs[0])).single().song)
            more.played()
            dj.pick(1, listOf(world.songs[0], drive))
            assertEquals(listOf("more how to train your dragon"), more.all.map { it.words })
            // somebody's name isn't one song, and a genre isn't either
            for (text in listOf("Alan Walker", "more jazz", "never rap", "less radioactive", "happy")) assertTrue(text, !ask(text).third.pick(1).single().why.startsWith("You asked"))
        }
    }

    @Test fun `remixes and covers only for who wants them`() {
        for (t in listOf("Faded (Remix)", "Faded - Sped Up", "Faded slowed + reverb", "Faded (Piano Cover)", "Faded [Nightcore]", "Faded Remix", "Faded (8D Audio)", "Faded (Karaoke Version)", "Dragons (Official Trailer)")) assertTrue(t, song(t, "x").version)
        for (t in listOf("Faded", "Cover Me Up", "Faded (2022 Remaster)", "Undercover", "Discover", "Remix to Ignition", "Faded (Live)", "Tribute")) assertTrue(t, !song(t, "x").version)
        val world = World(3)
        val source = object : Source by world {
            private fun List<Song>.mixed() = mapIndexed { i, s -> if (i % 2 == 0) s.copy(title = s.title + " (Remix)") else s }
            override fun genre(genre: Genre) = world.genre(genre).mixed()
            override fun similar(song: Song) = world.similar(song).mixed()
        }
        fun remixes(name: String, wish: String): Int {
            val lib = library(name)
            val wishes = Wishes(lib)
            wishes.say(wish)
            return Dj(lib, source, world, Random(3), wishes = wishes).pick(12).count { it.song.version }
        }
        assertEquals(0, remixes("a", "more jazz"))
        assertTrue(remixes("b", "more remixes") > 0)
    }

    @Test fun `keeps away from what was just skipped`() {
        val again = (1L..12L).map { seed ->
            val world = World(seed)
            val lib = library("skip$seed")
            val dj = Dj(lib, world, world, Random(seed))
            var same = 0
            repeat(25) { val a = dj.pick(1).single().song; lib.happened(a, What.SKIPPED, 0.1); if (world.genreOf(dj.pick(1).single().song) == world.genreOf(a)) same++ }
            same / 25.0
        }.average()
        println("the same genre right after a skip: $again")
        assertTrue(again < 0.1)
    }
}
