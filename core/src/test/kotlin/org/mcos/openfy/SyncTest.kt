// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class SyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val songs = World().songs
    private val port = ServerSocket(0).use { it.localPort }
    private fun file(name: String) = File(folder.root, name)
    private fun library(name: String) = Library(file("$name.json"))
    private fun computer(library: Library, name: String = "PC", at: Int = port) = SyncComputer(library, file("$name.sync"), name, at, { listOf("127.0.0.7", "127.0.0.1") }, 200)

    private fun <T> until(what: String, seconds: Int = 20, there: () -> T?): T {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end) { there()?.takeIf { it != false }?.let { return it }; Thread.sleep(10) }
        throw AssertionError("Never happened: $what")
    }
    private fun connect(phone: Sync, pc: Sync): String {
        phone.startMeeting()
        pc.startMeeting()
        val a = until("the phone's number") { phone.meeting as? Meeting.Compare }
        val b = until("the computer's number") { pc.meeting as? Meeting.Compare }
        assertEquals(a.number, b.number)
        assertEquals(6, a.number.length)
        phone.compared(true)
        Thread.sleep(100)
        // (not before both said so)
        assertTrue(phone.devices.isEmpty())
        pc.compared(true)
        until("connected") { phone.devices.size == 1 && phone.meeting is Meeting.Done && pc.meeting is Meeting.Done }
        return a.number
    }

    @Test fun `an older and a newer Openfy still give each other every new playlist at once`() {
        val (mine, theirs) = library("phone") to library("pc")
        val phone = SyncPhone(mine, file("phone.sync"), "phone", port).also { it.print = { mine.fingerprint() + " older" } }
        val pc = computer(theirs)
        var times = 0
        pc.log = { what, _ -> if (what.startsWith("In sync")) times++ }
        theirs.newPlaylist("First", songs.take(3))
        connect(phone, pc)
        until("the first") { mine.playlists().size == 1 }
        until("the computer says so") { pc.devices.single().older }
        // they don't send everything again and again (they talk 5 times a second here)
        val before = times
        Thread.sleep(2500)
        assertEquals(before, times)
        for (n in 1..6) {
            val list = theirs.newPlaylist("On the computer $n", songs.take(n))
            pc.soon()
            until("the computer's $n", 3) { mine.playlist(list.id)?.songs?.size == n }
            val other = mine.newPlaylist("On the phone $n", songs.take(n))
            until("the phone's $n", 3) { theirs.playlist(other.id)?.songs?.size == n }
        }
    }

    @Test fun `connected once, they stay the same`() {
        val (mine, theirs) = library("phone") to library("pc")
        val (a, b, c) = songs
        mine.happened(a, What.LIKED)
        mine.heard(a, World().listen(a))
        theirs.newPlaylist("Road trip", listOf(b))
        val phone = SyncPhone(mine, file("phone.sync"), "My \u0007phone", port)
        val pc = computer(theirs)
        connect(phone, pc)
        assertEquals("My phone", pc.devices.single().name)
        assertEquals("PC", phone.devices.single().name)
        until("the same") { mine.fingerprint() == theirs.fingerprint() }
        assertTrue(theirs.isLiked(a.id) && theirs.sound(a.id) != null)
        assertEquals("Road trip", mine.playlists().single().name)
        // changes on both sides at once
        theirs.happened(c, What.RATED, 8.0)
        pc.soon()
        mine.add(mine.playlists().single().id, a)
        until("the same again") { mine.rating(c.id) == 8 && theirs.playlists().single().songs.size == 2 && mine.fingerprint() == theirs.fingerprint() }

        // the computer starts again and still knows the phone
        val again = library("pc")
        val pc2 = computer(again)
        mine.happened(b, What.LIKED)
        until("after a restart") { again.isLiked(b.id) }
        // the phone doesn't want to any more
        phone.forget(phone.devices.single())
        until("the computer knows") { pc2.devices.single().refused }
        mine.happened(c, What.LIKED)
        Thread.sleep(600)
        assertFalse(again.isLiked(c.id))
        // and connected again
        phone.stopMeeting(); pc2.stopMeeting()
        connect(phone, pc2)
        until("the same once more") { again.isLiked(c.id) }
        assertEquals(1, pc2.devices.size)
    }

    @Test fun `the first sync and the next one don't wait for each other`() {
        val (mine, theirs) = library("phone") to library("pc")
        mine.happened(songs[0], What.LIKED)
        val phone = SyncPhone(mine, file("phone.sync"), "phone", port)
        val pc = computer(theirs)
        // the computer's next call overtakes the first exchange
        var slow = true
        pc.changed = { if (slow && pc.meeting is Meeting.Done) { slow = false; Thread.sleep(1000) } }
        connect(phone, pc)
        until("the same", 8) { theirs.isLiked(songs[0].id) && phone.devices.single().last > 0 }
    }

    @Test fun `different numbers are not connected`() {
        val phone = SyncPhone(library("phone"), file("phone.sync"), "Phone", port)
        val pc = computer(library("pc"))
        phone.startMeeting()
        pc.startMeeting()
        until("the numbers") { phone.meeting is Meeting.Compare && pc.meeting is Meeting.Compare }
        phone.compared(true)
        pc.compared(false)
        until("both say so") { phone.meeting is Meeting.Failed && pc.meeting is Meeting.Failed }
        assertTrue(phone.devices.isEmpty() && pc.devices.isEmpty())
    }

    /** Somebody in the same Wi-Fi who sits between the two and gives each keys of their own. */
    @Test fun `somebody in between is seen by the numbers`() {
        val phone = SyncPhone(library("phone"), file("phone.sync"), "Phone", port)
        val middle = ServerSocket(0)
        val pc = computer(library("pc"), at = middle.localPort)
        thread(isDaemon = true) {
            // (the first calls only look whether somebody is there)
            val (to, hello) = generateSequence { Wire(middle.accept()) }.firstNotNullOf { w -> runCatching { w to w.receive() }.getOrNull() }
            // (the phone may need a moment to open its door)
            val on = until("the phone's door") { runCatching { Wire(Socket("127.0.0.1", port)) }.getOrNull() }
            val (pair, nonce) = Secrets.pair() to Secrets.nonce()
            on.send(JSONObject(hello.toString()).put("promise", Secrets.hash(pair.public.encoded, nonce).text()))
            val them = on.receive()
            to.send(JSONObject(them.toString()).put("key", pair.public.encoded.text()).put("nonce", nonce.text()))
            to.receive()
            on.send(JSONObject().put("key", pair.public.encoded.text()).put("nonce", nonce.text()))
        }
        phone.startMeeting()
        pc.startMeeting()
        val a = until("the phone's number") { phone.meeting as? Meeting.Compare }
        val b = until("the computer's number") { pc.meeting as? Meeting.Compare }
        assertNotEquals(a.number, b.number)
    }

    @Test fun `strangers get nothing`() {
        val mine = library("phone")
        mine.happened(songs[0], What.LIKED)
        val phone = SyncPhone(mine, file("phone.sync"), "Phone", port)
        val pc = computer(library("pc"))
        connect(phone, pc)
        until("the same") { phone.devices.single().last > 0 }
        fun call(what: (Wire) -> Unit) = Wire(Socket("127.0.0.1", port)).use(what)
        val nonce = Secrets.nonce()
        // nobody they know
        call { w -> w.send(JSONObject().put("want", "sync").put("id", "x").put("nonce", nonce.text())); assertEquals("unknown", w.receive().getString("no")) }
        // somebody who says they're the computer, without its key
        call { w ->
            w.send(JSONObject().put("want", "sync").put("id", phone.devices.single().id).put("nonce", nonce.text()))
            val them = w.receive()
            w.secure(ByteArray(32), nonce + them.bytes("nonce"), caller = true)
            w.send(JSONObject().put("fingerprint", "x"))
            assertNull(runCatching { w.receive() }.getOrNull())
        }
        // nobody is connecting now
        call { w -> w.send(JSONObject().put("want", "meet").put("id", "x").put("name", "x").put("promise", "x")); assertEquals("busy", w.receive().getString("no")) }
        // nonsense, and too much of it
        call { w -> w.send(JSONObject().put("want", "a".repeat(5000))); assertNull(runCatching { w.receive() }.getOrNull()) }
        Socket("127.0.0.1", port).use { it.getOutputStream().write(ByteArray(100) { -1 }) }
        // what's sent can't be read
        val seen = ByteArrayOutputStream()
        ServerSocket(0).use { s ->
            val out = Socket("127.0.0.1", s.localPort)
            val reader = thread { s.accept().use { it.getInputStream().copyTo(seen) } }
            Wire(out).use { it.secure(ByteArray(32), nonce, true); it.send(mine.toShare()) }
            reader.join()
        }
        assertFalse(seen.toString(Charsets.ISO_8859_1).contains(songs[0].id))
        // and it still works for the computer
        mine.happened(songs[1], What.LIKED)
        val again = library("pc")
        computer(again)
        until("still in sync") { again.isLiked(songs[1].id) }
    }

    @Test fun `looks at every address of the network`() {
        for (a in neighbours()) assertTrue(a, Regex("""\d+\.\d+\.\d+\.\d+""").matches(a))
        assertEquals(neighbours().distinct(), neighbours())
    }
}
