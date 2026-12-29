// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class MergeTest {
    @get:Rule val folder = TemporaryFolder()
    private val world = World()
    private val songs = world.songs.take(30)
    private var time = 1000L

    /** [ahead]: how wrong its clock is. */
    private fun library(name: String, ahead: Long = 0) = Library(File(folder.root, "$name.json")) { time++ / 3 + ahead }

    private fun give(from: Library, to: Library, first: Boolean = false): Boolean {
        // (as text, like over the network)
        val state = JSONObject(from.toShare().toString())
        return to.merge(state, JSONObject(from.soundsFor(to.toShare()).toString()), first)
    }
    private fun both(a: Library, b: Library, first: Boolean = false) {
        val (x, y) = a.toShare() to b.toShare()
        val (s, t) = a.soundsFor(y) to b.soundsFor(x)
        a.merge(y, t, first)
        b.merge(x, s, first)
    }

    private fun same(a: Library, b: Library) {
        assertEquals(a.events(), b.events())
        fun lists(l: Library) = l.playlists().sortedBy { it.id }.map { it.copy(download = false) }
        assertEquals(lists(a), lists(b))
        assertEquals(a.moods().sortedBy { it.id }, b.moods().sortedBy { it.id })
        assertEquals(a.liked().map { it.id }, b.liked().map { it.id })
        for (m in a.moods()) assertEquals(a.opinions(m.id).associate { it.song.id to it.liked }, b.opinions(m.id).associate { it.song.id to it.liked })
        assertEquals(a.fingerprint(), b.fingerprint())
    }

    @Test fun `a phone and a computer that meet have everything of both`() {
        val (phone, pc) = library("phone") to library("pc")
        val (a, b, c, d) = songs
        phone.chooseCreators(listOf("X"))
        phone.chooseKinds(listOf("Jazz"))
        phone.happened(a, What.LIKED)
        phone.heard(a, world.listen(a))
        phone.newPlaylist("Made for you", listOf(b, a), byDj = true)
        val party = phone.newMood("Party")
        phone.chooseMood(party.id)
        phone.happened(c, What.RATED, 10.0)
        pc.chooseCreators(listOf("Y"))
        pc.chooseKinds(listOf("Soundtrack"))
        pc.happened(b, What.SKIPPED, 0.123456789)
        val road = pc.newPlaylist("Road trip", listOf(d))
        pc.downloadList(road.id, true)
        assertFalse(phone.fingerprint() == pc.fingerprint())
        both(phone, pc, first = true)
        both(phone, pc)
        same(phone, pc)
        assertEquals(setOf("X", "Y"), pc.creators(0).toSet())
        assertEquals(setOf("Jazz", "Soundtrack"), pc.kinds(0).toSet())
        assertTrue(pc.isLiked(a.id) && pc.sound(a.id) != null)
        assertEquals(10, pc.rating(c.id, party.id))
        assertEquals(setOf("Made for you", "Road trip"), phone.playlists().map { it.name }.toSet())
        assertEquals(listOf(b.id, a.id), pc.playlists().first { it.name == "Made for you" }.songs)
        // what's downloaded, and the mood they're in, are each device's own
        assertFalse(phone.isDownloaded(road.id))
        assertTrue(pc.isDownloaded(road.id))
        assertEquals(party.id, phone.mood)
        assertEquals(0L, pc.mood)
        // and all of it is still there after a restart
        same(library("phone"), library("pc"))

        // deleting, renaming and taking out go to the other one too
        pc.deletePlaylist(road.id)
        val made = phone.playlists().first { it.name == "Made for you" }
        phone.rename(made.id, "Mine")
        pc.remove(made.id, a.id)
        phone.add(made.id, c)
        pc.deleteMood(party.id)
        assertTrue(give(pc, phone))
        give(phone, pc)
        same(phone, pc)
        assertEquals(listOf("Mine"), pc.playlists().map { it.name })
        assertEquals(listOf(b.id, c.id), pc.playlist(made.id)!!.songs)
        assertEquals(listOf("Main"), phone.moods().map { it.name })
        assertEquals(0L, phone.mood)
        // starting the DJ over forgets on both what was before, not what comes after
        phone.forgetTaste()
        phone.happened(d, What.RATED, 9.0)
        both(phone, pc)
        same(phone, pc)
        assertNull(pc.opinions().find { it.song.id == b.id })
        assertEquals(9, pc.rating(d.id))
        assertTrue(pc.isLiked(a.id))
    }

    @Test fun `the later change counts, also with a wrong clock`() {
        val (phone, pc) = library("phone", ahead = 100_000) to library("pc")
        val a = songs[0]
        phone.happened(a, What.LIKED)
        give(phone, pc)
        assertTrue(pc.isLiked(a.id))
        // (the computer's clock says that this was long before the heart)
        pc.happened(a, What.UNLIKED)
        pc.happened(a, What.RATED, 3.0)
        both(phone, pc)
        same(phone, pc)
        assertFalse(phone.isLiked(a.id))
        assertEquals(3, phone.rating(a.id))
    }

    @Test fun `whatever happens in whatever order, all devices end the same`() {
        for (seed in 1L..60) {
            val random = Random(seed)
            val all = (0..2).map { library("s$seed-$it", ahead = random.nextInt(500).toLong()) }
            repeat(150) {
                val lib = all[random.nextInt(3)]
                val song = songs[random.nextInt(songs.size)]
                val list = lib.playlists().let { if (it.isEmpty()) null else it[random.nextInt(it.size)] }
                when (random.nextInt(16)) {
                    0, 1 -> lib.happened(song, What.entries[random.nextInt(5)], random.nextDouble())
                    2 -> lib.newPlaylist("List", songs.shuffled(random).take(5), byDj = random.nextBoolean())
                    3, 4, 5 -> if (list != null) lib.add(list.id, song, byDj = random.nextBoolean())
                    6, 7 -> if (list != null && list.songs.isNotEmpty()) lib.remove(list.id, list.songs[random.nextInt(list.songs.size)])
                    8 -> if (list != null) lib.takeBack(list.id, list.songs.take(3))
                    9 -> if (list != null) { if (random.nextInt(4) == 0) lib.deletePlaylist(list.id) else lib.rename(list.id, "Name $it") }
                    10 -> if (random.nextInt(3) == 0) lib.newMood("Mood $it") else lib.chooseMood(lib.moods().shuffled(random).first().id)
                    11 -> lib.moods().shuffled(random).first().id.let { m -> when (random.nextInt(4)) { 0 -> lib.deleteMood(m); 1 -> lib.forgetTaste(m); 2 -> lib.renameMood(m, "Mood name $it"); else -> if (random.nextBoolean()) lib.chooseCreators(listOf("C$it"), m) else lib.chooseKinds(listOf("K$it"), m) } }
                    12 -> lib.heard(song, world.listen(song))
                    else -> { val other = all[random.nextInt(3)]; if (other !== lib) { if (random.nextBoolean()) both(lib, other) else give(lib, other) } }
                }
            }
            // (a few times: a sound only goes on after its song did)
            repeat(4) { both(all[0], all[1]); both(all[1], all[2]) }
            same(all[0], all[1])
            same(all[1], all[2])
            // the order is the same after a restart, and nothing changes any more
            val was = all[0].fingerprint()
            both(all[0], all[2])
            assertEquals(was, all[0].fingerprint())
            assertEquals(was, library("s$seed-0").fingerprint())
            for (l in all[0].playlists()) assertEquals(l.songs, l.songs.sortedBy { l.placed[it] })
        }
    }

    @Test fun `libraries from before don't get mixed up`() {
        fun old(name: String, song: Song, list: String) = File(folder.root, "$name.json").writeText("""{"version":1,"songs":[{"id":"${song.id}","title":"T","artist":"A","seconds":100,"cover":""},{"id":"dj","title":"T","artist":"A","seconds":100,"cover":""}],
            "events":[["${song.id}","RATED",9,5,1],["dj","DANCED",1,6]],"playlists":[{"id":1,"name":"$list","songs":["dj","${song.id}"],"byDj":["dj"],"added":{"${song.id}":7},"moods":{"${song.id}":1}}],"creators":["C"],"moods":[{"id":0,"name":"Main","creators":["C"]},{"id":1,"name":"M $name","creators":[]}],"mood":1,"downloads":{}}""")
        old("phone", songs[0], "One")
        old("pc", songs[1], "Two")
        val (phone, pc) = library("phone") to library("pc")
        assertEquals("M phone", phone.moods().first { it.id == phone.mood }.name)
        assertEquals(listOf("dj", songs[0].id), phone.playlists().single().songs)
        assertEquals(9, phone.rating(songs[0].id))
        // (the new numbers were written down)
        assertEquals(phone.fingerprint(), library("phone").fingerprint())
        both(phone, pc, first = true)
        both(phone, pc)
        same(phone, pc)
        assertEquals(listOf("Main", "M phone", "M pc"), phone.moods().map { it.name })
        assertEquals(setOf("One", "Two"), pc.playlists().map { it.name }.toSet())
        assertEquals(1, phone.opinions(pc.mood).size)
    }
}
