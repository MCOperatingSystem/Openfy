// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

/** A pretend YouTube where every genre has its own sound (with some of a neighbour's). */
class World(seed: Long = 1) : Source, Ear {
    private val random = Random(seed)
    val songs = Genres.ALL.flatMap { g ->
        (1..60).map { n -> Song("${g.name}-$n", "${g.name} song $n", "${g.name} artist ${n % 12}", 200, "", null) }
    }
    var broken = false
    var listened = 0
    fun genreOf(s: Song) = s.id.substringBeforeLast("-")
    val typed = (1..30).map { n -> Song("Sea shanties-$n", "Sea shanties song $n", "Sea shanties artist $n", 200, "", null) }
    private fun of(genre: String) = (if (genre == "Sea shanties") typed else songs).filter { genreOf(it) == genre }.shuffled(random).take(25)
    private fun check() { if (broken) throw java.io.IOException("offline") }

    override fun search(words: String): List<Song> = songs.filter { words in it.title }
    override fun creators(words: String): List<String> = songs.map { it.artist }.distinct().filter { words in it }
    override fun byCreator(name: String): List<Song> { check(); return songs.filter { it.artist.equals(name, ignoreCase = true) } }
    override fun similar(song: Song): List<Song> { check(); return of(genreOf(song)).take(18) + songs.shuffled(random).take(7) }
    override fun genre(genre: Genre): List<Song> { check(); return of(genre.name).ifEmpty { songs.shuffled(random).take(25) } }
    override fun audio(id: String) = ""
    override fun listen(song: Song): FloatArray {
        listened++
        val g = Genres.ALL.indexOfFirst { it.name == genreOf(song) }
        val r = Random(g * 31L)
        val r2 = Random(song.id.hashCode().toLong())
        return FloatArray(Sounds.SIZE) { i ->
            val own = if (Sounds.NAMES[i] == Genres.ALL.getOrNull(g)?.sound) 0.6 else if (r.nextDouble() < 0.1) 0.4 else 0.05
            (own + r2.nextGaussian() * 0.05).toFloat().coerceIn(0f, 1f)
        }
    }
}

class DjTest {
    @get:Rule val folder = TemporaryFolder()
    private var clock = 0L
    private fun library(file: File = File(folder.root, "library.json")) = Library(file) { ++clock }

    @Test fun `the listening AI's names are where YAMNet has them`() {
        assertEquals(9 + 145, Sounds.SIZE)
        assertEquals(Sounds.SIZE, Sounds.NAMES.size)
        assertEquals("Singing", Sounds.NAMES[0])
        assertEquals("Music", Sounds.NAMES[9])
        assertEquals("Scary music", Sounds.NAMES.last())
        for (g in Genres.ALL) g.sound?.let { assertTrue(it, it in Sounds.NAMES) }
        val scores = FloatArray(Sounds.CLASSES).also { it[276] = 1f }
        assertEquals(1f, Sounds.of(listOf(scores)).last(), 0.01f)
        assertEquals(0f, Sounds.of(listOf(scores)).first(), 0.01f)
    }

    /** Somebody who skips everything but their genres, and never presses anything else. */
    private fun shareOfTheirs(seed: Long, loves: Set<String>): Pair<Double, Double> {
        val world = World(seed)
        val lib = library(File(folder.root, "lib$seed.json"))
        val dj = Dj(lib, world, world, Random(seed))
        val hits = (1..80).map {
            val song = dj.pick(1).single().song
            val theirs = world.genreOf(song) in loves
            if (theirs) lib.happened(song, What.FINISHED) else lib.happened(song, What.SKIPPED, 0.1)
            if (theirs) 1.0 else 0.0
        }
        return hits.take(15).average() to hits.takeLast(30).average()
    }

    @Test fun `learns from nothing but skips`() {
        val results = (1L..5L).map { shareOfTheirs(it, setOf("Techno", "Jazz", "Reggae")) }
        println("share of songs they like, first 15 -> last 30: $results")
        val late = results.map { it.second }.average()
        assertTrue("late $late", late > 0.6)
        assertTrue(late > results.map { it.first }.average() + 0.2)
    }

