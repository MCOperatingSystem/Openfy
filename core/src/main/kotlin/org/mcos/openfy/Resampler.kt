// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

/** Makes any sound into what the listening AI wants: one channel, [Sounds.RATE] a second, -1 to 1. */
class Resampler(most: Int) {
    val out = FloatArray(most)
    var count = 0
        private set
    private var sum = 0f
    private var room = 0f  // how much of the next sample is still empty, in old samples

    /** [n] samples (all channels counted). Each new sample is the average of the old ones it covers. */
    fun add(pcm: ShortArray, n: Int, rate: Int, channels: Int) {
        // (this runs a million times for a song: everything it touches is a local variable)
        val out = out
        val step = rate.toFloat() / Sounds.RATE
        val scale = 1f / (channels * 32768f * step)
        var count = count
        var sum = sum
        var room = if (room <= 0f) step else room
        var i = 0
        while (i + channels <= n && count < out.size) {
            var x = pcm[i].toInt()
            for (c in 1 until channels) x += pcm[i + c]
            i += channels
            var left = 1f
            while (left >= room && count < out.size) {
                out[count++] = (sum + x * room) * scale
                left -= room
                sum = 0f
                room = step
            }
            sum += x * left
            room -= left
        }
        this.count = count
        this.sum = sum
        this.room = room
    }
}
