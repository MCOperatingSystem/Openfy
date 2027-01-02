// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What's playing. Notices which songs are finished and skipped, tells the DJ, and lets the DJ put
 * the next songs in the queue: the same rules as in the Android app. Only used on the window's thread.
 */
class Music(private val app: App) {
    private val player = Player()
    private val songs = ArrayList<Song>()
    private var turn = 0  // each start of a song has its own number
    private var state = State.IDLE

    private enum class State { IDLE, READY, ENDED }

    val queue: List<Song> get() = songs
    var index = 0; private set
    /** Sound is coming out. */
    var playing = false; private set
    /** The person wants to hear something. */
    var wanted = false; private set
    val loading get() = wanted && !playing && state == State.READY
    /** The DJ is choosing and there is nothing to play yet. */
    var choosing = false; private set
    /** The person skipped, but the DJ is still choosing what comes next. */
    var waiting = false; private set
    var quiz = false; private set
    /** Why the DJ chose a song, by its id. */
    val whys = HashMap<String, String>()
    val song: Song? get() = songs.getOrNull(index)
    val position: Long get() = song?.let { player.position.coerceIn(0, it.seconds * 1000L) } ?: 0
    /** Set when the person jumped to another place in a song (the panel wants to know). */
    var jumped: () -> Unit = {}

    var volume: Float
        get() = player.volume
        set(v) { player.volume = v; app.settings["volume"] = "$v" }

    init { player.volume = app.settings.getProperty("volume")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f }

    private val writing = Dispatchers.IO.limitedParallelism(1)
    private val thinking = Dispatchers.IO.limitedParallelism(1)
    private val hearing = Dispatchers.IO.limitedParallelism(1)
    private var filling: Job? = null
    private var before: String? = null  // the song that was playing when the mood changed
    /** The playlist that plays: the DJ adds songs to it when it comes to its end. */
    private var list: Long? = null
    /** What the DJ put in the playlist that plays, and that may still be skipped. */
    val undecided: Set<String> get() = if (list == null || state == State.IDLE) emptySet() else songs.drop(index).mapNotNullTo(HashSet()) { it.id.takeIf(whys::containsKey) }
    private var warming: Job? = null
    private var failures = 0
    private var again: String? = null  // the song that failed and was started a second time
    private val hasNext get() = index + 1 < songs.size

    // -- one song
    private fun start(at: Int, from: Long = 0) {
        index = at
        waiting = false
        state = State.READY
        playing = false
        val song = songs[at]
        val mine = ++turn
        fun tell(what: () -> Unit) { app.scope.launch { if (mine == turn) { what(); app.changed() } } }
        player.playing = wanted
        player.play(from, object : Player.Listener {
            override fun sounding(on: Boolean) = tell { playing = on; if (on) { failures = 0; warm() } }
            override fun ended() = tell { this@Music.ended() }
            override fun failed(e: Exception) = tell { this@Music.failed(e) }
        }) { open(song) }
        app.changed()
    }

    private fun open(song: Song): Decoder {
        val saved = app.library.downloads()[song.id]?.let(::File)
        if (saved != null && saved.exists()) return Mp3Decoder(saved)
        return AacDecoder(app.files.open(song.id))
    }

    /** Gets the beginning of the next song, so that it starts right away. */
    private fun warm() {
        val next = songs.getOrNull(index + 1) ?: return
        warming?.cancel()
        warming = app.scope.launch(Dispatchers.IO) {
            if (next.id !in app.library.downloads()) try { app.files.open(next.id).use { it.read(0, ByteArray(1)) } } catch (e: Exception) { App.log("Couldn't get ${next.id} early", e) }
        }
    }

    private fun halt() {
        turn++
        player.stop()
        playing = false
        state = State.IDLE
    }

