// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Another device with the same library. [last]: when both were the same. */
class Device(val id: String, val name: String, internal val key: ByteArray, @Volatile internal var address: String? = null, @Volatile internal var met: Boolean = false, @Volatile var last: Long = 0) {
    /** The other one doesn't know this device any more. */
    @Volatile var refused = false
        internal set
    /** One of the two has an older Openfy, which doesn't know everything that the other one keeps. (Only computers notice.) */
    @Volatile var older = false
        internal set
    /** What both had when they last gave each other everything. */
    @Volatile internal var given: Pair<String, String>? = null
}

/** When two devices were the same the last time, in words. */
fun ago(last: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - last) / 60_000
    fun some(n: Long, what: String) = "Last in sync $n $what${if (n == 1L) "" else "s"} ago. It goes on when Openfy is open on both, in the same network."
    return when {
        minutes < 2 -> "In sync"
        minutes < 60 -> some(minutes, "minute")
        minutes < 48 * 60 -> some(minutes / 60, "hour")
        else -> some(minutes / 60 / 24, "day")
    }
}

/** What happens while two devices are being connected. */
sealed interface Meeting {
    data object Looking : Meeting
    /** Both show [number]. [said]: this device's person said that it's the same; now the other one has to. */
    data class Compare(val name: String, val number: String, val said: Boolean = false) : Meeting
    data class Done(val name: String) : Meeting
    /** The other device's person said no, or it went away. */
    data class Failed(val name: String) : Meeting
}

/**
 * Keeps the library the same on a phone and on computers in the same network, without an account or a server.
 * The phone listens and computers call it: on many computers a firewall refuses calls from outside.
 */
abstract class Sync(protected val library: Library, private val file: File, private val name: String) {
    protected var id = java.util.UUID.randomUUID().toString()
        private set
    private val known = ArrayList<Device>()
    val devices: List<Device> get() = synchronized(known) { known.toList() }

    /** What to show while connecting; null when nobody is. */
    @Volatile var meeting: Meeting? = null
        private set
    /** Called when [meeting] or [devices] changed, on any thread. */
    @Volatile var changed: () -> Unit = {}
    /** Called when the mood they were in was deleted on the other device. */
    @Volatile var moodGone: () -> Unit = {}
    @Volatile var log: (String, Throwable?) -> Unit = { _, _ -> }

    /** (another one in tests) */
    internal var print: () -> String = library::fingerprint
    private val merging = Any()
    @Volatile private var answer = CompletableFuture<Boolean>()
    @Volatile private var talking: Wire? = null

    init {
        try {
            if (file.exists()) JSONObject(file.readText()).let { all ->
                id = all.getString("id")
                all.getJSONArray("devices").let { d -> (0 until d.length()).map(d::getJSONObject) }.mapTo(known) {
                    Device(it.getString("id"), it.getString("name"), it.bytes("key"), it.optString("address").ifEmpty { null }, it.optBoolean("met"), it.optLong("last"))
                }
            }
        } catch (e: Exception) { known.clear() }
    }

