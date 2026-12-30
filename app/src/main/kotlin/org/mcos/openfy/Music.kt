// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What's playing. Notices which songs are finished and skipped, tells the DJ, and lets the DJ put
 * the next songs in the queue. Only used on the main thread.
 */
class Music(private val app: App) : Player.Listener {
    val player: ExoPlayer = ExoPlayer.Builder(app)
        // ("content:" is a downloaded song, anything else goes through the cache)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(app, app.sound.factory())))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    /** For the screens. */
    var queue by mutableStateOf(listOf<Song>()); private set
    var index by mutableIntStateOf(0); private set
    var playing by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    /** The DJ is choosing and there is nothing to play yet. */
    var choosing by mutableStateOf(false); private set
    /** The person skipped, but the DJ is still choosing what comes next. */
    var waiting by mutableStateOf(false); private set
    var quiz by mutableStateOf(false); private set
    /** Why the DJ chose a song, by its id. */
    var whys by mutableStateOf(mapOf<String, String>()); private set
    var wishes by mutableStateOf(listOf<Wish>()); private set
    val song: Song? get() = queue.getOrNull(index)

    private val writing = Dispatchers.IO.limitedParallelism(1)
    private val thinking = Dispatchers.IO.limitedParallelism(1)
    private val hearing = Dispatchers.IO.limitedParallelism(1)
    private val songs = HashMap<String, Song>()
    private var filling: Job? = null
    private var before: String? = null  // the song that was playing when the mood changed
    /** The playlist that plays: the DJ adds songs to it when it comes to its end. */
    private var list: Long? = null
    /** What the DJ put in the playlist that plays, and that may still be skipped. */
    val undecided: Set<String> get() = if (list == null) emptySet() else queue.drop(index).mapNotNullTo(HashSet()) { it.id.takeIf(whys::containsKey) }
    private var quiet = false  // moving on without the person having skipped
    private var failures = 0
    private var again: String? = null  // the song that failed and was started a second time

    init { player.addListener(this) }