    @Test fun `the quiz finds the music somebody likes`() {
        val good = (1L..5L).map { seed ->
            val world = World(seed)
            val lib = library(File(folder.root, "quiz$seed.json"))
            lib.chooseCreators(listOf("Blues artist 3"))
            val quiz = Quiz(lib, world, world, Random(seed))
            val loves = setOf("Blues", "Rock", "Classical")
            val asked = ArrayList<String>()
            while (quiz.rated < 15) {
                val s = quiz.next()
                asked += world.genreOf(s)
                quiz.rate(s, if (world.genreOf(s) in loves) 9 else 3)
                quiz.hear(s)
            }
            assertTrue("different genres: $asked", asked.toSet().size >= 10)
            // (a second song before a genre is loved or hated)
            assertTrue("twice: $asked", asked.groupingBy { it }.eachCount().values.count { it > 1 } >= 2)
            assertTrue("Blues" in asked)
            val list = Dj(lib, world, world, Random(seed)).playlist(25)
            assertEquals(25, list.map { it.key }.toSet().size)
            list.count { world.genreOf(it) in loves } / 25.0
        }
        println("share of the playlist they like: $good")
        assertTrue("$good", good.average() > 0.6)
    }

    @Test fun `the quiz asks about everything they named`() {
        for (seed in 1L..20L) {
            val world = World(seed)
            val lib = library(File(folder.root, "named$seed.json"))
            lib.chooseCreators(listOf("Pop artist 3", "Rock artist 4", "Pop artist 5"))
            lib.chooseKinds(listOf("Soundtrack", "Video games", "Sea shanties"))
            val quiz = Quiz(lib, world, world, Random(seed))
            var hiccup = true
            val asked = ArrayList<Song>()
            while (!quiz.enough) {
                // (the internet is gone for a moment: nothing of it is forgotten)
                if (asked.size == 2 && hiccup) { hiccup = false; world.broken = true; assertThrows(NoMusic::class.java) { quiz.next() }; world.broken = false }
                quiz.next().let { s -> asked += s; quiz.rate(s, if (world.genreOf(s) in setOf("Soundtrack", "Video games")) 9 else 3); quiz.hear(s) }
            }
            val genres = asked.map(world::genreOf)
            assertTrue("$genres", genres.containsAll(listOf("Soundtrack", "Video games", "Sea shanties")))
            assertTrue("$asked", asked.map { it.artist }.containsAll(lib.creators()))
            assertTrue(Dj(lib, world, world, Random(seed)).playlist(25).count { world.genreOf(it) in setOf("Soundtrack", "Video games") } > 5)
            // more of it later, but not of what they surely don't like after all
            val more = (1..60).map { quiz.next().also { s -> quiz.rate(s, if (world.genreOf(s) in setOf("Soundtrack", "Video games")) 9 else 3) } }
            assertTrue(more.count { world.genreOf(it) == "Video games" } >= 3)
            assertTrue((asked + more).count { world.genreOf(it) == "Sea shanties" } <= 3)
        }
    }

    @Test fun `kinds of music can be typed`() {
        for ((words, name) in listOf("film music" to "Soundtrack", " Movies" to "Soundtrack", "game  Music" to "Video games", "RnB" to "R&B", "k-pop" to "K-pop", "lofi" to "Lo-fi", "rap" to "Hip hop", "Sea shanties" to "Sea shanties"))
            assertEquals(name, Genres.typed(words))
        assertEquals("Sea shanties music", Genres.of("Sea shanties").words)
        assertEquals("anime songs", Genres.of("anime songs").words)
        assertEquals("film score", Genres.of("Soundtrack").words)
        val lib = library()
        lib.chooseKinds(listOf("Soundtrack", "Sea shanties", "Soundtrack"))
        assertEquals(listOf("Soundtrack", "Sea shanties"), library().kinds())
        lib.forgetTaste()
        assertTrue(library().kinds().isEmpty())
    }

