// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.io.IOException
import java.nio.ByteBuffer

/**
 * Finds the sound in an M4A file: the ordinary kind (a table of all frames in front) and YouTube's
 * (many small fragments, each with its own table).
 */
class Mp4(private val file: Bytes) {
    /** One piece of sound in the file; [time] in microseconds. */
    class Frame(val at: Long, val size: Int, val time: Long)

    /** What the AAC decoder has to know (the "AudioSpecificConfig"). */
    val config: ByteArray
    private var scale = 1L
    private var track = 1
    private var usualDuration = 0
    private var usualSize = 0
    /** Ordinary files: all frames. */
    private var table = emptyList<Frame>()
    /** YouTube's files: the fragments by time, as (time, place). Without that index it starts at the first one. */
    private val fragments = ArrayList<Pair<Long, Long>>()

    init {
        var found: ByteArray? = null
        var at = 0L
        while (at < file.size) {
            val box = box(at) ?: break
            when (box.kind) {
                "moov" -> found = movie(body(box))
                "sidx" -> index(body(box), box.end)
                "moof" -> { if (fragments.isEmpty()) fragments += 0L to at; break }
            }
            at = box.end
            if (found != null && table.isNotEmpty()) break
        }
        config = found ?: throw IOException("There is no sound in this song")
    }

    /** The frames from [start] (microseconds) on. */
    fun frames(start: Long): Sequence<Frame> {
        if (table.isNotEmpty()) {
            val first = table.binarySearchBy(start) { it.time }.let { if (it < 0) maxOf(0, -it - 2) else it }
            return table.subList(first, table.size).asSequence()
        }
        return sequence {
            var at = fragments.lastOrNull { it.first <= start }?.second ?: fragments.firstOrNull()?.second ?: return@sequence
            var next = 0L
            while (at < file.size) {
                val box = box(at) ?: break
                if (box.kind == "moof") {
                    val frames = fragment(body(box), at, next)
                    for (f in frames.first) if (f.time >= start) yield(f)
                    next = frames.second
                }
                at = box.end
            }
        }
    }

    private class Box(val kind: String, val start: Long, val end: Long)

    private fun box(at: Long): Box? {
        val head = ByteArray(16)
        if (file.read(at, head) < 8) return null
        val b = ByteBuffer.wrap(head)
        val small = b.int.toLong() and 0xffffffffL
        val kind = String(head, 4, 4, Charsets.ISO_8859_1)
        val size = when (small) { 0L -> file.size - at; 1L -> b.getLong(8); else -> small }
        if (size < 8) throw IOException("This song's file is damaged")
        return Box(kind, at + (if (small == 1L) 16 else 8), at + size)
    }

    private fun body(box: Box): ByteBuffer {
        val size = box.end - box.start
        if (size > 16 shl 20) throw IOException("This song's file is damaged")
        val bytes = ByteArray(size.toInt())
        if (file.read(box.start, bytes) < bytes.size) throw IOException("The song ended too early")
        return ByteBuffer.wrap(bytes)
    }

    /** The boxes inside a box. */
    private fun inside(b: ByteBuffer): List<Pair<String, ByteBuffer>> {
        val all = ArrayList<Pair<String, ByteBuffer>>()
        var at = b.position()
        while (at + 8 <= b.limit()) {
            val size = b.getInt(at)
            if (size < 8 || at + size > b.limit()) break
            val kind = String(ByteArray(4) { b.get(at + 4 + it) }, Charsets.ISO_8859_1)
            all += kind to b.duplicate().position(at + 8).limit(at + size).slice()
            at += size
        }
        return all
    }
    private fun ByteBuffer.child(vararg path: String): ByteBuffer? =
        path.fold(this as ByteBuffer?) { b, kind -> b?.let { inside(it).firstOrNull { c -> c.first == kind }?.second } }
    private fun ByteBuffer.number(at: Int) = getInt(at).toLong() and 0xffffffffL

    private fun movie(moov: ByteBuffer): ByteArray? {
        for ((kind, trak) in inside(moov)) {
            if (kind != "trak") continue
            val media = trak.child("mdia") ?: continue
            if (media.child("hdlr")?.getInt(8) != 0x736f756e) continue  // "soun"
            val head = trak.child("tkhd")!!
            track = head.getInt(if (head.get(0).toInt() == 1) 20 else 12)
            val time = media.child("mdhd")!!
            scale = time.number(if (time.get(0).toInt() == 1) 20 else 12)
            for ((k, b) in moov.child("mvex")?.let(::inside).orEmpty()) if (k == "trex" && b.getInt(4) == track) {
                usualDuration = b.getInt(12)
                usualSize = b.getInt(16)
            }
            val samples = media.child("minf", "stbl")!!
            val entry = samples.child("stsd")!!.position(8).slice()
            if (entry.getInt(4) != 0x6d703461) throw IOException("This song has an unknown kind of sound")  // "mp4a"
            val config = config(entry.position(8 + 28).slice().child("esds") ?: throw IOException("This song has an unknown kind of sound"))
            table = table(samples)
            return config
        }
        return null
    }

