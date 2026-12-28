// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class Mp3Test {
    private val song = Song("id", "Ünï / Song?", "Ar:tist", 3, "", "Techno")

    /** Read back with ffmpeg: the length, the tones of both sides, and the tags. */
    @Test fun `makes real MP3s`() {
        for ((rate, channels) in listOf(48000 to 2, 44100 to 2, 44100 to 1, 22050 to 1)) {
            val file = File.createTempFile("openfy", ".mp3")
            val seconds = 6
            file.outputStream().use { out ->
                val mp3 = Mp3(out, rate, channels, song, ByteArray(3000) { 7 }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() })
                val pcm = ShortArray(rate * seconds * channels) { i ->
                    val hz = if (i % channels == 0) 440.0 else 880.0
                    (sin(2 * PI * hz * (i / channels) / rate) * 12000).toInt().toShort()
                }
                // in odd-sized pieces, as a phone's decoder gives them
                var at = 0
                while (at < pcm.size) {
                    val n = minOf(4098, pcm.size - at)
                    mp3.write(pcm.copyOfRange(at, at + n)); at += n
                }
                mp3.finish()
            }
            assertEquals("Ünï / Song?", probe(file, "format_tags=title"))
            assertEquals("Ar:tist", probe(file, "format_tags=artist"))
            val raw = ProcessBuilder("ffmpeg", "-v", "quiet", "-i", file.path, "-map", "0:a", "-ac", "2", "-ar", "8000", "-f", "s16le", "-")
                .start().inputStream.readBytes()
            assertEquals(seconds.toDouble(), raw.size / 4 / 8000.0, 0.15)
            assertEquals(440.0, hertz(raw, 0), 3.0)
            assertEquals(if (channels == 2) 880.0 else 440.0, hertz(raw, 1), 3.0)
        }
    }

    @Test fun `file names fit every phone`() {
        assertEquals("Ar_tist - Ünï _ Song_.mp3", Mp3.fileName(song))
        assertTrue(Mp3.fileName(song.copy(title = "x".repeat(500))).length < 130)
    }

    private fun probe(file: File, what: String) = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", what, "-of", "csv=p=0", file.path)
        .start().inputStream.readBytes().decodeToString().trim()

    private fun hertz(raw: ByteArray, side: Int): Double {
        val x = IntArray(raw.size / 4) { (raw[it * 4 + side * 2].toInt() and 255) or (raw[it * 4 + side * 2 + 1].toInt() shl 8) }
        val part = x.copyOfRange(8000, 32000)
        return (1 until part.size).count { part[it - 1] < 0 && part[it] >= 0 } / 3.0
    }
}
