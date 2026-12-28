// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.nio.ByteOrder

/** Turns the sound of a song into plain samples, all of it or a part. */
class Decoder(private val factory: DataSource.Factory, id: String) : AutoCloseable {
    private val bytes = Bytes(id)
    private val extractor = MediaExtractor()
    private val format: MediaFormat
    /** How long reading took and how much it was, for the log. */
    val reading: String get() = "${bytes.waited / 1_000_000} ms for ${bytes.got / 1024} KB in ${bytes.opened} pieces"

    private var starting = 0L
    private var turns = 0
    private var pieces = 0
    val steps: String get() = "${starting / 1_000_000} ms starting the decoder, $pieces pieces in $turns turns"

    init {
        try {
            extractor.setDataSource(bytes)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
                ?: throw IOException("There is no sound in this song")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /**
     * Decodes [length] microseconds from [start] on (to the end without a length). [sound] gets the
     * samples of all channels one after the other, how many there are, the rate, the channels and
     * the time in the song.
     */
    fun decode(start: Long = 0, length: Long = Long.MAX_VALUE, sound: (ShortArray, Int, Int, Int, Long) -> Unit) {
        val begin = System.nanoTime()
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            starting += System.nanoTime() - begin
            extractor.seekTo(start, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val info = MediaCodec.BufferInfo()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var samples = ShortArray(0)
            var fed = false
            val stop = if (length == Long.MAX_VALUE) length else start + length
            var moved = System.nanoTime()
            while (true) {
                if (System.nanoTime() - moved > 30e9) throw IOException("The phone's decoder is stuck")
                if (Thread.interrupted()) throw InterruptedException()
                // (feed all it takes before waiting: waiting for every little piece makes old phones very slow)
                var gave = false
                while (!fed) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    gave = true
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    bytes.failure?.let { throw it }
                    if (n < 0 || extractor.sampleTime > stop) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                        moved = System.nanoTime()
                    }
                }
                turns++
                val o = codec.dequeueOutputBuffer(info, if (gave) 0 else 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val kind = if (codec.outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    if (kind != AudioFormat.ENCODING_PCM_16BIT) throw IOException("This phone gives sound in an unknown form ($kind)")
                } else if (o >= 0) {
                    pieces++
                    val n = info.size / 2
                    if (n > 0) {
                        if (samples.size < n) samples = ShortArray(n)
                        val b = codec.getOutputBuffer(o)!!
                        b.position(info.offset)
                        b.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples, 0, n)
                    }
                    codec.releaseOutputBuffer(o, false)
                    moved = System.nanoTime()
                    if (n > 0) sound(samples, n, rate, channels, info.presentationTimeUs)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } finally {
            codec.release()
        }
    }

    override fun close() {
        extractor.release()
        bytes.close()
    }

    /** Lets Android's own reader of music files read through the cache and the internet. */
    private inner class Bytes(id: String) : MediaDataSource() {
        private val uri = songUri(id)
        private var open: DataSource? = null
        private var at = -1L
        private var size = -1L
        var waited = 0L; private set
        var got = 0L; private set
        var opened = 0; private set
        /** (Android only sees "the file ends here": the reason is kept) */
        @Volatile var failure: IOException? = null

        @Synchronized
        override fun getSize(): Long {
            if (size < 0) {
                shut()
                val s = factory.createDataSource()
                open = s
                size = s.open(DataSpec(uri))
                at = 0
                if (size == C.LENGTH_UNSET.toLong()) throw IOException("YouTube didn't say how long the song is")
            }
            return size
        }

        /** (Android reads tiny bits here and there: blocks in memory save hundreds of connections) */
        private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > 24
        }

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            try {
                if (position >= getSize()) return -1
                var n = 0
                while (n < count && position + n < size) {
                    val number = (position + n) / BLOCK
                    val block = blocks.getOrPut(number) { block(number) }
                    val from = (position + n - number * BLOCK).toInt()
                    val m = minOf(count - n, block.size - from)
                    block.copyInto(buffer, offset + n, from, from + m)
                    n += m
                }
                return n
            } catch (e: IOException) {
                failure = e
                throw e
            }
        }

        private fun block(number: Long): ByteArray {
            val before = System.nanoTime()
            val from = number * BLOCK
            if (from != at || open == null) {
                shut()
                open = factory.createDataSource().also { it.open(DataSpec(uri, from, size - from)) }
                at = from
                opened++
            }
            val out = ByteArray(minOf(BLOCK, size - from).toInt())
            var n = 0
            while (n < out.size) {
                val r = open!!.read(out, n, out.size - n)
                if (r == C.RESULT_END_OF_INPUT) throw IOException("The song ended too early")
                n += r
            }
            at += n
            got += n
            waited += System.nanoTime() - before
            return out
        }

        private fun shut() { try { open?.close() } catch (_: IOException) {}; open = null; at = -1 }
        @Synchronized override fun close() = shut()
    }

    private companion object { const val BLOCK = 64L shl 10 }
}
