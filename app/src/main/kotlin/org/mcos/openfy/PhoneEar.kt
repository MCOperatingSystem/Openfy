// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.channels.FileChannel

/**
 * Listens to three moments of a song with YAMNet, a 4 MB AI by Google that runs on the phone and
 * knows genres, instruments and moods.
 */
class PhoneEar(private val app: App) : Ear {
    private val ai by lazy {
        val file = app.assets.openFd("yamnet.tflite")
        val model = FileInputStream(file.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength) }
        Interpreter(model, Interpreter.Options().setNumThreads(2))
    }

    /** For choosing what to play: on mobile data only when the person allowed it. */
    override fun listen(song: Song): FloatArray? = if (app.mayListenAhead) hear(song) else null

    /** For songs that are played anyway (most of what's read is on the phone already then). */
    fun hear(song: Song): FloatArray? {
        val start = System.currentTimeMillis()
        var thinking = 0L
        var resampling = 0L
        var reading = ""
        val scores = ArrayList<FloatArray>()
        Decoder(app.sound.factory(128L shl 10), song.id).use { decoder ->
            for (part in listOf(0.2, 0.45, 0.7)) {
                val samples = Resampler(6 * Sounds.RATE)
                decoder.decode((song.seconds * part * 1e6).toLong(), 6_000_000) { pcm, n, rate, channels, _ ->
                    val before = System.nanoTime()
                    samples.add(pcm, n, rate, channels)
                    resampling += System.nanoTime() - before
                }
                for (w in 0 until samples.count / Sounds.WINDOW) {
                    val before = System.nanoTime()
                    val out = Array(1) { FloatArray(Sounds.CLASSES) }
                    synchronized(this) { ai.run(samples.out.copyOfRange(w * Sounds.WINDOW, (w + 1) * Sounds.WINDOW), out) }
                    thinking += System.nanoTime() - before
                    scores.add(out[0])
                }
            }
            reading = "${decoder.reading}, ${decoder.steps}"
        }
        Log.i("Openfy", "Listened to ${song.id} in ${System.currentTimeMillis() - start} ms (${thinking / 1_000_000} ms thinking, ${resampling / 1_000_000} ms resampling, $reading)")
        return if (scores.isEmpty()) null else Sounds.of(scores)
    }
}