    private fun item(song: Song): MediaItem {
        songs[song.id] = song
        return MediaItem.Builder().setMediaId(song.id)
            .setUri(app.library.downloads()[song.id]?.let(Uri::parse) ?: songUri(song.id))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setArtworkUri(Uri.parse(song.cover)).build())
            .build()
    }

    /** Plays these songs from [at] on; the DJ goes on after them. [of]: the playlist they are, which then never ends. */
    fun play(list: List<Song>, at: Int = 0, of: Playlist? = null) {
        if (list.isEmpty()) return
        begin(quiz = false)
        this.list = of?.id
        player.setMediaItems(list.map(::item), at, 0)
        player.prepare()
        player.play()
        fill()
    }

    fun startDj() {
        begin(quiz = false)
        player.clearMediaItems()
        choosing = true
        player.playWhenReady = true
        fill()
    }

    /** A song to rate, from its middle (beginnings say little). */
    fun preview(song: Song) {
        begin(quiz = true)
        player.setMediaItem(item(song), song.seconds * 300L)
        player.prepare()
        player.play()
    }

    fun endQuiz() {
        if (!quiz) return
        quiz = false
        player.stop()
        player.clearMediaItems()
    }

    private fun begin(quiz: Boolean) {
        stopChoosing()
        list = null
        before = null
        whys = emptyMap()
        DownloadService.sync(app)
        choosing = false
        waiting = false
        failures = 0
        this.quiz = quiz
    }

    fun toggle() {
        if (player.isPlaying) return player.pause()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        failures = 0
        player.play()
        fill()
    }
    fun next() {
        val now = song
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
        else if (now == null || quiz || player.playbackState == Player.STATE_ENDED) fill(because = true)
        else if (!waiting) {
            // noticed right away, so that the DJ knows it while choosing; [goOn] moves on
            waiting = true
            app.dj.hurry = true
            passed(now, player.currentPosition)
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }
    fun previous() = player.seekToPrevious()
    fun jump(to: Int) { player.seekTo(to, 0); if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
    fun seek(ms: Long) = player.seekTo(ms)
    fun removeAt(at: Int) { if (at in 0 until player.mediaItemCount && at != player.currentMediaItemIndex) player.removeMediaItem(at) }
    fun playNext(song: Song) {
        if (player.mediaItemCount == 0 || quiz) play(listOf(song))
        else {
            player.addMediaItem(player.currentMediaItemIndex + 1, item(song))
            goOn()
        }
    }

    /** The person added [song] to a playlist: when that one is playing, it plays before what the DJ chose. */
    fun added(to: Long, song: Song) {
        if (to != list || queue.any { it.id == song.id }) return
        val at = (player.currentMediaItemIndex + 1 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId in whys } ?: player.mediaItemCount
        player.addMediaItem(at, item(song))
        goOn()
    }

    /** The song the person was waiting for is there. */
    private fun goOn() {
        if (!waiting || !player.hasNextMediaItem()) return
        waiting = false
        quietly { player.seekToNextMediaItem() }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    // -- the DJ
    /** Keeps the next song waiting, and only that one: what comes after it is decided when it plays. [because]: the person is waiting for it. */
    private fun fill(because: Boolean = false) {
        if (quiz || filling?.isActive == true) return
        filling = app.scope.launch {
            try {
                while (asked || player.mediaItemCount - player.currentMediaItemIndex - (if (player.mediaItemCount == 0) 0 else 1) < AHEAD) {
                    val have = queue
                    val of = list?.let(app.library::playlist)
                    val now = asked
                    app.dj.hurry = waiting || choosing || because
                    val pick = withContext(thinking) { app.dj.pick(1, have, of) }.single()
                    whys = whys + (pick.song.id to pick.why)
                    wishes = app.wishes.all  // (what was typed may have turned out to be the name of a song)
                    val wasEmpty = player.mediaItemCount == 0
                    if (now) player.addMediaItem(minOf(player.currentMediaItemIndex + 1, player.mediaItemCount), item(pick.song)) else player.addMediaItem(item(pick.song))
                    asked = false
                    if (of != null) app.scope.launch(writing) { app.library.add(of.id, pick.song, byDj = true) }
                    choosing = false
                    if (wasEmpty) { player.prepare(); player.play() }
                    else if (waiting) goOn()
                    // everything was played while the DJ was still choosing
                    else if (player.playbackState == Player.STATE_ENDED && player.playWhenReady) quietly { player.seekToNextMediaItem() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Openfy", "The DJ found nothing", e)
                // (with songs still waiting nobody needs to know; the next song tries again)
                if (choosing || waiting || because || player.playbackState == Player.STATE_ENDED) app.say(app.explain(e))
                choosing = false
                waiting = false
                asked = false
            }
        }
    }

    private fun finished(song: Song) = learn(song, What.FINISHED, 1.0)

    /** The person went on to the next song at [position]. */
    private fun passed(song: Song, position: Long) {
        val part = position / 1000.0 / song.seconds
        if (part > 0.9) finished(song) else learn(song, What.SKIPPED, part)
    }

    /** Another DJ takes over: the song that plays goes on, and what comes after it is chosen by the new one. */
    fun moodChanged() {
        if (quiz || song == null) return
        before = song?.id
        dropNext()
        fill()
    }

    /** What the person tells the DJ in their own words: "more jazz", "less walker", "happy songs". */
    fun wish(text: String): Boolean {
        val new = app.wishes.say(text, song.takeIf { !quiz })
        if (new.isEmpty()) return false
        wishes = app.wishes.all
        if (song == null || quiz) { if (!choosing) startDj() else { stopChoosing(); fill() } }
        else {
            dropNext()
            // (their own songs wait: what they wished for comes before them)
            asked = player.hasNextMediaItem() && new.any { it.more }
            fill()
        }
        return true
    }
    fun forget(wish: Wish) {
        app.wishes.forget(wish)
        wishes = app.wishes.all
        if (song != null && !quiz) { dropNext(); fill() }
    }
    private var asked = false  // choose a song now, although others are waiting

    private fun stopChoosing() {
        if (filling?.isActive == true) app.dj.giveUp()
        filling?.cancel()
        filling = null
        asked = false
    }
    /** Takes what the DJ chose, and hasn't played yet, out of the queue. */
    private fun dropped(): List<String> = (player.currentMediaItemIndex + 1 until player.mediaItemCount).filter { player.getMediaItemAt(it).mediaId in whys }
        .reversed().map { i -> player.getMediaItemAt(i).mediaId.also { player.removeMediaItem(i) } }
    /** The DJ thinks again about what comes next. */
    private fun dropNext() {
        stopChoosing()
        val gone = dropped()
        list?.let { of -> app.scope.launch(writing) { app.library.takeBack(of, gone) } }
        read()
    }

    private fun learn(song: Song, what: What, value: Double) {
        app.wishes.played()
        wishes = app.wishes.all
        val of = list
        val byDj = song.id in whys
        // (a song that began in another mood says nothing about this one)
        val counts = song.id != before
        before = null
        val mood = app.library.mood
        app.scope.launch {
            withContext(writing) {
                if (counts) app.library.happened(song, what, value, mood = mood)
                // (a song the DJ just added to the playlist, and it was wrong)
                if (what == What.SKIPPED && of != null && byDj) app.library.takeBack(of, listOf(song.id))
            }
            if (what == What.SKIPPED && !quiz) {
                // what was already chosen was chosen without knowing this
                val still = asked
                stopChoosing()
                asked = still
                val gone = dropped()
                if (of != null && of == list) withContext(writing) { app.library.takeBack(of, gone) }
            }
            fill()
            // it learns the most from songs it has heard
            if (app.library.sound(song.id) == null && (what == What.FINISHED || app.mayListenAhead)) listenTo(song)
        }
    }

    /** Listens to a song they love, so that the DJ knows what it is they love about it. */
    fun hear(song: Song) { if (app.library.sound(song.id) == null && app.mayListenAhead) app.scope.launch { listenTo(song) } }

    private suspend fun listenTo(song: Song) = withContext(hearing) {
        try { app.ear.listen(song)?.let { app.library.heard(song, it) } } catch (e: Exception) { Log.w("Openfy", "Couldn't listen to ${song.id}", e) }
    }

    private inline fun quietly(what: () -> Unit) { quiet = true; try { what() } finally { quiet = false } }

    // -- the player tells
    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        val song = old.mediaItem?.mediaId?.let { songs[it] }
        if (quiz || quiet || song == null || old.mediaItemIndex == new.mediaItemIndex) return
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) finished(song)
        else if (reason == Player.DISCONTINUITY_REASON_SEEK && new.mediaItemIndex == old.mediaItemIndex + 1) passed(song, old.positionMs)
    }

    override fun onPlaybackStateChanged(state: Int) {
        loading = state == Player.STATE_BUFFERING
        if (state == Player.STATE_ENDED && !quiz) { if (!waiting) song?.let(::finished); fill(because = true) }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying) failures = 0
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) = read()
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { waiting = false; read(); fill() }

    private fun read() {
        queue = (0 until player.mediaItemCount).mapNotNull { songs[player.getMediaItemAt(it).mediaId] }
        index = player.currentMediaItemIndex
    }

    override fun onPlayerError(error: PlaybackException) {
        Log.w("Openfy", "Couldn't play ${song?.id}", error)
        val now = song ?: return
        // a download that was deleted with another app: stream it again
        if (now.id in app.library.downloads() && player.currentMediaItem?.localConfiguration?.uri?.scheme == "content") {
            app.library.downloaded(now, null)
            val at = player.currentPosition
            quietly { player.replaceMediaItem(player.currentMediaItemIndex, item(now)); player.seekTo(at) }
            return player.prepare()
        }
        // (once more: YouTube often only refuses now and then)
        if (!app.offline && again != now.id) {
            again = now.id
            return player.prepare()
        }
        if (app.offline || quiz || ++failures > 3 || !player.hasNextMediaItem()) return app.say(app.explain(error))
        // (one song that YouTube doesn't give out is no reason to stop)
        quietly { player.seekToNextMediaItem() }
        player.prepare()
    }

    private companion object { const val AHEAD = 1 }
}
