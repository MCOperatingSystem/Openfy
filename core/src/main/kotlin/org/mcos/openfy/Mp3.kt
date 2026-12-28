// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.MPGLib
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Makes MP3s with LAME (its Java version, jump3r). Phones can play MP3 but have no encoder for it.
 * Feed it with [write], then call [finish]. The title, artist and cover go in front.
 */
class Mp3(private val out: OutputStream, rate: Int, private val channels: Int, song: Song, cover: ByteArray? = null, kbps: Int = 192) {
    private val lame = Lame()
    private val flags = run {
        val ga = GainAnalysis(); val bs = BitStream(); val p = Presets(); val qupvt = QuantizePVT(); val qu = Quantize()
        val vbr = VBRTag(); val ver = Version(); val id3 = ID3Tag(); val rv = Reservoir(); val tak = Takehiro(); val mpg = MPGLib()
        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        p.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        lame.lame_init().also {
            it.num_channels = channels
            it.in_samplerate = rate
            it.brate = if (rate < 32000) minOf(kbps, 160) else kbps
            it.quality = 5
            it.write_id3tag_automatic = false
            it.bWriteVbrTag = false
            id3.id3tag_init(it)
            it.write_id3tag_automatic = false
            require(lame.lame_init_params(it) >= 0) { "This sound can't be made into an MP3 ($rate Hz, $channels channels)" }
        }
    }
    private var left = IntArray(0)
    private var right = IntArray(0)
    private var bytes = ByteArray(0)

    init {
        require(channels in 1..2)
        out.write(tag(song, cover))
    }

    /** [count] samples (both channels counted) of 16-bit sound. */
    fun write(pcm: ShortArray, count: Int = pcm.size) {
        val frames = count / channels
        if (frames == 0) return
        if (left.size < frames) {
            left = IntArray(frames); right = IntArray(frames)
            bytes = ByteArray(frames * 5 / 4 + 7200)
        }
        for (i in 0 until frames) {
            left[i] = pcm[i * channels].toInt() shl 16
            right[i] = pcm[i * channels + channels - 1].toInt() shl 16
        }
        val n = lame.lame_encode_buffer_int(flags, left, right, frames, bytes, 0, bytes.size)
        check(n >= 0) { "Making the MP3 failed ($n)" }
        out.write(bytes, 0, n)
    }

    fun finish() {
        val rest = ByteArray(7200)
        val n = lame.lame_encode_flush(flags, rest, 0, rest.size)
        if (n > 0) out.write(rest, 0, n)
        out.flush()
    }

    companion object {
        /** An ID3v2.3 tag, which every player reads. */
        fun tag(song: Song, cover: ByteArray?): ByteArray {
            val frames = ByteArrayOutputStream()
            fun frame(name: String, body: ByteArray) {
                frames.write(name.toByteArray(Charsets.US_ASCII))
                for (shift in intArrayOf(24, 16, 8, 0)) frames.write(body.size ushr shift and 255)
                frames.write(byteArrayOf(0, 0))
                frames.write(body)
            }
            fun text(s: String) = byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)
            frame("TIT2", text(song.title))
            frame("TPE1", text(song.artist))
            song.genre?.let { frame("TCON", text(it)) }
            if (cover != null) {
                val type = if (cover.size > 3 && cover[0] == 0x89.toByte()) "image/png" else "image/jpeg"
                frame("APIC", byteArrayOf(0) + type.toByteArray() + byteArrayOf(0, 3, 0) + cover)
            }
            val size = frames.size()
            return "ID3".toByteArray() + byteArrayOf(3, 0, 0) +
                ByteArray(4) { (size ushr (21 - 7 * it) and 127).toByte() } + frames.toByteArray()
        }

        /** A name that every file system takes. */
        fun fileName(song: Song): String =
            "${song.artist} - ${song.title}".replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim(' ', '.').take(120).ifEmpty { song.id } + ".mp3"
    }
}
