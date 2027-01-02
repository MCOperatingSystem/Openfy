// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A song and how often it was played on YouTube. */
data class Played(val song: Song, val plays: Long)

/**
 * The real song, when [song] is somebody's copy of it; null when it's fine (or nobody can tell). Copies are seldom
 * called that ("The Spectre" by Ray-X, from "Workout Beats 2020"). What gives them away: the same name and length as a
 * song that is played very much more often. Two famous songs with the same name, or a famous cover, are both fine.
 */
fun Source.original(song: Song, patience: Long = 6000): Song? {
    val answer = checks.submit(Callable { realOne(song, versions(song.title.replace(Song.BRACKETS, " ").trim())) })
    // (it's only a check: without an answer the song is fine)
    return try { answer.get(patience, TimeUnit.MILLISECONDS) } catch (e: Exception) { answer.cancel(true); null }
}
private val checks = Executors.newCachedThreadPool { Thread(it, "check").apply { isDaemon = true } }

internal fun realOne(song: Song, all: List<Played>): Song? {
    val (own, others) = all.filter { it.song.name == song.name }.partition { sameArtist(it.song.artist, song.artist) }
    val plays = own.maxOfOrNull { it.plays } ?: 0
    val best = others.filter { it.song.pickable && !it.song.version }.maxByOrNull { it.plays } ?: return null
    if (plays >= KNOWN || best.plays < FAMOUS || best.plays < plays * 30) return null
    // (a long name is hardly ever the name of two songs)
    val close = (own.map { it.song.seconds } + song.seconds).any { kotlin.math.abs(it - best.song.seconds) <= maxOf(6.0, best.song.seconds * 0.03) }
    return if (close || own.isNotEmpty() && song.name.length >= 12) best.song.copy(genre = song.genre) else null
}

/** "Alan Walker, Au/Ra & Tomine Harket" and "Alan Walker". */
internal fun sameArtist(a: String, b: String): Boolean {
    fun all(s: String) = s.lowercase().split(Regex(",|&|\\s(x|vs\\.?|and|feat\\.?|ft\\.?|with)\\s")).map(Song::simple).filter { it.isNotEmpty() }
    val (x, y) = Song.simple(a) to Song.simple(b)
    return all(a).any { it in all(b) } || x.length > 3 && x in y || y.length > 3 && y in x
}

private const val KNOWN = 20_000_000L
private const val FAMOUS = 10_000_000L