    /** The decoder's settings are in a chain of "descriptors": number, length (7 bits a byte), content. */
    private fun config(esds: ByteBuffer): ByteArray {
        esds.position(4)
        while (esds.remaining() > 2) {
            val tag = esds.get().toInt()
            var length = 0
            do { val b = esds.get().toInt(); length = (length shl 7) or (b and 127) } while (b and 128 != 0)
            when (tag) {
                3 -> { esds.short; val flags = esds.get().toInt(); if (flags and 128 != 0) esds.short; if (flags and 64 != 0) esds.position(esds.get().toInt() + esds.position()); if (flags and 32 != 0) esds.short }
                4 -> esds.position(esds.position() + 13)
                5 -> return ByteArray(length).also(esds::get)
                else -> esds.position(esds.position() + length)
            }
        }
        throw IOException("This song has an unknown kind of sound")
    }

    private fun table(samples: ByteBuffer): List<Frame> {
        val sizes = samples.child("stsz") ?: return emptyList()
        val count = sizes.getInt(8)
        if (count == 0) return emptyList()
        val same = sizes.getInt(4)
        val chunks = samples.child("stco")?.let { b -> LongArray(b.getInt(4)) { b.number(8 + 4 * it) } }
            ?: samples.child("co64")!!.let { b -> LongArray(b.getInt(4)) { b.getLong(8 + 8 * it) } }
        val runs = samples.child("stsc")!!  // from this chunk on, so many frames in each
        val times = samples.child("stts")!!  // so many frames, each so long
        val out = ArrayList<Frame>(count)
        var run = 0; var timeRun = 0; var left = times.getInt(8); var time = 0L
        for (c in chunks.indices) {
            while (run + 1 < runs.getInt(4) && runs.getInt(8 + 12 * (run + 1)) <= c + 1) run++
            var at = chunks[c]
            repeat(runs.getInt(8 + 12 * run + 4)) {
                if (out.size == count) return out
                val size = if (same != 0) same else sizes.getInt(12 + 4 * out.size)
                out += Frame(at, size, time * 1_000_000 / scale)
                at += size
                while (left == 0 && timeRun + 1 < times.getInt(4)) left = times.getInt(8 + 8 * ++timeRun)
                time += times.getInt(12 + 8 * timeRun)
                left--
            }
        }
        return out
    }

    /** The list of fragments that YouTube's files have in front. */
    private fun index(b: ByteBuffer, after: Long) {
        val long = b.get(0).toInt() == 1
        val scale = b.number(8)
        var time = if (long) b.getLong(12) else b.number(12)
        var at = after + if (long) b.getLong(20) else b.number(16)
        val from = if (long) 28 else 20
        repeat(b.getShort(from + 2).toInt() and 0xffff) {
            fragments += time * 1_000_000 / scale to at
            at += b.number(from + 4 + 12 * it) and 0x7fffffff
            time += b.number(from + 8 + 12 * it)
        }
    }

    /** The frames of a fragment that starts at [place], and when the next one begins. */
    private fun fragment(moof: ByteBuffer, place: Long, begin: Long): Pair<List<Frame>, Long> {
        val out = ArrayList<Frame>()
        var time = begin
        for ((kind, traf) in inside(moof)) {
            if (kind != "traf") continue
            val head = traf.child("tfhd")!!
            if (head.getInt(4) != track) continue
            val flags = head.getInt(0)
            var p = 8
            var base = place
            var duration = usualDuration
            var size = usualSize
            if (flags and 1 != 0) { base = head.getLong(p); p += 8 }
            if (flags and 2 != 0) p += 4
            if (flags and 8 != 0) { duration = head.getInt(p); p += 4 }
            if (flags and 16 != 0) size = head.getInt(p)
            traf.child("tfdt")?.let { time = if (it.get(0).toInt() == 1) it.getLong(4) else it.number(4) }
            var at = base
            for ((k, run) in inside(traf)) {
                if (k != "trun") continue
                val f = run.getInt(0)
                run.position(8)
                if (f and 1 != 0) at = base + run.int
                if (f and 4 != 0) run.int
                repeat(run.getInt(4)) {
                    val d = if (f and 0x100 != 0) run.int else duration
                    val s = if (f and 0x200 != 0) run.int else size
                    if (f and 0x400 != 0) run.int
                    if (f and 0x800 != 0) run.int
                    out += Frame(at, s, time * 1_000_000 / scale)
                    at += s
                    time += d
                }
            }
        }
        return out to time
    }
}