    protected fun save() = synchronized(known) {
        try {
            val new = File(file.path + ".new")
            new.writeText("")
            // (the keys are nobody else's business)
            new.setReadable(false, false); new.setReadable(true, true)
            new.writeText(JSONObject().put("id", id).put("devices", JSONArray(known.map {
                JSONObject().put("id", it.id).put("name", it.name).put("key", it.key.text()).put("address", it.address ?: "").put("met", it.met).put("last", it.last)
            })).toString())
            java.nio.file.Files.move(new.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) { log("Couldn't write down the devices", e) }
    }

    fun forget(device: Device) {
        synchronized(known) { known.remove(device) }
        save()
        changed()
    }

    // -- connecting two devices
    open fun startMeeting() { say(Meeting.Looking) }
    fun stopMeeting() { val open = talking; talking = null; say(null); answer.complete(false); hangUp(open) }
    /** What the person says about the number. */
    fun compared(same: Boolean) {
        val now = meeting as? Meeting.Compare ?: return
        if (same) say(now.copy(said = true))
        answer.complete(same)
    }
    protected fun say(now: Meeting?) { meeting = now; changed() }
    // (not on the thread that draws the screen: Android refuses that)
    private fun hangUp(wire: Wire?) { if (wire != null) thread(isDaemon = true) { try { wire.close() } catch (e: IOException) { } } }

    protected fun hello(want: String) = JSONObject().put("openfy", 1).put("want", want).put("id", id).put("name", name)
    private fun nameOf(hello: JSONObject) = hello.getString("name").filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Openfy" }

    /** Both have said who they are. True when the two know each other now. */
    internal fun meet(wire: Wire, them: JSONObject, key: ByteArray, number: String, fresh: ByteArray, caller: Boolean, address: String?): Device? {
        wire.secure(key, fresh, caller)
        wire.patience(180_000)
        val theirName = nameOf(them)
        val mine = CompletableFuture<Boolean>()
        answer = mine
        talking = wire
        say(Meeting.Compare(theirName, number))
        // (what this person says goes out as soon as they say it)
        val saying = thread(isDaemon = true) {
            try { if (mine.get(180, TimeUnit.SECONDS)) wire.send(JSONObject().put("same", true)) else wire.close() } catch (e: Exception) { try { wire.close() } catch (e: IOException) { } }
        }
        val same = try { wire.receive().optBoolean("same") && mine.get(180, TimeUnit.SECONDS) } catch (e: Exception) { log("Not connected", e); false }
        mine.complete(false)
        // (nothing else may be sent before it)
        saying.join()
        talking = null
        if (!same) {
            if (meeting is Meeting.Compare) say(Meeting.Failed(theirName))
            return null
        }
        val device = Device(them.getString("id"), theirName, key, address)
        synchronized(known) { known.removeAll { it.id == device.id }; known.add(device) }
        save()
        say(Meeting.Done(theirName))
        return device
    }

    // -- the same on both
    /** Gives each other what they have, when it isn't the same already. */
    internal fun exchange(wire: Wire, device: Device, caller: Boolean) {
        wire.patience(30_000)
        // (whoever is called only keeps others waiting once the caller talks: two calls at once would wait for each other)
        val asked = if (caller) null else wire.receive()
        synchronized(merging) { exchange(wire, device, asked) }
    }
    private fun exchange(wire: Wire, device: Device, asked: JSONObject?) {
        val caller = asked == null
        fun swap(mine: JSONObject): JSONObject = if (caller) { wire.send(mine); wire.receive() } else wire.receive().also { wire.send(mine) }
        val mine = print()
        val own = JSONObject().put("fingerprint", mine)
        val other = (asked?.also { wire.send(own) } ?: swap(own)).getString("fingerprint")
        // (an older and a newer Openfy never become the same: they only try again when something changed on one of them)
        val older = caller && other != mine && device.given == mine to other
        if (other != mine && !older) {
            wire.patience(120_000)
            val theirs = swap(library.toShare())
            val sounds = swap(library.soundsFor(theirs))
            if (library.merge(theirs, sounds, first = !device.met)) moodGone()
            device.given = mine to other
            log("In sync with ${device.name}", null)
        }
        val news = device.refused || device.older != older || !device.met || System.currentTimeMillis() - device.last > 60_000
        device.refused = false
        device.older = older
        device.met = true
        device.last = System.currentTimeMillis()
        if (news) { save(); changed() }
    }

    companion object { const val PORT = 47823 }
}

/** The phone: waits to be called, as long as the app runs. */
class SyncPhone(library: Library, file: File, name: String, private val port: Int = PORT) : Sync(library, file, name) {
    private var door: ServerSocket? = null
    private val room = Semaphore(6)
    private val meetingNow = Semaphore(1)

