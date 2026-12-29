// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/** Decodes files made by FFmpeg: one second of 300 Hz, one of 600 Hz, and so on for 20 seconds. */
class SoundTest {
    @get:Rule val folder = TemporaryFolder()

    @Before fun ffmpeg() = assumeTrue("ffmpeg is needed", try { ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0 } catch (e: Exception) { false })

    private fun make(name: String, vararg how: String): File {
        val file = File(folder.root, name)
        val p = ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "aevalsrc='0.5*sin(2*PI*300*(1+mod(floor(t)\\,5))*t)':d=20:s=44100", "-ac", "2", *how, file.path).inheritIO().start()
        assertEquals(0, p.waitFor())
        return file
    }

    private fun bytes(file: File) = object : Bytes {
        val f = RandomAccessFile(file, "r")
        override val size = f.length()
        override fun read(at: Long, into: ByteArray, length: Int): Int { f.seek(at); return maxOf(0, f.read(into, 0, minOf(length.toLong(), size - at).toInt())) }
        override fun close() = f.close()
    }

    /** The tone of each second, by counting how often the wave goes up through zero. */
    private fun tones(decoder: Decoder, start: Double): List<Int> = decoder.use {
        val left = ArrayList<Short>()
        var hz = 0
        it.decode((start * 1e6).toLong()) { pcm, n, rate, channels, _ ->
            assertEquals(2, channels)
            hz = rate
            for (i in 0 until n step 2) left += pcm[i]
            true
        }
        assertEquals(44100, hz)
        val loudest = left.maxOf { s -> s.toInt() }
        assertTrue("$loudest", loudest in 11000..13000)  // (0.5, and FFmpeg takes 3 dB off when it makes two channels of one)
        left.chunked(hz).filter { s -> s.size == hz }.map { s ->
            val middle = s.subList(hz / 4, hz * 3 / 4)
            2 * middle.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        }
    }

    private fun check(name: String, open: () -> Decoder) {
        for (start in listOf(0.0, 7.0, 13.0)) {
            val got = tones(open(), start)
            val want = (start.toInt() until 20).map { 300 * (1 + it % 5) }
            println("$name from $start: $got")
            assertTrue("${got.size}", got.size in want.size - 1..want.size)
            for ((g, w) in got.zip(want)) assertTrue("$g, not $w", g in w - 6..w + 6)
        }
    }

    @Test fun `ordinary M4A`() { val f = make("a.m4a", "-c:a", "aac", "-movflags", "+faststart"); check("ordinary") { AacDecoder(bytes(f)) } }
    @Test fun `M4A with the table at the end`() { val f = make("a.m4a", "-c:a", "aac"); check("table at the end") { AacDecoder(bytes(f)) } }
    @Test fun `M4A in fragments with an index, like YouTube's`() {
        val f = make("a.m4a", "-c:a", "aac", "-movflags", "+dash+global_sidx", "-frag_duration", "5000000"); check("fragments") { AacDecoder(bytes(f)) }
    }
    @Test fun `M4A in fragments without an index`() { val f = make("a.m4a", "-c:a", "aac", "-movflags", "+empty_moov+frag_keyframe+default_base_moof", "-frag_duration", "3000000"); check("no index") { AacDecoder(bytes(f)) } }

    @Test fun `our own MP3s`() {
        val f = make("a.m4a", "-c:a", "aac")
        val mp3 = File(folder.root, "a.mp3")
        val song = Song("x", "Title", "Artist", 20, "")
        mp3.outputStream().buffered().use { out ->
            var made: Mp3? = null
            AacDecoder(bytes(f)).use { it.decode(0) { pcm, n, rate, channels, _ -> (made ?: Mp3(out, rate, channels, song, ByteArray(5000)).also { m -> made = m }).write(pcm, n); true } }
            made!!.finish()
        }
        check("mp3") { Mp3Decoder(mp3) }
    }
}
