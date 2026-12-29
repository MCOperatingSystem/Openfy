// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A connection between two devices that sends one JSON object at a time: open at first, encrypted after [secure]. */
internal class Wire(private val socket: Socket) : Closeable {
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output = DataOutputStream(socket.getOutputStream().buffered())
    private var mine: Lock? = null
    private var theirs: Lock? = null

    init { socket.tcpNoDelay = true; patience(15_000) }

    /** How long the other one may take to say something. */
    fun patience(ms: Int) { socket.soTimeout = ms }

    @Synchronized fun send(message: JSONObject) {
        val lock = mine
        val plain = message.toString().toByteArray()
        val out = if (lock == null) plain else lock.close(ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(plain) } }.toByteArray())
        output.writeInt(out.size)
        output.write(out)
        output.flush()
    }

    fun receive(): JSONObject {
        val lock = theirs
        val size = input.readInt()
        // (nobody unknown gets to fill the memory)
        if (size !in 1..(if (lock == null) 4096 else 64 shl 20)) throw IOException("A message of $size bytes")
        val got = ByteArray(size).also(input::readFully)
        val plain = if (lock == null) got else GZIPInputStream(ByteArrayInputStream(lock.open(got))).use { zip ->
            val out = ByteArrayOutputStream()
            val part = ByteArray(1 shl 16)
            while (true) { val n = zip.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > 256 shl 20) throw IOException("Too much") }
            out.toByteArray()
        }
        return JSONObject(String(plain))
    }

    /** From now on only somebody with the same [key] understands this, or can say anything. [fresh]: made for this connection by both. */
    fun secure(key: ByteArray, fresh: ByteArray, caller: Boolean) {
        val (a, b) = listOf("caller", "called").map { Lock(Secrets.mac(key, it.toByteArray(), fresh)) }
        mine = if (caller) a else b
        theirs = if (caller) b else a
    }

    override fun close() = socket.close()

    /** AES-256-GCM with a count, so that no message can be changed, repeated or left out. */
    private class Lock(key: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private var count = 0L
        private fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(count++).array())) }
        fun close(plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE).doFinal(plain)
        fun open(closed: ByteArray): ByteArray = cipher(Cipher.DECRYPT_MODE).doFinal(closed)
    }
}

/**
 * How two devices that never met agree on a key: each makes a pair of keys, and both show a number made from everything
 * that was said. Somebody in between would have to use other keys, and then the numbers differ. The caller promises its
 * key and nonce (by their hash) before it sees the other's, so nobody can try keys until the numbers happen to be the same.
 */
internal object Secrets {
    private val random = SecureRandom()
    fun nonce() = ByteArray(32).also(random::nextBytes)
    fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
    fun hash(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { for (p in parts) { update(ByteBuffer.allocate(4).putInt(p.size).array()); update(p) }; digest() }
    fun mac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(hash(*parts)) }

    /** The key that both get, and the six digits that both show. */
    fun agree(mine: KeyPair, theirs: ByteArray, said: ByteArray): Pair<ByteArray, String> {
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(mine.private)
            doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)), true)
            generateSecret()
        }
        val number = ByteBuffer.wrap(hash("digits".toByteArray(), said)).long and Long.MAX_VALUE
        return mac(shared, "openfy".toByteArray(), said) to "%06d".format(java.util.Locale.ROOT, number % 1_000_000)
    }
}

internal fun ByteArray.text(): String = Base64.getEncoder().encodeToString(this)
internal fun JSONObject.bytes(name: String): ByteArray = Base64.getDecoder().decode(getString(name))
