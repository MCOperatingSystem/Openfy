// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Plays one song at a time. */
class Player {
    /** What happens to one song, told on the player's own threads. */
    interface Listener {
        /** Sound is coming out, or it stopped (paused, waiting for the internet). */
        fun sounding(on: Boolean)
        fun ended()
        fun failed(e: Exception)
    }

    /** 0 to 1. */
    @Volatile var volume = 1f
    private val lock = ReentrantLock()
    private val change = lock.newCondition()
    private var paused = false
    private var now: Run? = null

    /** Plays from [start] (milliseconds) on; what played before stops. */
    fun play(start: Long, listener: Listener, open: () -> Decoder) = lock.withLock {
        now?.halt()
        now = Run(start, listener, open)
    }

    fun stop() = lock.withLock { now?.halt(); now = null }

    var playing: Boolean
        get() = lock.withLock { !paused }
        set(on) = lock.withLock { paused = !on; now?.output?.pause(paused); change.signalAll() }

    /** Milliseconds. */
    val position: Long get() = lock.withLock { now?.position ?: 0 }

    private class Piece(val pcm: ShortArray, val rate: Int, val channels: Int)

    /** One thread decodes up to 20 seconds ahead, another one plays that: a slow moment of the internet isn't heard. */
    private inner class Run(private val start: Long, private val listener: Listener, private val open: () -> Decoder) {
        @Volatile var output: Output? = null
        @Volatile private var over = false
        @Volatile private var failure: Exception? = null
        @Volatile private var decoded = false
        private val pieces = ArrayBlockingQueue<Piece>(900)
        private var on = false
        val position get() = start + (output?.played ?: 0)
        private val decoding = thread(isDaemon = true, name = "decoder") { decode() }
        private val playing = thread(isDaemon = true, name = "player", priority = Thread.MAX_PRIORITY) { play() }

        fun halt() = lock.withLock { over = true; decoding.interrupt(); output?.stop(); change.signalAll() }

        private fun sounding(value: Boolean) {
            if (on != value && !over) { on = value; listener.sounding(value) }
        }

        private fun decode() {
            try {
                open().use { decoder ->
                    decoder.decode(start * 1000) { pcm, n, rate, channels, _ ->
                        pieces.put(Piece(pcm.copyOf(n), rate, channels))
                        !over
                    }
                }
            } catch (e: Exception) { failure = e }
            decoded = true
        }

        private fun play() {
            try {
                while (!over) {
                    lock.withLock { while (paused && !over) { sounding(false); change.await(1, TimeUnit.SECONDS) } }
                    // (what was decoded is still played when the rest can't be had)
                    val piece = pieces.poll(100, TimeUnit.MILLISECONDS) ?: if (decoded && pieces.isEmpty()) break else {
                        if (output?.finished() != false) sounding(false)
                        continue
                    }
                    val out = output ?: Output.open(piece.rate, piece.channels).also { o -> lock.withLock { if (over) o.stop() else { output = o; o.pause(paused) } } }
                    if (over) break
                    out.write(piece.pcm, volume * volume)
                    sounding(true)
                }
                failure?.let { throw it }
                // (some sound cards never say that they're empty)
                val late = System.nanoTime() + 1_500_000_000
                output?.let { while (!over && !it.finished() && System.nanoTime() < late) Thread.sleep(20) }
                if (!over) listener.ended()
            } catch (e: Exception) {
                // (when it was stopped on purpose, things break off anywhere)
                if (!over) listener.failed(e)
            } finally {
                output?.stop()
            }
        }
    }
}

/** Where the sound goes. */
abstract class Output(private val rate: Int, private val channels: Int) {
    private var bytes = ByteArray(0)
    /** What was sent out, in moments (one sample of each channel). */
    @Volatile protected var sent = 0L
    protected abstract fun send(bytes: ByteArray, n: Int)
    protected abstract val waiting: Long
    abstract fun pause(on: Boolean)
    abstract fun stop()

    /** Milliseconds that came out of the speakers. */
    val played: Long get() = maxOf(0, sent - waiting) * 1000 / rate
    open fun finished() = waiting <= 0