    /** Plays these songs from [at] on; the DJ goes on after them. [of]: the playlist they are, which then never ends. */
    fun play(list: List<Song>, at: Int = 0, of: Playlist? = null) {
        if (list.isEmpty()) return
        begin(quiz = false)
        this.list = of?.id
        songs += list
        wanted = true
        start(at)
        fill()
    }

    fun startDj() {
        begin(quiz = false)
        choosing = true
        wanted = true
        app.changed()
        fill()
    }

    /** A song to rate, from its middle (beginnings say little). */
    fun preview(song: Song) {
        begin(quiz = true)
        songs += song
        wanted = true
        start(0, song.seconds * 300L)
    }

    fun endQuiz() {
        if (!quiz) return
        begin(quiz = false)
        wanted = false
        app.changed()
    }

    private fun begin(quiz: Boolean) {
        stopChoosing()
        list = null
        before = null
        whys.clear()
        app.downloads.sync()
        halt()
        songs.clear()
        index = 0
        choosing = false
        waiting = false
        failures = 0
        this.quiz = quiz
    }

    fun pause() {
        wanted = false
        player.playing = false
        app.changed()
    }

    fun resume() {
        if (song == null) return if (choosing) { wanted = true; app.changed() } else startDj()
        wanted = true
        failures = 0
        player.playing = true
        // (after the end it starts again, after a failure it goes on where it was)
        if (state == State.ENDED) start(index) else if (state == State.IDLE) start(index, failedAt)
        app.changed()
        fill()
    }
    fun toggle() = if (wanted && state == State.READY) pause() else resume()

    fun next() {
        val now = song
        wanted = true
        if (hasNext) {
            // (first on to the next song: noticing the skip may take what comes after it out of the queue)
            val at = position
            start(index + 1)
            now?.let { passed(it, at) }
            fill()
        } else if (now == null || quiz || state == State.ENDED) fill(because = true)
        else if (!waiting) {
            // noticed right away, so that the DJ knows it while choosing; [goOn] moves on
            waiting = true
            app.dj.hurry = true
            passed(now, position)
            app.changed()
        }
    }
    /** To the beginning of the song, or to the one before it. */
    fun previous() {
        if (songs.isEmpty()) return
        wanted = true
        start(if (position > 3000 || index == 0) index else index - 1)
    }
    fun jump(to: Int) {
        if (to !in songs.indices) return
        wanted = true
        // (the very next song: the same as skipping)
        if (to == index + 1) return next()
        start(to)
        fill()
    }
    fun seek(ms: Long) {
        val now = song ?: return
        start(index, ms.coerceIn(0, now.seconds * 1000L))
        jumped()
    }
    fun removeAt(at: Int) {
        if (at !in songs.indices || at == index) return
        songs.removeAt(at)
        if (at < index) index--
        app.changed()
        fill()
    }
    fun playNext(song: Song) {
        if (songs.isEmpty() || quiz) return play(listOf(song))
        songs.add(index + 1, song)
        goOn()
        warm()
        app.changed()
    }

    /** The person added [song] to a playlist: when that one is playing, it plays before what the DJ chose. */
    fun added(to: Long, song: Song) {
        if (to != list || songs.any { it.id == song.id }) return
        val at = (index + 1 until songs.size).firstOrNull { songs[it].id in whys } ?: songs.size
        songs.add(at, song)
        goOn()
        warm()
        app.changed()
    }

    /** The song the person was waiting for is there. */
    private fun goOn() {
        if (!waiting || !hasNext) return
        wanted = true
        start(index + 1)
    }

