// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A song the DJ chose, and why, in words for the person. */
data class Pick(val song: Song, val why: String)

/** The internet didn't give the DJ anything to play. */
class NoMusic(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Chooses music, one song after the other: each by what [Taste] learned, by what played before it, and
 * by what the person wished for ([Wishes]). It looks for songs near what the person likes (and sometimes far from it), listens
 * to the most promising ones, and picks.
 */
class Dj(private val library: Library, private val source: Source, private val ear: Ear, private val random: Random = Random(), private val mood: Long = library.mood,
         private val patience: Long = 75_000, private val wishes: Wishes = Wishes(library)) {
    /** [topics]: the wishes it was found for. [from]: the song it's said to be like. */
    private class Found(val song: Song, val why: String, val fresh: Boolean, val topics: Set<String> = emptySet(), val from: Song? = null)

    private val pool = LinkedHashMap<String, Found>()  // by Song.key
    private val near = LinkedHashMap<String, Found>()  // the same, of songs that go well with one playlist
    private var nearTo = setOf<String>()
    private val used = ArrayDeque<String>()  // keys of what was chosen lately, newest last
    private val recentArtists = ArrayDeque<String>()
    private val deaf = HashSet<String>()  // couldn't be listened to
    /** Somebody waits for the song that's being chosen: it takes what it has heard so far. */
    @Volatile var hurry = false
    /** Nobody wants the song that's being chosen any more. */
    @Volatile private var useless = false
    fun giveUp() { useless = true }

    /**
     * The next songs, best first in the order to play them. [avoid]: what's in the queue already.
     * [of]: the playlist that goes on with songs that go well with it.
     */
    @Synchronized
    fun pick(count: Int, avoid: List<Song> = emptyList(), of: Playlist? = null): List<Pick> {
        useless = false
        // (the person's own songs say what it's about: following the DJ's would lead further and further away)
        val disliked = if (of == null) emptySet() else library.opinions(mood).filter { it.liked < -0.2 }.mapTo(HashSet()) { it.song.id }
        val fitting = library.songs(of?.run { songs - byDj - disliked }.orEmpty()).ifEmpty { library.songs(of?.songs.orEmpty()) }
        // (it has to know how they sound; a few each time is enough)
        listen(fitting.filter { library.sound(it.id) == null && it.id !in deaf }.shuffled(random).take(LISTEN), patience / 3)
        // the same for songs they love that never played here: named by the person, or loved on another device
        if (fitting.isEmpty() && !hurry) listen(library.opinions(mood).filter { it.liked > 0.3 && library.sound(it.song.id) == null && it.song.id !in deaf }.sortedByDescending { it.liked * it.weight }.take(LISTEN).map { it.song }, patience / 3)
        val taste = library.taste(fitting, mood)
        val pool = if (fitting.isEmpty()) pool else near
        if (fitting.isNotEmpty()) {
            val ids = fitting.mapTo(HashSet()) { it.id }
            // (another playlist than last time)
            if (nearTo.none { it in ids }) near.clear()
            nearTo = ids
        }
        val blocked = avoid.mapTo(HashSet()) { it.key }
        blocked += used
        library.songs(of?.songs.orEmpty()).mapTo(blocked) { it.key }
        val never = Never(library, mood, fitting)
        val opinions = library.opinions(mood)
        for (o in opinions) if (o.liked < -0.2) blocked += o.song.key
        val known = opinions.mapTo(HashSet()) { it.song.key }
        if (recentArtists.isEmpty()) avoid.takeLast(2).forEach { recentArtists.addLast(it.artist.lowercase()) }

        val out = ArrayList<Pick>()
        var failure: Exception? = null
        versions = wantsVersions(opinions)
        for (turn in 0 until count) {
            // a song they asked for by its name isn't a matter of taste
            val named = try { byName(avoid + out.map { it.song }) } catch (e: Exception) { failure = e; null }
            if (named != null) {
                pool.remove(named.song.key)
                blocked += named.song.key
                chosen(named.song)
                out += named
                continue
            }
            var tries = 0
            // what the person wished for comes first: as sure as it is strong
            val wish = wishes.all.filter { it.more }.shuffled(random).firstOrNull { random.nextDouble() < it.strength }
            if (wish != null) try { searchFor(wish, pool) } catch (e: Exception) { failure = e }
            // (a look around for almost every song: what's left over is what wasn't good enough before)
            var found: Found?
            var checks = 0
            while (true) {
                found = null
                // (once more when everything it listened to turned out to be what they never want to hear)
                for (attempt in 0 until if (never.topics.isEmpty()) 1 else 4) {
                    while ((tries == 0 && turn % 2 == 0 || choices(pool, blocked, known, never).size < ENOUGH) && tries++ < 6 + attempt) {
                        try { if (fitting.isEmpty()) search(taste, opinions, never) else searchNear(fitting) } catch (e: Exception) { failure = e }
                    }
                    found = choose(taste, fitting, choices(pool, blocked, known, never), Moment(avoid.lastOrNull(), flows = fitting.isEmpty(), never), never)
                    if (found != null) break
                }
                // somebody's copy of a song: the real one instead
                val copy = found?.takeIf { !versions && !useless && it.song.key !in known && !askedFor(it.song) && checks++ < 4 } ?: break
                val real = source.original(copy.song, if (hurry) HURRY / 2 else HURRY * 2) ?: break
                pool.remove(copy.song.key)
                blocked += copy.song.key
                if (real.key !in blocked && !never.blocks(real)) { found = Found(real, copy.why, copy.fresh, copy.topics, copy.from); break }
            }
            if (found == null) break
            val key = found.song.key
            pool.remove(key)
            blocked += key
            chosen(found.song)
            out += Pick(found.song, wished(found) ?: found.why)
        }
        if (out.isEmpty()) throw NoMusic("No music found", failure)
        return out
    }

    /** They wished for more of whoever it's by. */
    private fun askedFor(song: Song) = wishes.all.any { it.more && it.topic.isName && song.artist.contains(it.topic.name, ignoreCase = true) } ||
        library.creators(mood).any { song.artist.equals(it, ignoreCase = true) }

    private fun chosen(song: Song) {
        used.addLast(song.key)
        while (used.size > REMEMBER) used.removeFirst()
        recentArtists.addLast(song.artist.lowercase())
        while (recentArtists.size > 3) recentArtists.removeFirst()
    }

    /** Remixes, covers, sped-up versions...: only for somebody who asked for them, or loves one. */
    @Volatile private var versions = false
    private fun wantsVersions(opinions: List<Opinion>) = opinions.any { it.liked > 0.3 && it.song.version } ||
        (library.creators(mood) + library.kinds(mood) + wishes.all.filter { it.more }.map { it.topic.name }).any(Song::wantsVersion)

    /** "How to train your dragon": the first song YouTube has for it, without any thinking. [avoid]: what's in the queue already. */
    private fun byName(avoid: List<Song>): Pick? {
        wishes.request?.let { asked ->
            wishes.meant(asked, source.search(asked.text).take(3).firstOrNull { Song.named(it, asked.text) && (!it.version || Song.wantsVersion(asked.text)) })
        }
        for (w in wishes.all.filter { it.more && it.topic.isName }.sortedByDescending { it.strength }) {
            val topic = w.topic
            if (!topic.looked) wishes.found(topic, top(topic.name))
            val song = topic.top ?: continue
            // (just asked for: then it may have played before, but not right now)
            if ((if (w.strength == 1.0) avoid.takeLast(2) else avoid).none { it.key == song.key }) return Pick(song, "You asked for ${topic.name}")
            // (one song was asked for, and not an hour of the same)
            if (topic.once) wishes.forget(w)
        }
        return null
    }
    /** The first song YouTube has for a name; null when it's somebody's name: then any song of theirs may be the right one. */
    private fun top(name: String): Song? {
        if (whole(name) != name || (library.creators(mood) + library.artists()).any { it.equals(name, ignoreCase = true) }) return null
        val first = source.search(name).filter { it.seconds in 30..1200 && (!it.version || Song.wantsVersion(name)) }.let { all -> all.firstOrNull { it.pickable } ?: all.firstOrNull() } ?: return null
        return first.takeIf { !it.artist.contains(name, ignoreCase = true) || it.title.contains(name, ignoreCase = true) }
    }

    /** A playlist of songs that aren't alike too much: at most two by the same artist. */
    @Synchronized
    fun playlist(count: Int): List<Song> {
        val opinions = library.opinions(mood)
        val taste = library.taste(mood = mood)
        val blocked = opinions.filter { it.liked < -0.2 }.mapTo(HashSet()) { it.song.key }
        blocked += used
        val known = opinions.mapTo(HashSet()) { it.song.key }
        val never = Never(library, mood)
        versions = wantsVersions(opinions)
        var failure: Exception? = null
        for (look in 0 until count) {
            if (look >= count / 3 && choices(pool, blocked, known, never).size >= count * 2) break
            try { search(taste, opinions, never) } catch (e: Exception) { failure = e }
            if (look >= 4 && pool.isEmpty()) break
        }
        fun List<Found>.varied(score: (Song) -> Double, most: Int): List<Found> {
            val artists = HashMap<String, Int>()
            val (first, rest) = map { it to score(it.song) }.sortedByDescending { it.second }.map { it.first }
                .partition { artists.merge(it.song.artist.lowercase(), 1, Int::plus)!! <= 2 }
            return (first + rest).take(most)
        }
        val best = choices(pool, blocked, known, never).varied(taste.imagine(random), count * 3 / 2)
        listen(best.map { it.song }, patience)
        val guess = library.taste(mood = mood)::guess
        // (on a slow phone, the songs it had no time for fill up the end of the list, by their genre)
        val right = real(best.filter { !never.blocks(it.song) }, blocked)
        listen(right.map { it.song }, patience / 3)
        val out = right.filter { it.song.id !in deaf }.ifEmpty { right }
            .varied({ guess(it) - if (library.sound(it.id) == null) 100.0 else 0.0 }, count)
        if (out.isEmpty()) throw NoMusic("No music found", failure)
        for (f in out) { pool.remove(f.song.key); used.addLast(f.song.key) }
        while (used.size > REMEMBER) used.removeFirst()
        return out.map { it.song }.shuffled(random)
    }

    /** The same songs, with the real one for each that's somebody's copy. */
    private fun real(all: List<Found>, blocked: Set<String>): List<Found> {
        if (versions) return all
        val answers = ears.invokeAll(all.map { f -> Callable { if (f.fresh) source.original(f.song) else null } }, 15, TimeUnit.SECONDS)
        return all.zip(answers).mapNotNull { (f, answer) ->
            val real = if (answer.isCancelled) null else answer.get()
            if (real == null) f else if (real.key in blocked) null else Found(real, f.why, f.fresh, f.topics, f.from)
        }.distinctBy { it.song.key }
    }

    private fun choices(pool: Map<String, Found>, blocked: Set<String>, known: Set<String>, never: Never): List<Found> =
        // (songs they know come back only when the DJ brings them back on purpose)
        pool.values.filter { it.song.key !in blocked && (it.song.key !in known || !it.fresh) && !never.blocks(it.song) }

    /** Puts more songs into the pool, from one randomly chosen direction. */
    private fun search(taste: Taste, opinions: List<Opinion>, never: Never) {
        // (a song played to the end is neutral, so it's never a reason to look for more like it)
        val liked = opinions.filter { it.liked > 0.3 }
        val creators = library.creators(mood)
        val kinds = library.kinds(mood)
        val dice = random.nextDouble()
        when {
            liked.isNotEmpty() && dice < 0.45 -> {
                val seed = liked[random.nextInt(liked.size)].song
                // (what goes well with a song doesn't have to be the same genre)
                add(source.similar(seed), "Goes well with ${seed.title}", from = seed)
            }
            liked.isNotEmpty() && dice < 0.55 ->
                add(liked.shuffled(random).take(3).map { it.song }, "One you know", fresh = false)
            creators.size + kinds.size > 0 && dice < 0.75 -> random.nextInt(creators.size + kinds.size).let { i ->
                if (i < creators.size) add(source.byCreator(creators[i]), "You like ${creators[i]}")
                else Genres.of(kinds[i - creators.size]).let { g -> add(source.genre(g).map { it.copy(genre = g.name) }, "You like ${g.label}") }
            }
            else -> {
                // the genre one believable version of their taste likes best
                val imagined = taste.imagine(random)
                val genre = Genres.ALL.filter { !never.blocks(it) }.ifEmpty { Genres.ALL }.maxBy { imagined(Song("", "", "", 0, "", it.name)) + random.nextDouble() * 0.05 }
                val sure = taste.songs >= 5 && taste.guess(Song("", "", "", 0, "", genre.name)) > 0.15
                add(source.genre(genre).map { it.copy(genre = genre.name) }, if (sure) "You like ${genre.label}" else "Something new: ${genre.label}")
            }
        }
        // (old leftovers make room)
        while (pool.size > 300) pool.remove(pool.keys.first())
    }

    /** The same for a playlist: from one of its songs, or one of its artists. */
    private fun searchNear(songs: List<Song>) {
        val seed = songs[random.nextInt(songs.size)]
        val found = if (random.nextDouble() < 0.8) source.similar(seed) else source.byCreator(seed.artist)
        add(found.filter { it.name != seed.name }, "Goes well with ${seed.title}", pool = near)
        while (near.size > 300) near.remove(near.keys.first())
    }

    /** Looks for what they wished for. */
    private fun searchFor(wish: Wish, pool: MutableMap<String, Found>) {
        val topic = wish.topic
        val found = when {
            topic.song != null -> source.similar(topic.song)
            // (they want more of what they named: now what goes well with it)
            topic.top != null -> source.similar(topic.top!!)
            topic.genre != null -> source.genre(topic.genre).map { if (topic.isGenre) it.copy(genre = topic.genre.name) else it }
            else -> source.byCreator(whole(topic.name))
        }
        // (they asked for it, so it may also be one they know)
        for (s in found.filter { it.pickable && (versions || !it.version) && it.name != (topic.song ?: topic.top)?.name }.shuffled(random).take(20)) {
            val old = pool.remove(s.key)
            pool[s.key] = Found(old?.song ?: s, old?.why ?: "You wished: ${wish.words}", false, old?.topics.orEmpty() + topic.name, old?.from)
        }
    }
    /** "walker" is Alan Walker for somebody who likes him. */
    private fun whole(name: String): String {
        fun fits(artist: String) = Regex("(^|\\W)${Regex.escape(name)}(\\W|$)", RegexOption.IGNORE_CASE).containsMatchIn(artist)
        return library.creators(mood).firstOrNull(::fits)
            ?: library.opinions(mood).filter { it.liked > 0.3 && fits(it.song.artist) }.groupingBy { it.song.artist }.eachCount().maxByOrNull { it.value }?.key ?: name
    }

    /** How much a song is what a wish is about, 0 to 1. */
    private fun fits(topic: Topic, f: Found, sound: FloatArray?, all: List<FloatArray>): Double {
        val song = f.song
        if (topic.song != null) return maxOf(if (topic.name in f.topics) 0.6 else 0.0, if (song.artist == topic.song.artist) 0.7 else 0.0)
        if (topic.genre == null) return when {
            song.artist.contains(topic.name, ignoreCase = true) -> 1.0
            song.title.contains(topic.name, ignoreCase = true) -> 0.6
            topic.name in f.topics -> 0.5
            else -> 0.0
        }
        val told = if (topic.isGenre && song.genre == topic.genre.name || topic.name in f.topics) 0.6 else 0.0
        if (sound == null || topic.sounds.isEmpty()) return told
        val heard = topic.heard(sound, all)
        return if (topic.isGenre) maxOf(told, heard) else minOf(1.0, told / 2 + heard * 0.75)
    }

    private fun wished(f: Found): String? {
        val sound = library.sound(f.song.id)
        val all = library.sounds()
        return wishes.all.filter { it.more && fits(it.topic, f, sound, all) >= 0.35 }.maxByOrNull { it.strength }?.let { "You wished: ${it.words}" }
    }

    /** What matters only for the very next song: the wishes, and what played before. [last]: what plays now.
     * [flows]: the way from song to song counts (in a playlist, what fits the playlist does). */
    private inner class Moment(last: Song?, private val flows: Boolean, private val never: Never) {
        /** Feelings can only be heard, so it takes listening to more songs. */
        val listen get() = if (now.any { it.topic.sounds.isNotEmpty() && !it.topic.isGenre && it.strength > 0.3 }) LISTEN + 4 else LISTEN
        private val now = wishes.all
        private val all = library.sounds()
        private val average = FloatArray(Sounds.SIZE) { i -> if (all.isEmpty()) 0f else (all.sumOf { it[i].toDouble() } / all.size).toFloat() }
        private val before = library.played(6, mood)
        // (newest first; what was skipped isn't something to go on from)
        private val kept = (listOfNotNull(last) + before.filter { !it.second }.map { it.first }).distinctBy { it.id }.mapNotNull { library.sound(it.id) }.take(4)
        private val skipped = before.take(3).filter { it.second && it.first.id != last?.id }.mapNotNull { library.sound(it.first.id) }

        private fun alike(a: FloatArray, b: FloatArray): Double {
            var ab = 0.0; var aa = 1e-6; var bb = 1e-6
            for (i in a.indices) { val x = (a[i] - average[i]).toDouble(); val y = (b[i] - average[i]).toDouble(); ab += x * y; aa += x * x; bb += y * y }
            return ab / kotlin.math.sqrt(aa * bb)
        }

        /** [f] is about somebody they want to hear more of. */
        fun askedFor(f: Found) = now.any { it.more && it.topic.genre == null && it.topic.song == null && f.song.artist.contains(it.topic.name, ignoreCase = true) }

        fun score(f: Found): Double {
            val sound = library.sound(f.song.id)
            var wish = 0.0
            for (w in now) wish += (if (w.more) WISH else -WISH * 1.3) * w.strength * fits(w.topic, f, sound, all)
            // (what was only a little of what they never want to hear)
            for (t in never.topics) wish -= WISH * 1.3 * fits(t, f, sound, all)
            if (sound == null || !flows) return wish
            // a smooth way on from the last song, away from what was just skipped, and something else after a while of the same
            var flow = 0.0
            kept.firstOrNull()?.let { flow += 0.25 * alike(it, sound) }
            for ((i, s) in skipped.withIndex()) flow -= maxOf(0.0, alike(s, sound)) * (1.2 - 0.4 * i)
            if (wish <= 0.3 && kept.size >= 4 && kept.all { alike(it, sound) > 0.5 }) flow -= 0.6
            return wish + flow
        }
    }

    private fun add(songs: List<Song>, why: String, fresh: Boolean = true, pool: MutableMap<String, Found> = this.pool, from: Song? = null) {
        for (s in songs.filter { it.pickable && (versions || !fresh || !it.version) && it.name != from?.name }.shuffled(random).take(15)) if (s.key !in pool) pool[s.key] = Found(s, why, fresh, from = from)
    }

    private fun choose(taste: Taste, fitting: List<Song>, choices: List<Found>, moment: Moment, never: Never): Found? {
        if (choices.isEmpty()) return null
        // (in a playlist, a daring choice would be a wrong one)
        val daring = if (fitting.isEmpty()) 1.0 else 0.4
        val imagined = taste.imagine(random, daring)
        // (nobody listened to it yet: then it's probably as good as the song it's said to be like, and not just any song of its genre)
        fun guess(taste: (Song) -> Double, f: Found) = if (f.from == null || library.sound(f.song.id) != null) taste(f.song) else (taste(f.song) + taste(f.from)) / 2
        fun score(taste: (Song) -> Double, f: Found) = guess(taste, f) + moment.score(f) - if (f.song.artist.lowercase() !in recentArtists) 0.0 else if (moment.askedFor(f)) 0.2 else 1.0
        // listen to the most promising ones before choosing
        val best = choices.map { it to score(imagined, it) }.sortedByDescending { it.second }.take(moment.listen).map { it.first }
        listen(best.map { it.song }, patience / 3)
        val heard = if (ear.ahead) best.filter { library.sound(it.song.id) != null } else best
        if (heard.isEmpty()) return best.first()
        val right = heard.filter { !never.blocks(it.song) }.ifEmpty { return null }
        val wiser = library.taste(fitting, mood).imagine(random, daring)
        return right.maxBy { score(wiser, it) }
    }

    /** Listens to the songs that weren't heard yet, several at once, for at most [time] milliseconds. */
    private fun listen(songs: List<Song>, time: Long) {
        if (!ear.ahead) return
        val new = songs.filter { it.id !in deaf && library.sound(it.id) == null }
        val sounds = ArrayList<Pair<Song, FloatArray>>()
        if (new.isEmpty()) return
        val all = new.map { song -> ears.submit(Callable { try { ear.listen(song) } catch (e: Exception) { null } }) }
        val start = System.nanoTime()
        while (all.any { !it.isDone }) {
            val passed = (System.nanoTime() - start) / 1_000_000
            if (useless || passed >= (if (hurry) minOf(time, HURRY) else time)) break
            Thread.sleep(20)
        }
        for ((song, answer) in new.zip(all)) {
            if (!answer.isDone) { answer.cancel(true); continue }  // no time left for this one
            val sound = answer.get()
            if (sound != null) sounds += song to sound else deaf += song.id
        }
        if (sounds.isNotEmpty()) library.heard(sounds)
    }

    internal companion object {
        val ears = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) { Thread(it, "ear").apply { isDaemon = true } }
        const val ENOUGH = 12
        const val LISTEN = 6
        const val REMEMBER = 60
        const val WISH = 2.5
        const val HURRY = 3000L
    }
}

