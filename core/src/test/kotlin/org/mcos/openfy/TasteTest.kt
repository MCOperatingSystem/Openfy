// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class TasteTest {
    @get:Rule val folder = TemporaryFolder()

    /**
     * Pop they love (a piano) and pop they hate (a synthesizer), while in other genres it's the other
     * way round: no sound is good or bad by itself, only together with the rest.
     */
    private class Listener(seed: Long) {
        val random = Random(seed)
        val sounds = HashMap<String, FloatArray>()
        private val base = List(28) { r -> FloatArray(Sounds.SIZE) { if (random.nextDouble() < 0.12) 0.45f else 0.08f } }
        private val piano = Sounds.NAMES.indexOf("Piano")
        private val synth = Sounds.NAMES.indexOf("Synthesizer")
        var n = 0
        /** [genre] is told only for some songs, as on YouTube. */
        fun song(genre: Int, soft: Boolean): Song {
            val s = Song("s${n++}", "t", "artist $n", 200, "", if (random.nextInt(3) == 0) Genres.ALL[genre].name else null)
            sounds[s.id] = FloatArray(Sounds.SIZE) { (base[genre][it] + random.nextGaussian() * 0.07).toFloat().coerceIn(0f, 1f) }.also {
                for (i in listOf(piano, piano - 1, piano + 40)) it[i] = ((if (soft) 0.6 else 0.15) + random.nextGaussian() * 0.08).toFloat().coerceIn(0f, 1f)
                for (i in listOf(synth, synth + 1, synth + 5)) it[i] = ((if (soft) 0.15 else 0.6) + random.nextGaussian() * 0.08).toFloat().coerceIn(0f, 1f)
            }
            return s
        }
        fun loves(genre: Int, soft: Boolean) = if (genre % 2 == 0) soft else !soft
    }

    /** The same person with the whole DJ: how many of its songs they love, in the first and the last 60 of 240,
     * and how much of the kind (with a piano, with a synthesizer) that came less often. */
    private fun listening(seed: Long): Triple<Double, Double, Double> {
        val who = Listener(seed)
        val songs = (0 until 6).flatMap { g -> (1..160).map { n -> Triple(who.song(g, n % 2 == 0), g, n % 2 == 0) } }
        val of = songs.associateBy { it.first.id }
        val source = object : Source {
            fun some(from: List<Triple<Song, Int, Boolean>>, n: Int) = from.shuffled(who.random).take(n).map { it.first }
            override fun search(words: String) = emptyList<Song>()
            override fun creators(words: String) = emptyList<String>()
            override fun byCreator(name: String) = emptyList<Song>()
            // (mostly the same genre, whatever kind of it)
            override fun similar(song: Song) = of.getValue(song.id).let { (_, g, _) -> some(songs.filter { it.second == g }, 20) + some(songs, 5) }
            override fun genre(genre: Genre) = (Genres.ALL.indexOf(genre).coerceAtLeast(0) % 6).let { g -> some(songs.filter { it.second == g }, 25) }
            override fun audio(id: String) = ""
        }
        val lib = Library(File(folder.root, "$seed.json"))
        val dj = Dj(lib, source, { who.sounds.getValue(it.id) }, Random(seed))
        val kinds = ArrayList<Int>()
        val love = (1..240).map {
            val song = dj.pick(1).single().song
            val (_, g, soft) = of.getValue(song.id)
            val loves = who.loves(g, soft)
            lib.happened(song, if (loves) What.FINISHED else What.SKIPPED, if (loves) 1.0 else 0.1)
            if (loves && it % 5 == 0) lib.happened(song, What.LIKED)
            kinds += if (soft) 1 else 0
            if (loves) 1.0 else 0.0
        }
        val soft = kinds.takeLast(120).average()
        return Triple(love.take(60).average(), love.takeLast(60).average(), minOf(soft, 1 - soft))
    }

    @Test fun `the DJ finds the pop they like`() {
        val all = (1L..4L).map(::listening)
        println("songs they love, first 60 and last 60, and how much of the rarer kind: $all")
        assertTrue(all.map { it.second }.average() > 0.8)
    }

    /** How often a song they'd love is guessed better than one of the same genre they'd hate. */
    private fun right(songs: Int): Double = (1L..5L).map { seed ->
        val who = Listener(seed)
        val opinions = (1..songs).map {
            val genre = who.random.nextInt(6)
            val soft = who.random.nextBoolean()
            // (what they love they mostly just play to the end)
            val song = who.song(genre, soft)
            if (!who.loves(genre, soft)) Opinion(song, -0.9, 1.0) else if (who.random.nextInt(3) == 0) Opinion(song, 0.9, 2.0) else Opinion(song, 0.0, 0.5)
        }
        val taste = Taste(opinions, who.sounds)
        (1..300).count { val g = it % 6; val a = who.song(g, true); val b = who.song(g, false); (taste.guess(a) > taste.guess(b)) == who.loves(g, true) } / 300.0
    }.average()

    @Test fun `there is pop they like and pop they hate`() {
        val all = listOf(30, 100, 400, 1500).associateWith(::right)
        println("the right one of two songs of a genre, after so many songs: $all")
        assertTrue(all.getValue(100) > 0.75 && all.getValue(400) > 0.85)
    }
}
