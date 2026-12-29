// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.SampleBuffer
import java.io.File
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import net.sourceforge.jaad.aac.Decoder as Aac

/** Turns the sound of a song into plain samples, all of it or a part. */
interface Decoder : AutoCloseable {
    /**
     * Decodes from [start] (microseconds) on. [sound] gets the samples of all channels one after the
     * other, how many there are, the rate, the channels and the time in the song; it says whether to go on.
     */
    fun decode(start: Long, sound: (ShortArray, Int, Int, Int, Long) -> Boolean)
}

/** A song from YouTube. */
class AacDecoder(private val file: Bytes) : Decoder {
    private val mp4 = try { Mp4(file) } catch (e: Exception) { file.close(); throw e }

    override fun decode(start: Long, sound: (ShortArray, Int, Int, Int, Long) -> Boolean) {
        val aac = Aac.create(mp4.config)
        var samples = ShortArray(0)
        var broken = 0
        // (the first two frames after a jump are only half right: they're decoded, but not heard)
        for (frame in mp4.frames(maxOf(0, start - 50_000))) {
            if (Thread.interrupted()) throw InterruptedException()
            val bytes = ByteArray(frame.size)
            if (file.read(frame.at, bytes) < bytes.size) throw IOException("The song ended too early")
            var n = 0
            var rate = 0
            var channels = 0
            try {
                aac.decodeFrame(bytes) { sides, length, hz ->
                    channels = sides.size
                    rate = hz
                    n = length * channels
                    if (samples.size < n) samples = ShortArray(n)
                    for ((c, side) in sides.withIndex()) {
                        var o = c
                        for (i in 0 until length) { samples[o] = side[i].coerceIn(-32768f, 32767f).toInt().toShort(); o += channels }
                    }
                }
                broken = 0
            } catch (e: Exception) {
                // (one bad frame is a click, not the end of the song)
                if (++broken > 50) throw IOException("This song can't be decoded", e)
                continue
            }
            if (n > 0 && frame.time >= start && !sound(samples, n, rate, channels, frame.time)) return
        }
    }

    override fun close() = file.close()
}

/** A downloaded MP3. (They're all made by [Mp3]: every second has the same number of bytes.) */
class Mp3Decoder(private val path: File) : Decoder {
    override fun decode(start: Long, sound: (ShortArray, Int, Int, Int, Long) -> Boolean) {
        // (opened this way, the file can be deleted while it plays, on Windows too)
        FileChannel.open(path.toPath()).use { file ->
            val stream = Channels.newInputStream(file)
            val head = stream.readNBytes(10)
            if (head.size < 10) throw IOException("The MP3 is empty")
            val tag = if (String(head, 0, 3, Charsets.ISO_8859_1) == "ID3") 10 + (head[6].toInt() shl 21 or (head[7].toInt() shl 14) or (head[8].toInt() shl 7) or head[9].toInt()) else 0
            file.position(tag.toLong())
            val first = Bitstream(stream).readFrame() ?: throw IOException("The MP3 is empty")
            val perSecond = first.bitrate() / 8.0
            file.position(tag + (start / 1e6 * perSecond).toLong())
            var time = start.toDouble()
            val bits = Bitstream(stream)
            val mp3 = javazoom.jl.decoder.Decoder()
            while (true) {
                if (Thread.interrupted()) throw InterruptedException()
                val frame = bits.readFrame() ?: return
                val out = try { mp3.decodeFrame(frame, bits) as SampleBuffer } finally { bits.closeFrame() }
                if (!sound(out.buffer, out.bufferLength, out.sampleFrequency, out.channelCount, time.toLong())) return
                time += out.bufferLength * 1e6 / out.channelCount / out.sampleFrequency
            }
        }
    }

    override fun close() {}
}