/**
 * Getting to know somebody: songs of every kind and by every creator they named, and of very
 * different genres, to rate from 1 to 10, for as long as they want. A genre they gave low ratings comes back until it's sure
 * that they don't like it (several songs, all by different artists), and then never again. The more
 * is sure, the more it's about which music they like of the genres they do like.
 */
class Quiz(private val library: Library, private val source: Source, private val ear: Ear, private val random: Random = Random(), private val mood: Long = library.mood) {
    private val creators = ArrayDeque(library.creators(mood).shuffled(random))
    // (nor the songs they rated another time)
    private val shown = HashSet<String>()
    private val liked = ArrayList<Song>()
    private val loved = ArrayDeque<Song>()  // nothing like them was asked yet
    private val tried = LinkedHashMap<String, ArrayList<Pair<String, Int>>>()  // the artists and ratings of each genre
    private val artists = HashMap<String, ArrayList<Int>>()  // the ratings of each artist
    private var turn = 0
    private val never = Never(library, mood)
    private val genres = Genres.ALL.filter { !never.blocks(it) }.ifEmpty { Genres.ALL }
    var rated = 0
        private set
    /** Whether the DJ knows enough for a playlist (going on makes it better). */
    val enough: Boolean get() = rated >= ENOUGH
    val progress: String get() = if (enough) "$rated songs rated. Go on for as long as you like: the more, the better the DJ knows you." else "$rated of $ENOUGH songs rated"

