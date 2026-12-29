// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.net.URL

/**
 * Saves songs as MP3s in Music/Openfy, one after the other. The service is only what lets Android go on
 * with it when the app is closed.
 */
class DownloadService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, notification(waiting.firstOrNull()?.title ?: "", 0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        service = this
        if (!busy) stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() { if (service === this) service = null }

    /** (Android 15 gives downloads six hours a day in the background: the rest waits for the next time) */
    override fun onTimeout(startId: Int, type: Int) = stop()

    private fun stop() {
        service = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(title: String, part: Float): Notification = Notification.Builder(this, "downloads")
        .setSmallIcon(R.drawable.download).setContentTitle(title)
        .setContentText(if (waiting.size > 1) "${waiting.size - 1} more after this" else null)
        .setProgress(100, (part * 100).toInt(), part == 0f).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    /** (all of this on the main thread) */
    companion object {
        private const val RETRY = 30 * 60_000L
        private const val ROOM = 1_000_000_000L
        private val waiting = ArrayDeque<Song>()
        private val forList = HashSet<String>()  // the ones a downloaded playlist wants
        private val failed = HashMap<String, Long>()
        private var service: DownloadService? = null
        private var busy = false
        private var soon = false
        private var full = false

        fun download(context: Context, songs: List<Song>) {
            val app = context.app
            val have = app.library.downloads()
            val new = songs.filter { it.id !in have && it.id !in app.downloading }
            if (new.isEmpty()) return app.say("Already downloaded")
            app.say(if (new.size == 1) "Downloading ${new[0].title}" else "Downloading ${new.size} songs")
            add(app, new)
        }

        /** Switches it on or off for a playlist. */
        fun downloadList(app: App, list: Long, on: Boolean, keepFiles: Boolean = false) {
            failed.clear()
            app.library.downloadList(list, on, keepFiles)
            sync(app, asked = on)
        }

        /** Makes the files match the downloaded playlists, in a moment. [asked]: the person just wanted it, so also when the internet costs data. */
        fun sync(app: App, asked: Boolean = false) {
            if (asked) askedFor = true
            if (soon) return
            soon = true
            app.scope.launch {
                delay(300)
                soon = false
                val now = askedFor
                askedFor = false
                match(app, now)
            }
        }
        private var askedFor = false

        private fun match(app: App, asked: Boolean) {
            val wanted = app.library.wanted()
            val gone = app.library.leftover()
            if (gone.isNotEmpty()) app.scope.launch(Dispatchers.IO) { gone.forEach { delete(app, it) } }
            for (song in waiting.drop(1)) if (song.id in forList && song.id !in wanted) {
                waiting.remove(song)
                forList -= song.id
                app.downloading = app.downloading - song.id
            }
            if (wanted.isEmpty() || app.offline || !asked && !app.mayListenAhead) return
            // (what the DJ chose is only downloaded once it wasn't skipped)
            val undecided = app.music.undecided
            val time = System.currentTimeMillis()
            val missing = app.library.missing().filter { it.id !in undecided && it.id !in app.downloading && time - (failed[it.id] ?: 0) > RETRY }
            if (missing.isEmpty()) return
            if (Environment.getExternalStorageDirectory().usableSpace < ROOM) {
                if (!full) app.say("There is not much room left on your phone, so the songs of your playlists aren't downloaded.")
                full = true
                return
            }
            full = false
            missing.mapTo(forList) { it.id }
            add(app, missing)
        }

        private fun add(app: App, new: List<Song>) {
            waiting.addAll(new)
            app.downloading = app.downloading + new.associate { it.id to 0f }
            if (service == null) try {
                app.startForegroundService(Intent(app, DownloadService::class.java))
            } catch (e: IllegalStateException) {
                // (not allowed with the app in the background: the music that plays keeps it alive then)
                Log.i("Openfy", "Downloading without a notification")
            }
            if (!busy) { busy = true; app.scope.launch { work(app) } }
        }

        private suspend fun work(app: App) {
            var done = 0
            while (waiting.isNotEmpty()) {
                val song = waiting.first()
                try {
                    val where = runInterruptible(Dispatchers.IO) { save(app, song) { part -> app.scope.launch { progress(app, song, part) } } }
                    app.library.downloaded(song, where.toString(), song.id in forList)
                    if (song.id !in forList) done++
                } catch (e: Exception) {
                    Log.w("Openfy", "Couldn't download ${song.id}", e)
                    failed[song.id] = System.currentTimeMillis()
                    if (song.id !in forList) app.say(if (app.offline) "No internet, so ${song.title} wasn't downloaded." else "${song.title} couldn't be downloaded. Try again in a moment.")
                }
                waiting.removeFirst()
                forList -= song.id
                app.downloading = app.downloading - song.id
            }
            if (done > 0) app.say(if (done == 1) "Saved in Music/Openfy on your phone" else "$done songs saved in Music/Openfy on your phone")
            busy = false
            service?.stop()
        }

        private fun progress(app: App, song: Song, part: Float) {
            if (song.id !in app.downloading) return
            app.downloading = app.downloading + (song.id to part)
            service?.let { it.getSystemService(NotificationManager::class.java).notify(2, it.notification(song.title, part)) }
        }

        fun delete(context: Context, song: Song) {
            context.app.library.downloads()[song.id]?.let {
                try { context.contentResolver.delete(Uri.parse(it), null, null) } catch (e: Exception) { Log.w("Openfy", "Was gone already", e) }
            }
            context.app.library.downloaded(song, null)
        }

        private fun save(app: App, song: Song, progress: (Float) -> Unit): Uri {
            val files = app.contentResolver
            val uri = files.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, Mp3.fileName(song))
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Openfy")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }) ?: throw IOException("Android made no file")
            try {
                (files.openOutputStream(uri) ?: throw IOException("Android opened no file")).buffered(1 shl 16).use { out ->
                    var mp3: Mp3? = null
                    var shown = 0f
                    var heard = 0L
                    Decoder(app.sound.factory(), song.id).use { decoder ->
                        decoder.decode { pcm, n, rate, channels, time ->
                            val m = mp3 ?: Mp3(out, rate, channels, song, cover(song)).also { mp3 = it }
                            m.write(pcm, n)
                            heard = time
                            val part = (time / 1e6 / song.seconds).toFloat().coerceIn(0f, 1f)
                            if (part > shown + 0.02f) { shown = part; progress(part) }
                        }
                    }
                    // (a file that stops in the middle is not a download)
                    if (heard < song.seconds * 0.9e6 - 3e6) throw IOException("Only ${heard / 1_000_000} of ${song.seconds} seconds arrived")
                    mp3!!.finish()
                }
                files.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
                return uri
            } catch (e: Exception) {
                files.delete(uri, null, null)
                throw e
            }
        }

        private fun cover(song: Song): ByteArray? = try {
            URL(song.cover).openConnection().apply { connectTimeout = 8000; readTimeout = 8000 }.getInputStream().use { it.readBytes() }
                .takeIf { it.size > 4 && (it[0] == 0xFF.toByte() || it[0] == 0x89.toByte()) }
        } catch (e: Exception) { null }
    }
}
