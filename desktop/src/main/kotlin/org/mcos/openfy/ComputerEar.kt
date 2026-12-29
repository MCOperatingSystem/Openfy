// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

/** Listens to three moments of a song with [Yamnet], which knows genres, instruments and moods. */
class ComputerEar(private val files: SongFiles) : Ear {
    private val ai by lazy { Yamnet(ComputerEar::class.java.getResource("/yamnet.tflite")!!.readBytes()) }

    override fun listen(song: Song): FloatArray? {
        val scores = ArrayList<FloatArray>()
        AacDecoder(files.open(song.id, 128 shl 10)).use { decoder ->
            for (part in listOf(0.2, 0.45, 0.7)) {
                val samples = Resampler(6 * Sounds.RATE)
                decoder.decode((song.seconds * part * 1e6).toLong()) { pcm, n, rate, channels, _ ->
                    samples.add(pcm, n, rate, channels)
                    samples.count < samples.out.size
                }
                for (w in 0 until samples.count / Sounds.WINDOW) scores.add(ai.listen(samples.out.copyOfRange(w * Sounds.WINDOW, (w + 1) * Sounds.WINDOW)))
            }
        }
        return if (scores.isEmpty()) null else Sounds.of(scores)
    }
}
