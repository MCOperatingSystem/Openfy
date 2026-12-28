// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The sound of songs, read by their id ("openfy:ID"). What was read once stays on the phone (the
 * newest 500 MB), so playing, listening for the DJ and downloading use the internet only once.
 */
class SongSound(context: Context, private val source: Source) {
    private class Address(val url: String, val until: Long)
    private val addresses = ConcurrentHashMap<String, Address>()
    private val cache = SimpleCache(File(context.cacheDir, "songs"), LeastRecentlyUsedCacheEvictor(500L shl 20), StandaloneDatabaseProvider(context))

    /** [piece]: how much to ask for at once. Small pieces waste less when only some of a song is read. */
    fun factory(piece: Long = 1L shl 20): DataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory { FromTheWeb(piece) }
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private fun address(id: String): String {
        addresses[id]?.takeIf { it.until > System.currentTimeMillis() }?.let { return it.url }
        val url = try { source.audio(id) } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException(e) }
        addresses[id] = Address(url, System.currentTimeMillis() + 4 * 3600_000L)
        return url
    }

    /** Asks YouTube piece by piece: it sends whole files only as slowly as they play. */
    private inner class FromTheWeb(private val piece: Long) : DataSource {
        private val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(15000).setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true).createDataSource()
        private var spec: DataSpec? = null
        private var at = 0L
        private var end = 0L
        private var pieceEnd = 0L

        override fun addTransferListener(listener: TransferListener) = http.addTransferListener(listener)
        override fun getUri(): Uri? = spec?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = http.responseHeaders

        override fun open(dataSpec: DataSpec): Long {
            spec = dataSpec
            at = dataSpec.position
            end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else at + dataSpec.length
            openPiece()
            return end - at
        }

        private fun openPiece() {
            val id = spec!!.uri.schemeSpecificPart
            val want = minOf(piece, end - at)
            fun ask() = http.open(DataSpec.Builder().setUri(address(id)).setPosition(at).setLength(want).build())
            val got = try {
                ask()
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                http.close()
                if (e.responseCode == 416) throw androidx.media3.datasource.DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                // the address is too old: ask for a new one, once
                addresses.remove(id)
                ask()
            }
            // "bytes 0-1048575/3456789": the last number is the whole size
            val whole = http.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", true) }?.value?.firstOrNull()
                ?.substringAfterLast('/')?.toLongOrNull()
            if (whole != null) end = minOf(end, whole)
            else if (end == Long.MAX_VALUE) end = at + got
            pieceEnd = minOf(at + want, end)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (at >= end) return C.RESULT_END_OF_INPUT
            if (at >= pieceEnd) { http.close(); openPiece() }
            val n = http.read(buffer, offset, minOf(length.toLong(), pieceEnd - at).toInt())
            if (n == C.RESULT_END_OF_INPUT) throw IOException("The connection was cut off")
            at += n
            return n
        }

        override fun close() { spec = null; http.close() }
    }
}

/** The name the player and the cache know a song by. */
fun songUri(id: String): Uri = Uri.fromParts("openfy", id, null)
