// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Runs yamnet.tflite, the small AI that listens to music, in plain Kotlin: TensorFlow Lite has no
 * version for every computer. The file is a list of steps, and this knows the kinds of steps it has.
 */
class Yamnet(model: ByteArray) {
    private val b: ByteBuffer = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN)

    // -- reading the file (a "flatbuffer": tables whose fields may be missing)
    private fun field(table: Int, n: Int): Int {
        val list = table - b.getInt(table)
        val o = if (4 + 2 * n < b.getShort(list)) b.getShort(list + 4 + 2 * n).toInt() else 0
        return if (o == 0) 0 else table + o
    }
    private fun follow(at: Int) = at + b.getInt(at)
    private fun tables(table: Int, n: Int): List<Int> = field(table, n).let { f ->
        if (f == 0) emptyList() else follow(f).let { v -> List(b.getInt(v)) { follow(v + 4 + 4 * it) } }
    }
    private fun ints(table: Int, n: Int): IntArray = field(table, n).let { f ->
        if (f == 0) IntArray(0) else follow(f).let { v -> IntArray(b.getInt(v)) { b.getInt(v + 4 + 4 * it) } }
    }

    /** What's known about a value that goes from step to step. */
    private inner class Tensor(table: Int, buffers: List<Int>) {
        val shape = ints(table, 0)
        /** (quantized numbers: real = (number - zero) * scale) */
        val scales: FloatArray
        val zero: Int
        private val data = field(buffers[b.getInt(field(table, 2))], 0).let { if (it == 0) 0 else follow(it) }

        init {
            val q = field(table, 4).let { if (it == 0) 0 else follow(it) }
            val s = if (q == 0) 0 else field(q, 2)
            scales = if (s == 0) FloatArray(0) else follow(s).let { v -> FloatArray(b.getInt(v)) { b.getFloat(v + 4 + 4 * it) } }
            val z = if (q == 0) 0 else field(q, 3)
            zero = if (z == 0) 0 else b.getLong(follow(z) + 4).toInt()
        }
        val scale get() = scales[0]
        val floats by lazy { FloatArray(b.getInt(data) / 4) { b.getFloat(data + 4 + 4 * it) } }
        val numbers by lazy { IntArray(b.getInt(data) / 4) { b.getInt(data + 4 + 4 * it) } }
        val bytes by lazy { ByteArray(b.getInt(data)) { b.get(data + 4 + it) } }
    }

    private fun interface Step { fun run(x: ByteArray): ByteArray }

    private val steps = ArrayList<Step>()
    private val window: FloatArray
    private val mel: FloatArray
    private val melPlus: FloatArray
    private val quiet: Tensor

    init {
        val root = b.getInt(0)
        val codes = tables(root, 1).map { t -> maxOf(field(t, 0).let { if (it == 0) 0 else b.get(it).toInt() }, field(t, 3).let { if (it == 0) 0 else b.getInt(it) }) }
        val graph = tables(root, 2).single()
        val buffers = tables(root, 4)
        val tensors = tables(graph, 0).map { Tensor(it, buffers) }
        var window: FloatArray? = null
        var mel: Tensor? = null
        var melPlus: FloatArray? = null
        var quiet: Tensor? = null
        for (op in tables(graph, 3)) {
            val from = ints(op, 1).map { tensors[it] }
            val to = tensors[ints(op, 2)[0]]
            val how = field(op, 4).let { if (it == 0) 0 else follow(it) }
            fun option(n: Int, usual: Int) = field(how, n).let { if (it == 0) usual else b.getInt(it) }
            when (codes[field(op, 0).let { if (it == 0) 0 else b.getInt(it) }]) {
                MUL -> window = from[1].floats
                QUANTIZE -> quiet = to
                CONV -> steps += conv(from[0], from[1], from[2], to, option(2, 1), option(1, 1))
                DEPTHWISE -> steps += depthwise(from[0], from[1], from[2], to, option(2, 1), option(1, 1))
                MEAN -> steps += mean(from[0], to)
                FULLY -> if (quiet == null) { mel = from[1]; melPlus = from[2].floats } else steps += conv(from[0], from[1], from[2], to, 1, 1)
                LOGISTIC -> steps += logistic(from[0], to)
                // (the ones that only cut the sound into pieces or change shapes are in [spectrogram])
                STRIDED_SLICE, RESHAPE, GATHER, PAD, RFFT, COMPLEX_ABS, LOG, SPLIT, DEQUANTIZE -> {}
                else -> error("unknown step in the listening AI")
            }
        }
        this.window = window!!
        this.mel = mel!!.floats
        this.melPlus = melPlus!!
        this.quiet = quiet!!
    }

    /** How much of each of the 521 classes is in one window (15600 samples at 16 kHz). */
    fun listen(sound: FloatArray): FloatArray {
        var x = spectrogram(sound)
        for (s in steps) x = s.run(x)
        return FloatArray(x.size) { (x[it] + 128) / 256f }
    }

    /** 96 moments, each with the loudness of 64 tones. */
    private fun spectrogram(sound: FloatArray): ByteArray {
        val out = ByteArray(96 * 64)
        val re = FloatArray(512)
        val im = FloatArray(512)
        val loud = FloatArray(257)
        for (t in 0 until 96) {
            re.fill(0f); im.fill(0f)
            for (i in 0 until 400) re[i] = sound[t * 160 + i] * window[i]
            fft(re, im)
            for (i in 0..256) loud[i] = sqrt(re[i] * re[i] + im[i] * im[i])
            for (m in 0 until 64) {
                var sum = melPlus[m]
                for (i in 0..256) sum += loud[i] * mel[m * 257 + i]
                out[t * 64 + m] = ((ln(sum) / quiet.scale).roundToInt() + quiet.zero).coerceIn(-128, 127).toByte()
            }
        }
        return out
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        for (i in 0 until n) { val j = TURN[i]; if (j > i) { val x = re[i]; re[i] = re[j]; re[j] = x } }
        var half = 1
        while (half < n) {
            val step = n / (2 * half)
            for (start in 0 until n step 2 * half) for (k in 0 until half) {
                val a = start + k
                val c = a + half
                val wr = COS[k * step]; val wi = SIN[k * step]
                val xr = re[c] * wr - im[c] * wi
                val xi = re[c] * wi + im[c] * wr
                re[c] = re[a] - xr; im[c] = im[a] - xi
                re[a] += xr; im[a] += xi
            }
            half *= 2
        }
    }

    /** ("same" padding, as TensorFlow does it) */
    private fun before(size: Int, kernel: Int, stride: Int) = maxOf(0, ((size + stride - 1) / stride - 1) * stride + kernel - size) / 2

    private fun factors(from: Tensor, weights: Tensor, to: Tensor, n: Int) =
        FloatArray(n) { from.scale * weights.scales[if (weights.scales.size == 1) 0 else it] / to.scale }

    private fun conv(from: Tensor, weights: Tensor, plus: Tensor, to: Tensor, strideH: Int, strideW: Int): Step {
        val flat = weights.shape.size == 2
        val outs = weights.shape[0]
        val kh = if (flat) 1 else weights.shape[1]
        val kw = if (flat) 1 else weights.shape[2]
        val ins = weights.shape.last()
        val h = if (flat) 1 else from.shape[1]
        val w = if (flat) 1 else from.shape[2]
        val factor = factors(from, weights, to, outs)
        val k = weights.bytes; val bias = plus.numbers; val zi = from.zero; val zo = to.zero
        val oh = (h + strideH - 1) / strideH; val ow = (w + strideW - 1) / strideW
        val top = before(h, kh, strideH); val left = before(w, kw, strideW)
        // (the steps' numbers can only stand for 0 to 6, so their "no less than 0, no more than 6" comes by itself)
        return Step { x ->
            val out = ByteArray(oh * ow * outs)
            for (oy in 0 until oh) for (ox in 0 until ow) for (o in 0 until outs) {
                var sum = bias[o]
                for (ky in 0 until kh) {
                    val y = oy * strideH - top + ky
                    if (y !in 0 until h) continue
                    for (kx in 0 until kw) {
                        val xx = ox * strideW - left + kx
                        if (xx !in 0 until w) continue
                        sum += dot(x, (y * w + xx) * ins, k, ((o * kh + ky) * kw + kx) * ins, ins, zi)
                    }
                }
                out[(oy * ow + ox) * outs + o] = ((sum * factor[o]).roundToInt() + zo).coerceIn(-128, 127).toByte()
            }
            out
        }
    }

    private fun dot(x: ByteArray, a: Int, k: ByteArray, c: Int, n: Int, zero: Int): Int {
        var sum = 0
        for (i in 0 until n) sum += (x[a + i] - zero) * k[c + i]
        return sum
    }

    private fun depthwise(from: Tensor, weights: Tensor, plus: Tensor, to: Tensor, strideH: Int, strideW: Int): Step {
        val (_, kh, kw, n) = weights.shape.toList()
        val h = from.shape[1]; val w = from.shape[2]
        val factor = factors(from, weights, to, n)
        val k = weights.bytes; val bias = plus.numbers; val zi = from.zero; val zo = to.zero
        val oh = (h + strideH - 1) / strideH; val ow = (w + strideW - 1) / strideW
        val top = before(h, kh, strideH); val left = before(w, kw, strideW)
        return Step { x ->
            val out = ByteArray(oh * ow * n)
            val sum = IntArray(n)
            for (oy in 0 until oh) for (ox in 0 until ow) {
                bias.copyInto(sum)
                for (ky in 0 until kh) for (kx in 0 until kw) {
                    val y = oy * strideH - top + ky
                    val xx = ox * strideW - left + kx
                    if (y !in 0 until h || xx !in 0 until w) continue
                    val a = (y * w + xx) * n
                    val c = (ky * kw + kx) * n
                    for (i in 0 until n) sum[i] += (x[a + i] - zi) * k[c + i]
                }
                val o = (oy * ow + ox) * n
                for (i in 0 until n) out[o + i] = ((sum[i] * factor[i]).roundToInt() + zo).coerceIn(-128, 127).toByte()
            }
            out
        }
    }

    private fun mean(from: Tensor, to: Tensor): Step {
        val places = from.shape[1] * from.shape[2]
        val n = from.shape[3]
        return Step { x ->
            ByteArray(n) { i ->
                var sum = 0
                for (p in 0 until places) sum += x[p * n + i] - from.zero
                ((sum * from.scale / places / to.scale).roundToInt() + to.zero).coerceIn(-128, 127).toByte()
            }
        }
    }

    private fun logistic(from: Tensor, to: Tensor) = Step { x ->
        ByteArray(x.size) { ((1 / (1 + exp(-(x[it] - from.zero) * from.scale)) / to.scale).roundToInt() + to.zero).coerceIn(-128, 127).toByte() }
    }

    private companion object {
        const val CONV = 3; const val DEPTHWISE = 4; const val DEQUANTIZE = 6; const val FULLY = 9; const val LOGISTIC = 14; const val MUL = 18
        const val RESHAPE = 22; const val PAD = 34; const val GATHER = 36; const val MEAN = 40; const val STRIDED_SLICE = 45; const val SPLIT = 49
        const val LOG = 73; const val COMPLEX_ABS = 135; const val RFFT = 131; const val QUANTIZE = 114
        val TURN = IntArray(512) { Integer.reverse(it) ushr 23 }
        val COS = FloatArray(256) { cos(-2 * Math.PI * it / 512).toFloat() }
        val SIN = FloatArray(256) { sin(-2 * Math.PI * it / 512).toFloat() }
    }
}