    init { if (devices.isNotEmpty()) open() }

    override fun startMeeting() { super.startMeeting(); open() }

    @Synchronized private fun open() {
        if (door != null) return
        val made = ServerSocket()
        door = made
        thread(isDaemon = true, name = "sync") {
            while (!made.isBound) try { made.reuseAddress = true; made.bind(InetSocketAddress(port)) } catch (e: IOException) { log("Can't listen yet", e); Thread.sleep(1000) }
            while (true) {
                val call = try { made.accept() } catch (e: IOException) { Thread.sleep(1000); continue }
                if (!room.tryAcquire()) { call.close(); continue }
                thread(isDaemon = true, name = "sync call") {
                    try { call.use { answer(Wire(it), it.inetAddress.hostAddress) } } catch (e: Exception) { log("A call ended", e) } finally { room.release() }
                }
            }
        }
    }

    private fun answer(wire: Wire, from: String?) {
        val hello = wire.receive()
        fun no(why: String) = wire.send(JSONObject().put("no", why).put("id", id))
        when (hello.getString("want")) {
            "sync" -> {
                val device = devices.find { it.id == hello.getString("id") } ?: return no("unknown")
                val nonce = Secrets.nonce()
                wire.send(hello("sync").put("nonce", nonce.text()))
                wire.secure(device.key, hello.bytes("nonce") + nonce, caller = false)
                exchange(wire, device, caller = false)
            }
            "meet" -> {
                if (meeting != Meeting.Looking || !meetingNow.tryAcquire()) return no("busy")
                try {
                    val (pair, nonce) = Secrets.pair() to Secrets.nonce()
                    val mine = hello("meet").put("key", pair.public.encoded.text()).put("nonce", nonce.text())
                    wire.send(mine)
                    val open = wire.receive()
                    if (!Secrets.hash(open.bytes("key"), open.bytes("nonce")).contentEquals(hello.bytes("promise"))) throw IOException("It broke its promise")
                    val said = said(hello, open, mine)
                    val (key, number) = Secrets.agree(pair, open.bytes("key"), said)
                    if (meeting != Meeting.Looking) return
                    meet(wire, hello, key, number, said, caller = false, from)?.let { exchange(wire, it, caller = false) }
                } finally { meetingNow.release() }
            }
            else -> no("what?")
        }
    }
}

/** Everything that both said before the number, the same on both sides. */
private fun said(caller: JSONObject, opened: JSONObject, called: JSONObject) = Secrets.hash(
    *listOf(caller.getString("id"), caller.getString("name"), called.getString("id"), called.getString("name")).map { it.toByteArray() }.toTypedArray(),
    opened.bytes("key"), opened.bytes("nonce"), called.bytes("key"), called.bytes("nonce"))

/** A computer: calls the phone every few seconds, and looks for it when it got another address. [places]: where a phone could be. */
class SyncComputer(library: Library, file: File, name: String, private val port: Int = PORT, private val places: () -> List<String> = ::neighbours, private val every: Long = 15_000) : Sync(library, file, name) {
    private val wake = Semaphore(0)
    private var looked = 0L

    init { thread(isDaemon = true, name = "sync") { while (true) { try { syncAll() } catch (e: Exception) { log("Sync", e) }; wake.tryAcquire(every, TimeUnit.MILLISECONDS); wake.drainPermits() } } }

    /** Something changed here. */
    fun soon() { if (devices.isNotEmpty()) wake.release() }

    private fun syncAll() {
        val lost = devices.filter { !sync(it, it.address) }
        if (lost.isEmpty() || System.currentTimeMillis() - looked < 180_000) return
        looked = System.currentTimeMillis()
        for (place in find()) for (d in lost) if (sync(d, place)) break
    }

