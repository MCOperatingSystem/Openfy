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
 * Chooses music. It looks for songs near what the person likes (and sometimes far from it), listens
 * to the most promising ones, and picks with what [Taste] learned so far.
 */
class Dj(private val library: Library, private val source: Source, private val ear: Ear, private val random: Random = Random(), private val mood: Long = library.mood,
         private val patience: Long = 75_000) {
    private class Found(val song: Song, val why: String, val fresh: Boolean)

    private val pool = LinkedHashMap<String, Found>()  // by Song.key
    private val near = LinkedHashMap<String, Found>()  // the same, of songs that go well with one playlist
    private var nearTo = setOf<String>()
    private val used = ArrayDeque<String>()  // keys of what was chosen lately, newest last
    private val recentArtists = ArrayDeque<String>()
    private val deaf = HashSet<String>()  // couldn't be listened to

    /**
     * The next songs, best first in the order to play them. [avoid]: what's in the queue already.
     * [of]: the playlist that goes on with songs that go well with it.
     */
    @Synchronized
    fun pick(count: Int, avoid: List<Song> = emptyList(), of: Playlist? = null): List<Pick> {
        // (the person's own songs say what it's about: following the DJ's would lead further and further away)
        val disliked = if (of == null) emptySet() else library.opinions(mood).filter { it.liked < -0.2 }.mapTo(HashSet()) { it.song.id }
        val fitting = library.songs(of?.run { songs - byDj - disliked }.orEmpty()).ifEmpty { library.songs(of?.songs.orEmpty()) }
        // (it has to know how they sound; a few each time is enough)
        listen(fitting.filter { library.sound(it.id) == null && it.id !in deaf }.shuffled(random).take(LISTEN), patience / 3)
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
        val opinions = library.opinions(mood)
        for (o in opinions) if (o.liked < -0.2) blocked += o.song.key
        val known = opinions.mapTo(HashSet()) { it.song.key }
        if (recentArtists.isEmpty()) avoid.takeLast(2).forEach { recentArtists.addLast(it.artist.lowercase()) }

        val out = ArrayList<Pick>()
        var failure: Exception? = null
        for (turn in 0 until count) {
            var tries = 0
            // (a look around for almost every song: what's left over is what wasn't good enough before)
            while ((tries == 0 && turn % 2 == 0 || choices(pool, blocked, known).size < ENOUGH) && tries++ < 6) {
                try { if (fitting.isEmpty()) search(taste, opinions) else searchNear(fitting) } catch (e: Exception) { failure = e }
            }
            val found = choose(taste, fitting, choices(pool, blocked, known)) ?: break
            val key = found.song.key
            pool.remove(key)
            blocked += key
            used.addLast(key)
            while (used.size > REMEMBER) used.removeFirst()
            recentArtists.addLast(found.song.artist.lowercase())
            while (recentArtists.size > 3) recentArtists.removeFirst()
            out += Pick(found.song, found.why)
        }
        if (out.isEmpty()) throw NoMusic("No music found", failure)
        return out
    }

    /** A playlist of songs that aren't alike too much: at most two by the same artist. */
    @Synchronized
    fun playlist(count: Int): List<Song> {
        val opinions = library.opinions(mood)
        val taste = library.taste(mood = mood)
        val blocked = opinions.filter { it.liked < -0.2 }.mapTo(HashSet()) { it.song.key }
        blocked += used
        val known = opinions.mapTo(HashSet()) { it.song.key }
        var failure: Exception? = null
        for (look in 0 until count) {
            if (look >= count / 3 && choices(pool, blocked, known).size >= count * 2) break
            try { search(taste, opinions) } catch (e: Exception) { failure = e }
            if (look >= 4 && pool.isEmpty()) break
        }
        fun List<Found>.varied(score: (Song) -> Double, most: Int): List<Found> {
            val artists = HashMap<String, Int>()
            val (first, rest) = map { it to score(it.song) }.sortedByDescending { it.second }.map { it.first }
                .partition { artists.merge(it.song.artist.lowercase(), 1, Int::plus)!! <= 2 }
            return (first + rest).take(most)
        }
        val best = choices(pool, blocked, known).varied(taste.imagine(random), count * 3 / 2)
        listen(best.map { it.song }, patience)
        val guess = library.taste(mood = mood)::guess
        // (on a slow phone, the songs it had no time for fill up the end of the list, by their genre)
        val out = best.filter { it.song.id !in deaf }.ifEmpty { best }
            .varied({ guess(it) - if (library.sound(it.id) == null) 100.0 else 0.0 }, count)
        if (out.isEmpty()) throw NoMusic("No music found", failure)
        for (f in out) { pool.remove(f.song.key); used.addLast(f.song.key) }
        while (used.size > REMEMBER) used.removeFirst()
        return out.map { it.song }.shuffled(random)
    }

    private fun choices(pool: Map<String, Found>, blocked: Set<String>, known: Set<String>): List<Found> =
        // (songs they know come back only when the DJ brings them back on purpose)
        pool.values.filter { it.song.key !in blocked && (it.song.key !in known || !it.fresh) }

    /** Puts more songs into the pool, from one randomly chosen direction. */
    private fun search(taste: Taste, opinions: List<Opinion>) {
        // (a song played to the end is neutral, so it's never a reason to look for more like it)
        val liked = opinions.filter { it.liked > 0.3 }
        val creators = library.creators(mood)
        val kinds = library.kinds(mood)
        val dice = random.nextDouble()
        when {
            liked.isNotEmpty() && dice < 0.45 -> {
                val seed = liked[random.nextInt(liked.size)].song
                // (what goes well with a song doesn't have to be the same genre)
                add(source.similar(seed), "Goes well with ${seed.title}")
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
                val genre = Genres.ALL.maxBy { imagined(Song("", "", "", 0, "", it.name)) + random.nextDouble() * 0.05 }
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
        add(found, "Goes well with ${seed.title}", pool = near)
        while (near.size > 300) near.remove(near.keys.first())
    }

    private fun add(songs: List<Song>, why: String, fresh: Boolean = true, pool: MutableMap<String, Found> = this.pool) {
        for (s in songs.filter { it.pickable }.shuffled(random).take(15)) if (s.key !in pool) pool[s.key] = Found(s, why, fresh)
    }

    private fun choose(taste: Taste, fitting: List<Song>, choices: List<Found>): Found? {
        if (choices.isEmpty()) return null
        // (in a playlist, a daring choice would be a wrong one)
        val daring = if (fitting.isEmpty()) 1.0 else 0.4
        val imagined = taste.imagine(random, daring)
        fun score(f: Found) = imagined(f.song) - if (f.song.artist.lowercase() in recentArtists) 1.0 else 0.0
        // listen to the most promising ones before choosing
        val best = choices.sortedByDescending(::score).take(LISTEN)
        listen(best.map { it.song }, patience / 3)
        val heard = if (ear.ahead) best.filter { library.sound(it.song.id) != null } else best
        if (heard.isEmpty()) return best.first()
        val wiser = library.taste(fitting, mood).imagine(random, daring)
        return heard.maxBy { wiser(it.song) - if (it.song.artist.lowercase() in recentArtists) 1.0 else 0.0 }
    }

    /** Listens to the songs that weren't heard yet, several at once, for at most [time] milliseconds. */
    private fun listen(songs: List<Song>, time: Long) {
        if (!ear.ahead) return
        val new = songs.filter { it.id !in deaf && library.sound(it.id) == null }
        val sounds = ArrayList<Pair<Song, FloatArray>>()
        val all = ears.invokeAll(new.map { song -> Callable { try { ear.listen(song) } catch (e: Exception) { null } } }, time, TimeUnit.MILLISECONDS)
        for ((song, answer) in new.zip(all)) {
            if (answer.isCancelled) continue  // no time left for this one
            val sound = answer.get()
            if (sound != null) sounds += song to sound else deaf += song.id
        }
        if (sounds.isNotEmpty()) library.heard(sounds)
    }

    private companion object {
        val ears = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) { Thread(it, "ear").apply { isDaemon = true } }
        const val ENOUGH = 12
        const val LISTEN = 4
        const val REMEMBER = 60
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
    private val tried = LinkedHashMap<String, ArrayList<Pair<String, Int>>>()  // the artists and ratings of each genre
    private val artists = HashMap<String, ArrayList<Int>>()  // the ratings of each artist
    private var turn = 0
    var rated = 0
        private set
    /** Whether the DJ knows enough for a playlist (going on makes it better). */
    val enough: Boolean get() = rated >= ENOUGH
    val progress: String get() = if (enough) "$rated songs rated. Go on for as long as you like: the more, the better the DJ knows you." else "$rated of $ENOUGH songs rated"

    init {
        for (e in library.events()) if (e.mood == mood && e.what == What.RATED) library.song(e.song)?.let { shown += it.key; learn(it, e.value.toInt()) }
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
        repeat(8) {
            val song = try { candidate() } catch (e: Exception) { failure = e; null }
            turn++
            if (song != null) {
                shown += song.key
                return song
            }
        }
        throw NoMusic("No music found", failure)
    }

    private fun candidate(): Song? {
        // every third song is by a creator they named
        if (turn >= 15 && creators.isEmpty() && turn % 9 == 1) creators.addAll(library.creators(mood).shuffled(random))
        if (turn % 3 == 1 && creators.isNotEmpty()) return creators.use { source.byCreator(it).choose() }
        // and until each had a song, the others are of the kinds they named (later one now and then)
        if (turn >= 15 && kinds.isEmpty() && turn % 9 == 4) library.kinds(mood).filter { !sure(tried[it].orEmpty()) }.takeIf { it.isNotEmpty() }?.let { kinds += Genres.of(it.random(random)) }
        if (kinds.isNotEmpty()) return kinds.use(::of)
        val new = Genres.ALL.filter { it.name !in tried }
        // the first ones go down the list
        if (tried.size < 6) return of(new.first())
        // only low ratings so far, but too few to be sure: another one, by somebody else
        val doubtful = tried.entries.filter { (_, all) -> all.all { it.second <= LOW } && !sure(all) }.map { it.key }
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
            else -> of(Genres.ALL.filter { g -> !sure(tried[g.name].orEmpty()) }.ifEmpty { Genres.ALL }.random(random))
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
    private fun List<Song>.choose() = filter { it.pickable && it.key !in shown && artists[it.artist.lowercase()]?.all { r -> r <= LOW } != true }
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