    // -- the DJ
    /** Keeps the next song waiting, and only that one: what comes after it is decided when it plays. [because]: the person is waiting for it. */
    private fun fill(because: Boolean = false) {
        if (quiz || filling?.isActive == true) return
        filling = app.scope.launch {
            try {
                while (asked || songs.size - index - (if (songs.isEmpty()) 0 else 1) < AHEAD) {
                    val have = songs.toList()
                    val of = list?.let(app.library::playlist)
                    val now = asked
                    app.dj.hurry = waiting || choosing || because
                    val pick = withContext(thinking) { app.dj.pick(1, have, of) }.single()
                    whys[pick.song.id] = pick.why
                    val wasEmpty = songs.isEmpty()
                    songs.add(if (now) minOf(index + 1, songs.size) else songs.size, pick.song)
                    asked = false
                    if (of != null) app.scope.launch(writing) { app.library.add(of.id, pick.song, byDj = true) }
                    choosing = false
                    if (wasEmpty) start(0)
                    else if (waiting) goOn()
                    // everything was played while the DJ was still choosing
                    else if (state == State.ENDED && wanted) start(index + 1)
                    else if (songs.size == index + 2) warm()
                    app.changed()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                App.log("The DJ found nothing", e)
                // (with songs still waiting nobody needs to know; the next song tries again)
                if (choosing || waiting || because || state == State.ENDED) app.say(app.explain(e))
                choosing = false
                waiting = false
                asked = false
                app.changed()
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
        if (song == null || quiz) { if (!choosing) startDj() else { stopChoosing(); fill() } }
        else {
            dropNext()
            // (their own songs wait: what they wished for comes before them)
            asked = hasNext && new.any { it.more }
            fill()
        }
        app.changed()
        return true
    }
    fun forget(wish: Wish) {
        app.wishes.forget(wish)
        if (song != null && !quiz) { dropNext(); fill() }
        app.changed()
    }
    private var asked = false  // choose a song now, although others are waiting

    private fun stopChoosing() {
        if (filling?.isActive == true) app.dj.giveUp()
        filling?.cancel()
        filling = null
        asked = false
    }
    /** Takes what the DJ chose, and hasn't played yet, out of the queue. */
    private fun dropped(): List<String> = (index + 1 until songs.size).filter { songs[it].id in whys }.reversed().map { songs.removeAt(it).id }
    /** The DJ thinks again about what comes next. */
    private fun dropNext() {
        stopChoosing()
        val gone = dropped()
        list?.let { of -> app.scope.launch(writing) { app.library.takeBack(of, gone) } }
        app.changed()
    }

    private fun learn(song: Song, what: What, value: Double) {
        app.wishes.played()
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
            listenTo(song)
        }
    }

    /** Listens to a song they love, so that the DJ knows what it is they love about it. */
    fun hear(song: Song) { app.scope.launch { listenTo(song) } }
    private suspend fun listenTo(song: Song) = withContext(hearing) {
        if (app.library.sound(song.id) == null) try { app.ear.listen(song)?.let { app.library.heard(song, it) } } catch (e: Exception) { App.log("Couldn't listen to ${song.id}", e) }
    }

    // -- the player tells
    private fun ended() {
        playing = false
        if (quiz) { state = State.ENDED; return }
        // (a song that was skipped while the DJ was choosing is not finished)
        if (!waiting) song?.let(::finished)
        if (hasNext) { start(index + 1); fill() }
        else { state = State.ENDED; fill(because = true) }
    }

    private var failedAt = 0L

    private fun failed(e: Exception) {
        val now = song ?: return
        App.log("Couldn't play ${now.id}", e)
        failedAt = position
        playing = false
        state = State.IDLE
        val saved = app.library.downloads()[now.id]
        // a download that broke: stream it again
        if (saved != null && e !is NoSound) {
            app.library.downloaded(now, null)
            return start(index, failedAt)
        }
        // (once more: YouTube often only refuses now and then)
        if (e !is NoSound && !app.offline && again != now.id) {
            again = now.id
            return start(index, failedAt)
        }
        if (app.offline || quiz || e is NoSound || ++failures > 3 || !hasNext) {
            wanted = false
            return app.say(app.explain(e))
        }
        // (one song that YouTube doesn't give out is no reason to stop)
        start(index + 1)
        fill()
    }

    private companion object { const val AHEAD = 1 }
}
