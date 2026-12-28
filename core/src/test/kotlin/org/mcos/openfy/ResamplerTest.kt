// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ResamplerTest {
    @Test fun `keeps the length and the tone`() {
        for ((rate, channels) in listOf(48000 to 2, 44100 to 2, 16000 to 1, 8000 to 1)) {
            val r = Resampler(3 * Sounds.RATE)
            val pcm = ShortArray(rate * 2 * channels) { (sin(2 * PI * 440 * (it / channels) / rate) * 16384).toInt().toShort() }
            for (at in pcm.indices step 1026) pcm.copyOfRange(at, minOf(at + 1026, pcm.size)).let { r.add(it, it.size, rate, channels) }
            assertEquals(2.0 * Sounds.RATE, r.count.toDouble(), 2.0)
            assertEquals(880.0, (1 until r.count).count { r.out[it - 1] < 0 && r.out[it] >= 0 }.toDouble(), 2.0)
            assertEquals(0.5f, r.out.maxOf { abs(it) }, 0.02f)
        }
    }
}