    @Test fun `the quiz goes on for as long as they want`() {
        val world = World()
        val lib = library()
        lib.chooseCreators(listOf("Blues artist 3"))
        fun ask(quiz: Quiz, times: Int) = (1..times).map {
            assertEquals(it > 8, quiz.enough)
            quiz.next().also { s -> quiz.rate(s, if (world.genreOf(s) == "Blues") 9 else 3); quiz.hear(s) }
        }
        val asked = ask(Quiz(lib, world, world, Random(1)), 150)
        // another time, it doesn't start with the same songs again
        val all = asked + ask(Quiz(lib, world, world, Random(1)), 20)
        assertEquals(170, all.map { it.key }.toSet().size)
        val late = asked.drop(15).map(world::genreOf)
        println("asked later: ${late.toSet().size} genres, ${late.count { it == "Blues" }} of ${late.size} the one they love")
        assertTrue(late.toSet().size > 10 && late.count { it == "Blues" } > 15)
    }

    @Test fun `the quiz stops asking about what they surely don't like, and fine-tunes the rest`() {
        val world = World()
        val lib = library()
        val quiz = Quiz(lib, world, world, Random(7))
        // likes blues and pop, but only half of the pop artists, and gave the first country song a low rating by chance
        fun half(s: Song) = s.artist.last().digitToInt() % 2 == 0
        var country = 0
        val asked = (1..160).map {
            quiz.next().also { s ->
                val g = world.genreOf(s)
                quiz.rate(s, when {
                    g == "Blues" -> 9
                    g == "Pop" -> if (half(s)) 9 else 2
                    g == "Country" -> if (country++ == 0) 2 else 8
                    else -> 2
                })
                quiz.hear(s)
            }
        }
        for (g in Genres.ALL) {
            val mine = asked.filter { it.genre == g.name }
            if (g.name in setOf("Blues", "Pop", "Country")) assertTrue("${g.name}: ${mine.size}", mine.size > 3)
            // never asked again once it's sure, and every song was by somebody else
            else { assertTrue("${g.name}: ${mine.size}", mine.size in 1..3); assertEquals(mine.size, mine.map { it.artist }.toSet().size) }
        }
        assertTrue(asked.filter { it.genre != null }.groupingBy { it.genre }.eachCount().count { it.value == 3 } > 15)
        val late = asked.takeLast(40).count { world.genreOf(it) in setOf("Blues", "Pop", "Country") }
        println("of the last 40 songs of a long quiz, $late are of genres they like")
        // (by chance it would be 4; the pretend world is small, so by now most songs of these genres were asked)
        assertTrue("$late", late >= 16)
        // another time, it still knows
        val more = Quiz(lib, world, world, Random(8)).let { q -> (1..20).map { q.next().also { s -> q.rate(s, 5) } } }
        val sure = asked.filter { it.genre != null }.groupingBy { it.genre }.eachCount().filterValues { it == 3 }.keys - setOf("Blues", "Pop", "Country")
        assertTrue(more.none { it.genre in sure })
    }

    @Test fun `never plays what was skipped, or the same twice in a row`() {
        val world = World()
        val lib = library()
        val dj = Dj(lib, world, world, Random(4))
        val first = dj.pick(5).map { it.song }
        first.forEach { lib.happened(it, What.SKIPPED, 0.05) }
        val more = Dj(lib, world, world, Random(4)).pick(40).map { it.song }
        assertTrue(more.none { m -> first.any { it.key == m.key } })
        assertEquals(40, more.map { it.key }.toSet().size)
    }

    @Test fun `offline is said, not guessed`() {
        val world = World().also { it.broken = true }
        val e = assertThrows(NoMusic::class.java) { Dj(library(), world, world).pick(3) }
        assertTrue(e.cause is java.io.IOException)
        assertThrows(NoMusic::class.java) { Quiz(library(), world, world).next() }
    }

    @Test fun `a song that can't be listened to is no problem`() {
        val world = World()
        assertEquals(10, Dj(library(), world, { null }, Random(1)).pick(10).size)
        assertEquals(10, Dj(library(), world, { throw java.io.IOException() }, Random(1)).pick(10).size)
    }