    /** False when it isn't there. */
    private fun sync(device: Device, address: String?): Boolean {
        try {
            call(address ?: return false) { wire ->
                val nonce = Secrets.nonce()
                wire.send(hello("sync").put("nonce", nonce.text()))
                val them = wire.receive()
                if (them.optString("id") != device.id) return false
                if (them.has("no")) { if (!device.refused) { device.refused = true; changed() }; return true }
                wire.secure(device.key, nonce + them.bytes("nonce"), caller = true)
                if (device.address != address) { device.address = address; save() }
                exchange(wire, device, caller = true)
            }
        } catch (e: Exception) {
            if (e !is IOException) log("Couldn't sync with ${device.name}", e)
            return false
        }
        return true
    }

    private inline fun <T> call(address: String, what: (Wire) -> T): T = Socket().use { s ->
        s.connect(InetSocketAddress(address, port), 3000)
        Wire(s).use(what)
    }

    override fun startMeeting() {
        if (meeting == Meeting.Looking) return
        super.startMeeting()
        thread(isDaemon = true, name = "meeting") {
            while (meeting == Meeting.Looking) {
                for (place in find()) if (meeting == Meeting.Looking) try { meetAt(place) } catch (e: Exception) { log("No phone to connect to at $place", e) }
                if (meeting == Meeting.Looking) Thread.sleep(1500)
            }
        }
    }

    private fun meetAt(address: String): Unit = call(address) { wire ->
        val (pair, nonce) = Secrets.pair() to Secrets.nonce()
        val mine = hello("meet").put("promise", Secrets.hash(pair.public.encoded, nonce).text())
        wire.send(mine)
        val them = wire.receive()
        if (them.has("no")) return
        val open = JSONObject().put("key", pair.public.encoded.text()).put("nonce", nonce.text())
        wire.send(open)
        val said = said(mine, open, them)
        val (key, number) = Secrets.agree(pair, them.bytes("key"), said)
        if (meeting != Meeting.Looking) return
        meet(wire, them, key, number, said, caller = true, address)?.let { exchange(wire, it, caller = true) }
        Unit
    }

    /** The addresses where something listens on Openfy's port. */
    private fun find(): List<String> = places().chunked(256).flatMap { some ->
        val found = ArrayList<String>()
        Selector.open().use { selector ->
            try {
                for (address in some) try {
                    val channel = SocketChannel.open()
                    try {
                        channel.configureBlocking(false)
                        if (channel.connect(InetSocketAddress(address, port))) { found += address; channel.close() } else channel.register(selector, SelectionKey.OP_CONNECT, address)
                    } catch (e: IOException) { channel.close() }
                } catch (e: IOException) { }
                val end = System.nanoTime() + 1_500_000_000
                while (true) {
                    // (this also takes out the closed ones)
                    if (selector.selectNow() == 0) {
                        val left = (end - System.nanoTime()) / 1_000_000
                        if (left <= 0 || selector.keys().isEmpty()) break
                        selector.select(left)
                    }
                    for (key in selector.selectedKeys()) {
                        try { if ((key.channel() as SocketChannel).finishConnect()) found += key.attachment() as String } catch (e: IOException) { }
                        key.channel().close()
                    }
                    selector.selectedKeys().clear()
                }
            } finally { for (key in selector.keys()) key.channel().close() }
        }
        found
    }
}

/** All addresses in the networks this computer is in (the 254 nearest ones, in big networks). */
fun neighbours(): List<String> = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }
        .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }.flatMap { a ->
            val own = java.nio.ByteBuffer.wrap(a.address.address).int
            val hosts = 32 - a.networkPrefixLength.toInt().coerceIn(24, 32)
            val start = own shr hosts shl hosts
            (0 until (1 shl hosts)).map { start + it }.filter { hosts < 2 || it != start && it != start + (1 shl hosts) - 1 }
                .map { n -> "${n ushr 24}.${n shr 16 and 255}.${n shr 8 and 255}.${n and 255}" }
        }.distinct()
} catch (e: java.net.SocketException) { emptyList() }
