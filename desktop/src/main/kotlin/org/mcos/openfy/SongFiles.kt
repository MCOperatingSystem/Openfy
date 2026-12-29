// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap

/** Something that can be read from anywhere in it. */
interface Bytes : AutoCloseable {
    val size: Long
    /** Fills [into] from [at] on; gives back how many bytes there were (fewer only at the end). */
    fun read(at: Long, into: ByteArray, length: Int = into.size): Int
}

/**
 * The sound of songs, read by their id. What was read once stays on the computer (the newest 1 GB),
 * so playing, listening for the DJ and downloading use the internet only once.
 */
class SongFiles(private val folder: File, private val source: Source) {
    private class Address(val url: String, val until: Long)
    private val addresses = ConcurrentHashMap<String, Address>()
    private val open = HashMap<String, Cached>()

    init { folder.mkdirs() }

    /** [piece]: how much to ask for at once. Small pieces waste less when only some of a song is read. */
    fun open(id: String, piece: Int = 1 shl 20): Bytes = synchronized(open) {
        val file = open.getOrPut(id) { tidy(); Cached(id) }
        file.users++
        object : Bytes {
            private var closed = false
            override val size get() = file.size()
            override fun read(at: Long, into: ByteArray, length: Int) = file.read(at, into, length, piece)
            override fun close(): Unit = synchronized(open) {
                if (!closed) {
                    closed = true
                    if (--file.users == 0) { open.remove(id); file.close() }
                }
            }
        }
    }

    /** The oldest songs make room. */
    private fun tidy() {
        val all = folder.listFiles { f -> f.name.endsWith(".song") }.orEmpty().sortedByDescending { it.lastModified() }
        var sum = 0L
        for (f in all) {
            sum += f.length()
            if (sum > MOST && f.name.removeSuffix(".song") !in open) { f.delete(); File(f.path + ".parts").delete() }
        }
    }

    private fun address(id: String): String {
        addresses[id]?.takeIf { it.until > System.currentTimeMillis() }?.let { return it.url }
        val url = try { source.audio(id) } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException(e) }
        addresses[id] = Address(url, System.currentTimeMillis() + 4 * 3600_000L)
        return url
    }

    /** One song's file, with holes where nothing was read yet. ".parts" knows which blocks are there, and the whole size. */
    private inner class Cached(private val id: String) {
        var users = 0
        private val path = File(folder, "$id.song")
        private val parts = File(path.path + ".parts")
        private var whole = -1L
        private var have = BitSet()
        private val file: RandomAccessFile

        init {
            try {
                if (path.exists()) parts.readText().split(" ").let { (size, blocks) ->
                    whole = size.toLong()
                    have = BitSet.valueOf(java.util.Base64.getDecoder().decode(blocks))
                }
            } catch (e: Exception) { whole = -1; have = BitSet() }
            file = RandomAccessFile(path, "rw")
            if (whole < 0) file.setLength(0)
            path.setLastModified(System.currentTimeMillis())
        }

        @Synchronized fun size(): Long {
            if (whole < 0) fetch(0, 128 shl 10)
            return whole
        }

        @Synchronized fun read(at: Long, into: ByteArray, length: Int, piece: Int): Int {
            val n = minOf(length.toLong(), size() - at).toInt()
            if (n <= 0) return 0
            var block = (at / BLOCK).toInt()
            while (block * BLOCK < at + n) {
                if (!have[block]) fetch(block * BLOCK, piece)
                block++
            }
            file.seek(at)
            file.readFully(into, 0, n)
            return n
        }

        /** Asks YouTube piece by piece: it sends whole files only as slowly as they play. */
        private fun fetch(from: Long, piece: Int) {
            // (not further than the next part that's there already)
            val next = have.nextSetBit((from / BLOCK).toInt()).let { if (it < 0) Long.MAX_VALUE else it * BLOCK }
            val to = minOf(from + maxOf(piece, BLOCK.toInt()), next, if (whole < 0) Long.MAX_VALUE else whole)
            val bytes = try { ask(from, to) } catch (e: Refused) {
                // the address is too old: ask for a new one, once
                addresses.remove(id)
                ask(from, to)
            }
            file.seek(from)
            file.write(bytes)
            val end = from + bytes.size
            have.set((from / BLOCK).toInt(), (if (end == whole) (end + BLOCK - 1) / BLOCK else end / BLOCK).toInt())
            parts.writeText("$whole ${java.util.Base64.getEncoder().encodeToString(have.toByteArray())}")
        }

        private fun ask(from: Long, to: Long): ByteArray {
            val c = URL(address(id)).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.setRequestProperty("Range", "bytes=$from-${to - 1}")
                val code = c.responseCode
                if (code >= 400) throw Refused(code)
                if (code != 206) throw IOException("YouTube sent no piece of the song ($code)")
                // "bytes 0-1048575/3456789": the last number is the whole size
                whole = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: throw IOException("YouTube didn't say how long the song is")
                val want = (minOf(to, whole) - from).toInt()
                val bytes = c.inputStream.use { it.readNBytes(want) }
                if (bytes.size < want) throw IOException("The connection was cut off")
                return bytes
            } finally {
                c.disconnect()
            }
        }

        fun close() = file.close()
    }

    private class Refused(code: Int) : IOException("YouTube refused the song ($code)")

    private companion object {
        const val MOST = 1L shl 30
        const val BLOCK = 64L shl 10
    }
}