    @Test fun `a slow phone still gets its playlist in time`() {
        val world = World()
        val lib = library()
        val start = System.nanoTime()
        val list = Dj(lib, world, { Thread.sleep(400); world.listen(it) }, Random(1), patience = 1_000).playlist(25)
        assertTrue((System.nanoTime() - start) / 1e9 < 4)
        assertEquals(25, list.map { it.key }.toSet().size)
        val heard = list.count { lib.sound(it.id) != null }
        assertTrue("$heard", heard in 1..12)
    }

    @Test fun `on mobile data it doesn't listen ahead, and does again on Wi-Fi`() {
        val world = World()
        var wifi = false
        val ear = object : Ear {
            override fun listen(song: Song): FloatArray { assertTrue(wifi); return world.listen(song) }
            override val ahead get() = wifi
        }
        val lib = library()
        val dj = Dj(lib, world, ear, Random(1))
        assertEquals(25, dj.playlist(25).size)
        assertEquals(5, dj.pick(5).size)
        wifi = true
        assertTrue(dj.pick(5).all { lib.sound(it.song.id) != null })
    }

    @Test fun `finished is neutral, skipped is bad, sooner is worse`() {
        val lib = library()
        val (a, b, c, d) = World().songs
        lib.happened(a, What.FINISHED)
        lib.happened(b, What.SKIPPED, 0.05)
        lib.happened(c, What.SKIPPED, 0.8)
        lib.happened(d, What.RATED, 10.0)
        val o = lib.opinions().associate { it.song.id to it.liked }
        assertEquals(0.0, o[a.id]!!, 1e-9)
        assertTrue(o[b.id]!! < o[c.id]!! && o[c.id]!! < 0)
        assertEquals(1.0, o[d.id]!!, 1e-9)
    }

    @Test fun `a song can be rated again at any time, and the last rating says it`() {
        val lib = library()
        val (a, b) = World().songs
        val list = lib.newPlaylist("Made for you", listOf(a, b), byDj = true)
        lib.happened(a, What.SKIPPED, 0.1)
        assertNull(lib.rating(a.id))
        lib.happened(a, What.RATED, 9.0)
        fun liked(id: String) = lib.opinions().single { it.song.id == id }.liked
        // the skip before it doesn't count any more, one after it does
        assertEquals(3.5 / 4.5, liked(a.id), 1e-9)
        lib.happened(a, What.SKIPPED, 0.1)
        assertTrue(liked(a.id) < 0.5)
        // a bad rating is stronger than having put it in a playlist before
        lib.add(list.id, b)
        assertTrue(liked(b.id) > 0.5)
        Thread.sleep(3)
        lib.happened(b, What.RATED, 2.0)
        assertTrue(liked(b.id) < -0.5)
        lib.happened(b, What.RATED, 7.0)
        assertEquals(7, library().rating(b.id))
        // every mood has ratings of its own
        lib.chooseMood(lib.newMood("Party").id)
        assertNull(lib.rating(b.id))
    }

    @Test fun `a song put in a playlist is liked, one the DJ put there isn't`() {
        val lib = library()
        val (a, b, c, d) = World().songs
        val list = lib.newPlaylist("Mine", listOf(a))
        lib.add(list.id, b)
        lib.add(list.id, c, byDj = true)
        fun liked() = lib.opinions().associate { it.song.id to it.liked }
        assertEquals(setOf(a.id, b.id), liked().filterValues { it > 0.5 }.keys)
        assertEquals(2, liked().size)
        // played to the end in the playlist: no more and no less than neutral for the DJ's song
        lib.happened(c, What.FINISHED)
        assertEquals(0.0, liked()[c.id]!!, 1e-9)
        // the person adds the DJ's song too
        lib.add(list.id, c)
        assertTrue(liked()[c.id]!! > 0.5)
        // a skip is a dislike there too, and taking a song out takes the opinion with it
        lib.happened(b, What.SKIPPED, 0.9)
        assertTrue(liked()[b.id]!! < 0)
        assertTrue(library().opinions().single { it.song.id == b.id }.liked < 0)
        lib.remove(list.id, a.id)
        assertNull(liked()[a.id])
        // the DJ takes back only its own
        lib.add(list.id, d, byDj = true)
        lib.takeBack(list.id, listOf(c.id, d.id))
        assertEquals(listOf(b.id, c.id), library().playlist(list.id)!!.songs)
        val made = lib.newPlaylist("Made for you", listOf(d), byDj = true)
        assertEquals(setOf(d.id), library().playlist(made.id)!!.byDj)
        assertNull(liked()[d.id])
    }

