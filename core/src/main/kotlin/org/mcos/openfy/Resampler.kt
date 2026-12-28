// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

/** Makes any sound into what the listening AI wants: one channel, [Sounds.RATE] a second, -1 to 1. */
class Resampler(most: Int) {
    val out = FloatArray(most)
    var count = 0
        private set
    private var sum = 0.0
    private var filled = 0.0

    /** [n] samples (all channels counted). Each new sample is the average of the old ones it covers. */
    fun add(pcm: ShortArray, n: Int, rate: Int, channels: Int) {
        val step = rate.toDouble() / Sounds.RATE
        for (f in 0 until n / channels) {
            if (count == out.size) return
            var s = 0
            for (c in 0 until channels) s += pcm[f * channels + c]
            val x = s / (channels * 32768.0)
            var left = 1.0
            while (left > 0 && count < out.size) {
                val take = minOf(left, step - filled)
                sum += x * take
                filled += take
                left -= take
                if (filled >= step - 1e-9) {
                    out[count++] = (sum / step).toFloat()
                    sum = 0.0
                    filled = 0.0
                }
            }
        }
    }
}