    init {
        for (e in library.events()) if (e.mood == mood && e.what == What.RATED) library.song(e.song)?.let { shown += it.key; learn(it, e.value.toInt()) }
        // (songs they love need no rating, but there may be more like them)
        for (o in library.opinions(mood)) if (o.liked > 0.3 && o.song.key !in shown) { shown += o.song.key; loved += o.song; liked += o.song }
        loved.shuffle(random)
    }
    // (what they named comes before everything else; what has no rating yet comes first)
    private val kinds = ArrayDeque(library.kinds(mood).shuffled(random).sortedBy { it in tried }.map(Genres::of))

    @Synchronized private fun learn(song: Song, rating: Int) {
        val artist = song.artist.lowercase()
        artists.getOrPut(artist, ::ArrayList) += rating
        song.genre?.let { tried.getOrPut(it, ::ArrayList) += artist to rating }
        if (rating >= HIGH) liked += song
    }

    /** The next song to rate. */
    @Synchronized
    fun next(): Song {
        var failure: Exception? = null
        val start = System.nanoTime()
        repeat(if (never.topics.isEmpty()) 8 else 14) {
            val song = try { candidate()?.let { source.original(it) ?: it }?.takeIf { it.key !in shown && !never.blocks(it) } } catch (e: Exception) { failure = e; null }
            turn++
            if (song != null) {
                shown += song.key
                // (YouTube doesn't say what a song is, so it listens to it before they have to)
                if (System.nanoTime() - start < 15e9 && !fine(song)) return@repeat
                return song
            }
        }
        throw NoMusic("No music found", failure)
    }