    fun write(pcm: ShortArray, loud: Float) {
        val n = pcm.size
        if (bytes.size < 2 * n) bytes = ByteArray(2 * n)
        for (i in 0 until n) {
            val x = (pcm[i] * loud).toInt()
            bytes[2 * i] = x.toByte()
            bytes[2 * i + 1] = (x shr 8).toByte()
        }
        send(bytes, 2 * n)
        sent += n / channels
    }

    private class Java(rate: Int, channels: Int) : Output(rate, channels) {
        private val frame = 2 * channels
        private val line: SourceDataLine = AudioFormat(rate.toFloat(), 16, channels, true, false).let { format ->
            (AudioSystem.getLine(DataLine.Info(SourceDataLine::class.java, format)) as SourceDataLine).also { it.open(format, rate / 4 * frame) }
        }
        private var paused = false
        @Volatile private var closed = false

        override fun send(bytes: ByteArray, n: Int) {
            var at = 0
            while (at < n && !closed) {
                // (only as much as there is room for: a paused line would block for good)
                val room = minOf(line.available(), n - at) / frame * frame
                if (room == 0) { Thread.sleep(10); continue }
                at += line.write(bytes, at, room)
            }
        }
        override val waiting get() = if (closed) 0 else ((line.bufferSize - line.available()) / frame).toLong()
        @Synchronized override fun pause(on: Boolean) { paused = on; if (!closed) { if (on) line.stop() else line.start() } }
        @Synchronized override fun stop() { if (!closed) { closed = true; line.stop(); line.flush(); line.close() } }
    }

    /** Linux without ALSA's way to PulseAudio or PipeWire: their own small player program. */
    private class Pulse(rate: Int, channels: Int) : Output(rate, channels) {
        private val command = listOf("pacat", "--raw", "--format=s16le", "--rate=$rate", "--channels=$channels", "--latency-msec=100", "--client-name=Openfy")
        private var process: Process = ProcessBuilder(command).redirectErrorStream(true).start()
        private val delay = rate / 10L
        @Volatile private var last = System.nanoTime()
        private val moment = 1e9 / rate

        init { if (process.waitFor(150, TimeUnit.MILLISECONDS)) throw IOException("No PulseAudio or PipeWire") }
        override fun send(bytes: ByteArray, n: Int) {
            try {
                process.outputStream.write(bytes, 0, n)
                process.outputStream.flush()
            } catch (e: IOException) {
                // (a pause ends the program in the middle of a piece)
                if (!paused) throw e
            }
            last = System.nanoTime()
        }
        override val waiting get() = maxOf(0, delay - ((System.nanoTime() - last) / moment).toLong())
        @Volatile private var paused = false
        @Synchronized override fun pause(on: Boolean) {
            paused = on
            if (on) process.destroy() else if (!process.isAlive) process = ProcessBuilder(command).redirectErrorStream(true).start()
        }
        override fun stop() { process.destroy() }
    }

    /** Silence at the right speed, for computers that test the app and have no sound. */
    private class Silent(private val rate: Int, private val channels: Int) : Output(rate, channels) {
        private var until = 0L  // when all of it has "played"
        private var pausedAt = 0L
        override fun send(bytes: ByteArray, n: Int) {
            val now = System.nanoTime()
            until = maxOf(until, now) + n / (2 * channels) * 1_000_000_000L / rate
            while (until - System.nanoTime() > 200_000_000) Thread.sleep(5)
        }
        override val waiting get() = maxOf(0, (until - (if (pausedAt != 0L) pausedAt else System.nanoTime())) * rate / 1_000_000_000)
        override fun pause(on: Boolean) {
            if (on) pausedAt = System.nanoTime()
            else if (pausedAt != 0L) { if (until > pausedAt) until += System.nanoTime() - pausedAt; pausedAt = 0 }
        }
        override fun stop() { until = 0 }
    }

    companion object {
        fun open(rate: Int, channels: Int): Output {
            if (System.getProperty("openfy.silent") != null) return Silent(rate, channels)
            return try { Java(rate, channels) } catch (e: Exception) {
                if (Computer.kind != Computer.Kind.LINUX) throw NoSound(e)
                try { Pulse(rate, channels) } catch (e2: Exception) { throw NoSound(e) }
            }
        }
    }
}

/** This computer has nothing to play sound with. */
class NoSound(cause: Exception) : IOException("No speakers or headphones were found", cause)
