// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SteadyTest {
    @Test fun `asks again until there is an answer`() {
        val asked = AtomicInteger()
        assertEquals("yes", steadily(pause = 1) { if (asked.incrementAndGet() < 3) throw IOException("no") else "yes" })
        assertEquals(3, asked.get())
    }

    @Test fun `gives up with the reason`() {
        val asked = AtomicInteger()
        val e = assertThrows(IOException::class.java) { steadily<String>(pause = 1) { throw IOException("no ${asked.incrementAndGet()}") } }
        assertEquals("no 4", e.message)
    }

    @Test fun `doesn't ask again when that can't help`() {
        val asked = AtomicInteger()
        assertThrows(IOException::class.java) { steadily<String>(hopeless = { true }) { asked.incrementAndGet(); throw IOException() } }
        assertEquals(1, asked.get())
    }

    @Test fun `asks a second time when the first answer is slow, and never more at once`() {
        val asked = AtomicInteger()
        val start = System.nanoTime()
        assertEquals(2, steadily(slow = 100) { asked.incrementAndGet().also { if (it == 1) Thread.sleep(5000) } })
        assertTrue((System.nanoTime() - start) / 1e6 < 2000)
        val both = AtomicInteger()
        steadily(slow = 20) { both.incrementAndGet(); Thread.sleep(400) }
        assertEquals(2, both.get())
        assertEquals("quick", steadily(slow = 200) { asked.set(9); "quick" })
    }
}