    @Test fun `playing to the end never makes a genre liked`() {
        val world = World()
        val lib = library()
        val dj = Dj(lib, world, world, Random(2))
        repeat(60) { lib.happened(dj.pick(1).single().song, What.FINISHED) }
        assertTrue(lib.opinions().all { it.liked == 0.0 })
        assertTrue(lib.taste().words(true).isEmpty())
        assertTrue(dj.pick(20).none { it.why.startsWith("Goes well") || it.why.startsWith("You like") || it.why == "One you know" })
    }

    @Test fun `a playlist goes on with songs that fit it`() {
        val shares = (1L..8L).map { seed ->
            val world = World(seed)
            val lib = library(File(folder.root, "fit$seed.json"))
            // somebody who mostly likes techno plays their jazz playlist
            world.songs.filter { world.genreOf(it) == "Techno" }.take(10).forEach { lib.heard(it, world.listen(it)); lib.happened(it, What.LIKED) }
            val list = lib.newPlaylist("Evening", world.songs.filter { world.genreOf(it) == "Jazz" }.take(6))
            val dj = Dj(lib, world, world, Random(seed))
            val start = lib.playlist(list.id)!!.songs
            repeat(30) {
                val song = dj.pick(1, emptyList(), lib.playlist(list.id)).single().song
                lib.add(list.id, song, byDj = true)
            }
            val new = lib.songs(lib.playlist(list.id)!!.songs - start.toSet())
            assertEquals(30, new.map { it.key }.toSet().size)
            new.count { world.genreOf(it) == "Jazz" } / 30.0
        }
        println("share of songs that fit the playlist: $shares")
        assertTrue("$shares", shares.average() > 0.8)
    }

    @Test fun `a downloaded playlist has exactly the files of its songs`() {
        val lib = library()
        val (a, b, c, d) = World().songs
        lib.downloaded(a, "a.mp3")  // by the person
        val one = lib.newPlaylist("One", listOf(a, b, c)).id
        val two = lib.newPlaylist("Two", listOf(c)).id
        assertTrue(lib.missing().isEmpty())
        lib.downloadList(one, true)
        lib.downloadList(two, true)
        assertEquals(listOf(b, c), lib.missing())
        for (s in lib.missing()) lib.downloaded(s, "${s.id}.mp3", forList = true)
        lib.add(one, d)
        assertEquals(listOf(d), library().missing())
        // taken out: only what nothing else needs goes
        for (s in listOf(a, b, c)) lib.remove(one, s.id)
        assertEquals(listOf(b), library().leftover())
        lib.downloaded(b, null)
        lib.deletePlaylist(two)
        assertEquals(listOf(c), lib.leftover())
        lib.downloaded(c, null)
        // switched off, with and without its files
        lib.downloaded(d, "d.mp3", forList = true)
        lib.downloadList(one, false)
        assertEquals(listOf(d), lib.leftover())
        lib.downloadList(one, true)
        lib.downloadList(one, false, keepFiles = true)
        assertTrue(lib.leftover().isEmpty() && lib.missing().isEmpty())
        assertEquals(setOf(a.id, d.id), library().downloads().keys)
        // the liked songs too
        lib.happened(b, What.LIKED)
        lib.downloadList(Library.LIKED, true)
        assertEquals(listOf(b), library().missing())
        lib.downloaded(b, "b.mp3", forList = true)
        lib.happened(b, What.UNLIKED)
        assertEquals(listOf(b), lib.leftover())
    }

