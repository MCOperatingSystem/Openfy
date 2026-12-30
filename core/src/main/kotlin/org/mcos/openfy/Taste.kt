// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.util.Random
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/** What is known about one song: how much it was liked (-1 to 1) and how sure that is. */
class Opinion(val song: Song, val liked: Double, val weight: Double)

/**
 * The part of the DJ that learns: a Bayesian linear model from how a song sounds (and the genre it
 * was found under) to how much this person likes it. It learns on the phone in a moment, works from
 * the first song on, and knows how unsure it is, which is what lets the DJ try new things sensibly.
 */
class Taste(opinions: List<Opinion>, private val sounds: Map<String, FloatArray>) {
    private val n = 1 + Sounds.SIZE + Genres.ALL.size
    private val chol: Array<DoubleArray>  // the lower triangle L of A = L·Lᵀ
    private val mean: DoubleArray
    private val genreSound: Map<String?, FloatArray>
    private val artists: Map<String, Double>
    private val near: List<FloatArray>  // how the songs they said something about sound
    private val weights: DoubleArray
    private val rest: DoubleArray  // how much more they liked each than the rest of this explains
    private val reach: Double
    val songs = opinions.size

    init {
        // a song that hasn't been heard is imagined as the average of its genre, or of everything
        val known = opinions.mapNotNull { o -> sounds[o.song.id]?.let { o.song.genre to it } }
        genreSound = known.groupBy({ it.first }, { it.second }).filterKeys { it != null }.mapValues { average(it.value) } +
            (null to if (known.isEmpty()) FloatArray(Sounds.SIZE) else average(known.map { it.second }))

        val a = Array(n) { i -> DoubleArray(n).also { it[i] = if (i == 0) 1.0 else RIDGE } }
        val b = DoubleArray(n)
        for (o in opinions) {
            val x = features(o.song)
            for (i in 0 until n) {
                val wx = o.weight * x[i]
                if (wx == 0.0) continue
                b[i] += wx * o.liked
                for (j in 0..i) a[i][j] += wx * x[j]
            }
        }
        chol = cholesky(a)
        mean = backward(forward(b))
        // what the sound doesn't explain belongs to the artist (carefully: one song says little)
        artists = opinions.groupBy { artist(it.song) }.mapValues { (_, all) ->
            all.sumOf { it.weight * (it.liked - dot(mean, features(it.song))) } / (all.sumOf { it.weight } + 1.0)
        }
        // and what's still unexplained belongs to the songs that sound like it: there is pop they love and pop they hate
        val heard = opinions.filter { it.song.id in sounds }
        near = heard.map { sounds.getValue(it.song.id) }
        weights = DoubleArray(near.size) { heard[it].weight }
        rest = DoubleArray(near.size) { i -> heard[i].let { it.liked - dot(mean, features(it.song)) - (artists[artist(it.song)] ?: 0.0) } }
        val random = Random(1)
        reach = if (near.size < 2) 1.0 else (1..200).map { apart(near[random.nextInt(near.size)], near[random.nextInt(near.size)]) }.average() * REACH * (100.0 / near.size).pow(0.25) + 1e-6
    }

    private fun artist(song: Song) = song.artist.lowercase().trim()

    private fun features(song: Song): DoubleArray {
        val sound = sounds[song.id] ?: genreSound[song.genre] ?: genreSound.getValue(null)
        val x = DoubleArray(n)
        x[0] = 1.0
        for (i in sound.indices) x[1 + i] = sound[i].toDouble()
        val g = Genres.ALL.indexOfFirst { it.name == song.genre }
        if (g >= 0) x[1 + Sounds.SIZE + g] = GENRE
        return x
    }

    /** What they thought of the songs that sound most like this one, next to what [mean] says. */
    private fun alike(song: Song): Double {
        val sound = sounds[song.id] ?: return 0.0
        var sum = 0.0
        var weight = 0.0
        for (i in near.indices) {
            val k = exp(-apart(near[i], sound) / reach) * weights[i]
            sum += k * rest[i]
            weight += k
        }
        return sum / (weight + 0.3)
    }

    /** How much they'd like this song, about -1 to 1. */
    fun guess(song: Song): Double = dot(mean, features(song)) + (artists[artist(song)] ?: 0.0) + alike(song)

    /** How unsure [guess] is. */
    fun doubt(song: Song): Double = forward(features(song)).let { sqrt(dot(it, it)) * NOISE }

    /** One believable version of this taste (Thompson sampling): scoring with it tries new music when unsure, less so with less [daring]. */
    fun imagine(random: Random, daring: Double = 1.0): (Song) -> Double {
        val z = backward(DoubleArray(n) { random.nextGaussian() * NOISE * daring })
        val w = DoubleArray(n) { mean[it] + z[it] }
        return { song -> dot(w, features(song)) + (artists[artist(song)] ?: 0.0) + alike(song) }
    }

    /** The words for what they like most (or least), from what was heard in their songs. */
    fun words(most: Boolean, count: Int = 5): List<String> {
        if (songs < 5) return emptyList()
        val average = genreSound.getValue(null)
        val scores = Sounds.WORDS.map { (i, word) -> word to mean[1 + i] * (0.1 + average[i]) } +
            Genres.ALL.withIndex().filter { it.value.sound == null }.map { (g, it) -> it.name to mean[1 + Sounds.SIZE + g] * 0.1 }
        return scores.filter { if (most) it.second > 1e-3 else it.second < -1e-3 }
            .sortedBy { if (most) -it.second else it.second }.take(count).map { it.first }
    }

    private fun forward(b: DoubleArray): DoubleArray {
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var s = b[i]
            for (k in 0 until i) s -= chol[i][k] * y[k]
            y[i] = s / chol[i][i]
        }
        return y
    }

    private fun backward(y: DoubleArray): DoubleArray {
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var s = y[i]
            for (k in i + 1 until n) s -= chol[k][i] * x[k]
            x[i] = s / chol[i][i]
        }
        return x
    }

    private companion object {
        const val RIDGE = 2.0
        const val GENRE = 0.7
        const val NOISE = 0.5
        const val REACH = 0.13  // (of 100 songs; the more it knows, the finer the differences)

        fun apart(a: FloatArray, b: FloatArray): Double {
            var s = 0f
            for (i in a.indices) { val d = a[i] - b[i]; s += d * d }
            return s.toDouble()
        }

        fun dot(a: DoubleArray, b: DoubleArray): Double {
            var s = 0.0
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        fun average(all: List<FloatArray>) = FloatArray(Sounds.SIZE) { i -> (all.sumOf { it[i].toDouble() } / all.size).toFloat() }

        fun cholesky(a: Array<DoubleArray>): Array<DoubleArray> {
            for (i in a.indices) for (j in 0..i) {
                var s = a[i][j]
                for (k in 0 until j) s -= a[i][k] * a[j][k]
                a[i][j] = if (i == j) sqrt(s) else s / a[j][j]
            }
            return a
        }
    }
}