    private fun fine(song: Song): Boolean {
        if (never.topics.isEmpty() || creators().any { it.equals(song.artist, ignoreCase = true) }) return true
        if (ear.ahead && library.sound(song.id) == null && never.topics.any { it.sounds.isNotEmpty() }) {
            // (on a slow phone it's heard while it plays)
            try { Dj.ears.submit(Callable { hear(song) }).get(8, TimeUnit.SECONDS) } catch (e: Exception) { }
        }
        return !never.blocks(song)
    }
    private fun creators() = library.creators(mood)

    private fun candidate(): Song? {
        // every third song is by a creator they named
        if (turn >= 15 && creators.isEmpty() && turn % 9 == 1) creators.addAll(library.creators(mood).shuffled(random))
        if (turn % 3 == 1 && creators.isNotEmpty()) return creators.use { source.byCreator(it).choose() }
        // and until each had a song, the others are of the kinds they named (later one now and then)
        if (turn >= 15 && kinds.isEmpty() && turn % 9 == 4) library.kinds(mood).filter { !sure(tried[it].orEmpty()) }.takeIf { it.isNotEmpty() }?.let { kinds += Genres.of(it.random(random)) }
        if (kinds.isNotEmpty()) return kinds.use(::of)
        if (turn % 3 == 2 && loved.isNotEmpty()) loved.use { source.similar(it).choose() }?.let { return it }
        val new = genres.filter { it.name !in tried }
        // the first ones go down the list
        if (tried.size < 6 && new.isNotEmpty()) return of(new.first())
        // only low ratings so far, but too few to be sure: another one, by somebody else
        val doubtful = tried.entries.filter { (name, all) -> all.all { it.second <= LOW } && !sure(all) && !never.blocks(Genres.of(name)) }.map { it.key }
        val tune = liked.isNotEmpty() && tried.size >= 12
        return when {
            doubtful.isNotEmpty() && turn % 3 == 2 -> of(genre(doubtful.first()))
            tune && (turn % 2 == 0 || new.isEmpty()) -> tuned()
            new.isNotEmpty() -> library.taste(mood = mood).let { t ->
                // (the genre the DJ is least sure about)
                of(new.maxBy { g -> Song("", "", "", 0, "", g.name).let { t.doubt(it) + 0.3 * t.guess(it) } })
            }
            doubtful.isNotEmpty() -> of(genre(doubtful.first()))
            liked.isNotEmpty() -> tuned()
            else -> of(genres.filter { g -> !sure(tried[g.name].orEmpty()) }.ifEmpty { genres }.random(random))
        }
    }