    @Test fun `every mood has a DJ of its own`() {
        val world = World()
        val lib = library()
        fun teach(loves: String) {
            val quiz = Quiz(lib, world, world, Random(3))
            repeat(40) { quiz.next().let { s -> quiz.rate(s, if (world.genreOf(s) == loves) 10 else 3); quiz.hear(s) } }
        }
        fun share(genre: String) = Dj(lib, world, world, Random(5)).playlist(25).count { world.genreOf(it) == genre }
        teach("Jazz")
        val before = lib.opinions().map { it.song.id to it.liked.toFloat() }
        val mine = lib.newPlaylist("Mine", listOf(world.songs[0]))
        // a new mood knows nothing, whatever its name
        val sad = lib.newMood("Jazz")
        lib.chooseMood(sad.id)
        assertTrue(lib.opinions().isEmpty() && lib.creators().isEmpty())
        teach("Techno")
        lib.add(mine.id, world.songs[1])
        lib.happened(world.songs[2], What.LIKED)
        val techno = share("Techno")
        assertTrue("$techno", techno > 8 && share("Jazz") <= 3)
        // and the first one learned nothing from it
        lib.chooseMood(0)
        assertEquals(before + (world.songs[0].id to 0.8f), lib.opinions().map { it.song.id to it.liked.toFloat() }.sortedBy { it.first == world.songs[0].id })
        assertTrue(share("Jazz") > 8 && share("Techno") <= 3)
        // hearts and playlists are for all moods
        assertTrue(lib.isLiked(world.songs[2].id))
        val again = library()
        assertEquals(listOf("Main", "Jazz"), again.moods().map { it.name })
        assertEquals(lib.opinions(sad.id).size, again.opinions(sad.id).size)
        // deleted: its DJ is gone, and the next new one doesn't get its hearts
        again.chooseMood(sad.id)
        again.deleteMood(sad.id)
        again.deleteMood(0)
        assertEquals(0L, again.mood)
        assertTrue(again.isLiked(world.songs[2].id))
        assertTrue(again.opinions(again.newMood("Jazz").id).isEmpty())
        assertEquals(1, again.moods().count { it.id == 0L })
    }

    @Test fun `remembers everything`() {
        val file = File(folder.root, "library.json")
        val world = World()
        val lib = library(file)
        val (a, b, c) = world.songs
        lib.happened(a.copy(genre = "Pop"), What.LIKED)
        lib.happened(b, What.LIKED)
        lib.happened(b, What.UNLIKED)
        lib.heard(a, world.listen(a))
        val list = lib.newPlaylist(" Mine ", listOf(a, b, a))
        lib.add(list.id, c); lib.add(list.id, c); lib.remove(list.id, b.id)
        assertEquals("Mine 2", lib.newPlaylist("Mine").name)
        lib.chooseCreators(listOf("X", "X", "Y"))
        lib.downloaded(c, "content://1")
        val again = library(file)
        assertEquals(listOf(a.id), again.liked().map { it.id })
        assertEquals("Pop", again.song(a.id)!!.genre)
        assertEquals(listOf(a.id, c.id), again.playlist(list.id)!!.songs)
        assertEquals(listOf("X", "Y"), again.creators())
        assertEquals(mapOf(c.id to "content://1"), again.downloads())
        for ((x, y) in lib.sound(a.id)!!.zip(again.sound(a.id)!!)) assertEquals(x, y, 0.005f)
        // the file cut off by a dying battery: the one before it is used
        file.writeText(file.readText().take(50))
        assertEquals(1, library(file).liked().size)
        again.forgetTaste()
        assertEquals(1, again.liked().size)
        assertNull(again.taste().words(true).firstOrNull())
    }

    @Test fun `hour-long mixes are not songs`() {
        fun s(t: String, n: Int) = Song("x", t, "a", n, "")
        assertFalse(s("Jazz for studying", 7200).pickable)
        assertFalse(s("Queen - Full Album", 500).pickable)
        assertTrue(s("Song", 200).pickable)
        assertEquals(s("Song (Official Video)", 200).key, s("song [HD]", 201).key)
    }
}
