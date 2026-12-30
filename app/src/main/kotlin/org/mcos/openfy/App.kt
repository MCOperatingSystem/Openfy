// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val source: Source by lazy { Steady(musicSource()) }
    val sound by lazy { SongSound(this, source) }
    val ear by lazy { PhoneEar(this) }
    lateinit var library: Library
        private set
    private val djs = HashMap<Long, Dj>()
    /** The DJ of the mood they're in. */
    val dj: Dj get() = synchronized(djs) { val mood = library.mood; djs.getOrPut(mood) { Dj(library, source, ear, mood = mood, wishes = wishes) } }
    /** What they told the DJ lately (in every mood). */
    val wishes by lazy { Wishes(library) }
    val music by lazy { Music(this) }

    /** Goes up with every change of the library: screens that read it again when it does stay right. */
    var changes by mutableIntStateOf(0)
        private set
    /** Short messages for the person. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** What's being downloaded: song id to how much is done (0 to 1). */
    var downloading by mutableStateOf(mapOf<String, Float>())

    /** The same library on their computers. */
    lateinit var sync: SyncPhone
        private set
    /** Goes up when something about [sync] changes. */
    var syncs by mutableIntStateOf(0)
        private set

    override fun onCreate() {
        super.onCreate()
        library = Library(File(filesDir, "library.json"))
        library.changed = { scope.launch { changes++; DownloadService.sync(this@App) } }
        val name = android.provider.Settings.Global.getString(contentResolver, "device_name") ?: android.os.Build.MODEL ?: "your phone"
        sync = SyncPhone(library, File(filesDir, "sync.json"), name)
        sync.log = { what, e -> android.util.Log.i("Openfy", what, e) }
        sync.changed = { scope.launch { syncs++ } }
        sync.moodGone = { scope.launch { music.moodChanged() } }
        // (also when the internet comes back, or stops costing data)
        network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var free: Boolean? = null
            override fun onCapabilitiesChanged(on: Network, can: NetworkCapabilities) {
                val now = can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                if (now != free) { free = now; scope.launch { DownloadService.sync(this@App) } }
            }
            override fun onLost(on: Network) { free = null }
        })
    }

    // -- moods: a separate DJ for each
    fun chooseMood(id: Long) {
        if (id == library.mood) return
        library.chooseMood(id)
        music.moodChanged()
    }
    fun newMood(name: String) = chooseMood(library.newMood(name).id)
    fun deleteMood(id: Long) {
        if (id == library.mood) chooseMood(0)
        library.deleteMood(id)
    }

    fun say(message: String) { messages.tryEmit(message) }

    private val settings by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }
    /** Whether the DJ may listen to songs before choosing them when the internet costs data. */
    var listenOnMobileData: Boolean
        get() = settings.getBoolean("listenOnMobileData", false)
        set(v) = settings.edit().putBoolean("listenOnMobileData", v).apply()

    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    val offline: Boolean get() = network.activeNetwork == null
    val mayListenAhead: Boolean get() = listenOnMobileData || !network.isActiveNetworkMetered
}

val Context.app: App get() = applicationContext as App

/** What went wrong, in words that help. */
fun App.explain(e: Throwable?): String = when {
    offline -> "No internet. Your downloaded songs still play."
    generateSequence(e) { it.cause }.any { "bot" in it.javaClass.simpleName.lowercase() || "ReCaptcha" in it.javaClass.simpleName } ->
        "YouTube wants to check that you're not a robot. Turn a VPN off if you use one, or try again later."
    else -> "YouTube didn't answer. Try again in a moment."
}