    /** (when there's no answer, it gets another chance later) */
    private fun <T, R> ArrayDeque<T>.use(what: (T) -> R): R = removeFirst().let { try { what(it) } catch (e: Exception) { addLast(it); throw e } }

    private fun sure(all: List<Pair<String, Int>>) = all.all { it.second <= LOW } && all.map { it.first }.toSet().size >= SURE

    /** Finding out which music of a genre they like: near a song they liked, or something else of the same genre. */
    private fun tuned(): Song? {
        // (every genre they like gets its turn, also one with a single song so far)
        val seed = liked.groupBy { it.genre }.values.toList().random(random).random(random)
        val genre = seed.genre?.takeIf { random.nextDouble() < 0.4 }
        return if (genre != null) of(genre(genre)) else source.similar(seed).choose()
    }

    private fun genre(name: String) = Genres.of(name)
    private fun of(genre: Genre): Song? {
        val heard = tried[genre.name].orEmpty().mapTo(HashSet()) { it.first }
        val all = source.genre(genre).map { it.copy(genre = genre.name) }
        return all.filter { it.artist.lowercase() !in heard }.choose() ?: all.choose()
    }

    /** (one of the first ones: those are the best known; and nobody they only gave low ratings) */
    private fun List<Song>.choose() = filter { it.pickable && !it.version && !never.blocks(it) && it.key !in shown && artists[it.artist.lowercase()]?.all { r -> r <= LOW } != true }
        .take(12).shuffled(random).firstOrNull()

    private fun <T> List<T>.random(random: Random) = this[random.nextInt(size)]

    /** [rating] 1 to 10, or null for "I can't say". */
    fun rate(song: Song, rating: Int?) {
        if (rating == null) return
        require(rating in 1..10)
        rated++
        learn(song, rating)
        library.happened(song, What.RATED, rating.toDouble(), mood)
    }

    /** Listens to a rated song, so that the DJ knows what it is they liked about it. */
    fun hear(song: Song) {
        if (library.sound(song.id) == null) ear.listen(song)?.let { library.heard(song, it) }
    }

    companion object {
        const val ENOUGH = 8
        private const val HIGH = 7
        private const val LOW = 4
        private const val SURE = 3
    }
}
