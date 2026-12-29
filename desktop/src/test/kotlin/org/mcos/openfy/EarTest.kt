// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class EarTest {
    /** The expected numbers are TensorFlow Lite's own, for the same four sounds. */
    @Test fun `hears the same as TensorFlow Lite`() {
        val yamnet = Yamnet(javaClass.getResource("/yamnet.tflite")!!.readBytes())
        val expected = javaClass.getResource("/yamnet-expected.txt")!!.readText().trim().lines().map { java.util.Base64.getDecoder().decode(it) }
        var r = 12345L
        val sounds = listOf<(Double) -> Double>(
            { t -> 0.5 * sin(2 * PI * 440 * t) },
            { t -> 0.3 * sin(2 * PI * 110 * t) * exp(-3 * (t * 4 % 1)) + 0.2 * sin(2 * PI * (200 + 3000 * t) * t) },
            { 0.0 },
            { t -> r = (r * 1103515245 + 12345) and 0x7fffffff; (r / 1073741824.0 - 1) * exp(-8 * (t * 3 % 1)) * 0.6 })
        for ((sound, want) in sounds.zip(expected)) {
            val got = yamnet.listen(FloatArray(Sounds.WINDOW) { sound(it / 16000.0).toFloat() })
            val worst = got.indices.maxOf { abs(got[it] - (want[it].toInt() and 255) / 256f) }
            println("furthest off: $worst")
            assertTrue("$worst", worst < 0.06)
        }
        val start = System.nanoTime()
        repeat(20) { yamnet.listen(FloatArray(Sounds.WINDOW)) }
        println("one window takes ${(System.nanoTime() - start) / 20_000_000} ms")
    }
}
