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
    /** [near]: the genre of the song it was found with. */
    private class Found(val song: Song, val why: String, val fresh: Boolean, val near: String?)

    private val pool = LinkedHashMap<String, Found>()  // by Song.key
    private val near = LinkedHashMap<String, Found>()  // the same, of songs that go well with one playlist
    private var nearTo = setOf<String>()
    private val used = ArrayDeque<String>()  // keys of what was chosen lately, newest last
    private val recentArtists = ArrayDeque<String>()
    private val deaf = HashSet<String>()  // couldn't be listened to
    private val recentKinds = ArrayDeque<String>()

    /** The genre of a song: where it was found, or else what it sounds like. */
    private fun kind(song: Song): String? = song.genre ?: library.sound(song.id)?.let { sound ->
        Genres.ALL.map { it.name to (sound.getOrNull(Sounds.NAMES.indexOf(it.sound ?: return@map it.name to 0f)) ?: 0f) }
            .maxBy { it.second }.takeIf { it.second > 0.15f }?.first
    }

    /**
     * Keeps one song from deciding about a whole genre. How often a genre may come grows with the number
     * of its songs they liked (songs played to the end count a little), and an opinion about a genre
     * counts for more the more of its songs it's based on.
     */
    private inner class Mix(opinions: List<Opinion>) {
        private val kinds = opinions.mapNotNull { o -> kind(o.song)?.let { it to o } }.groupBy({ it.first }, { it.second })
        private val good = kinds.mapValues { (_, all) -> all.sumOf { if (it.liked > 0.3) 1.0 else if (it.liked > -0.1) 0.5 else 0.0 } }

        fun score(guess: Double, kind: String?, there: Int, of: Int): Double {
            val known = kinds[kind]?.size ?: 0
            val room = of * (0.1 + 0.06 * (good[kind] ?: 0.0))
            return guess * (known + 1) / (known + 2) - CROWD * (there + 1 - room).coerceAtLeast(0.0)
        }
    }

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

        val mix = Mix(opinions)
        val out = ArrayList<Pick>()
        var failure: Exception? = null
        for (turn in 0 until count) {
            var tries = 0
            // (a look around for almost every song: what's left over is what wasn't good enough before)
            while ((tries == 0 && turn % 2 == 0 || choices(pool, blocked, known).size < ENOUGH) && tries++ < 6) {
                try { if (fitting.isEmpty()) search(taste, opinions) else searchNear(fitting) } catch (e: Exception) { failure = e }
            }
            val found = choose(taste, mix, fitting, choices(pool, blocked, known)) ?: break
            val key = found.song.key
            pool.remove(key)
            blocked += key
            used.addLast(key)
            while (used.size > REMEMBER) used.removeFirst()
            recentArtists.addLast(found.song.artist.lowercase())
            while (recentArtists.size > 3) recentArtists.removeFirst()
            (kind(found.song) ?: found.near)?.let(recentKinds::addLast)
            while (recentKinds.size > KINDS) recentKinds.removeFirst()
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
            try { if (look % 2 == 0) search(taste, opinions) else searchOther(taste) } catch (e: Exception) { failure = e }
            if (look >= 4 && pool.isEmpty()) break
        }
        val mix = Mix(opinions)
        fun List<Found>.varied(score: (Song) -> Double, most: Int): List<Found> {
            val artists = HashMap<String, Int>()
            val kinds = HashMap<String?, Int>()
            val left = mapTo(ArrayList()) { Triple(it, score(it.song), kind(it.song) ?: it.near) }
            val out = ArrayList<Found>()
            while (out.size < most && left.isNotEmpty()) {
                val best = left.maxBy { (f, guess, kind) ->
                    mix.score(guess, kind, kinds[kind] ?: 0, most) - if ((artists[f.song.artist.lowercase()] ?: 0) >= 2) 10.0 else 0.0
                }
                left.remove(best)
                out += best.first
                kinds.merge(best.third, 1, Int::plus)
                artists.merge(best.first.song.artist.lowercase(), 1, Int::plus)
            }
            return out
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
        val dice = random.nextDouble()
        when {
            liked.isNotEmpty() && dice < 0.45 -> {
                val seed = liked[random.nextInt(liked.size)].song
                // (what goes well with a song doesn't have to be the same genre)
                add(source.similar(seed), "Goes well with ${seed.title}", near = kind(seed))
            }
            liked.isNotEmpty() && dice < 0.55 ->
                add(liked.shuffled(random).take(3).map { it.song }, "One you know", fresh = false)
            creators.isNotEmpty() && dice < 0.75 -> creators[random.nextInt(creators.size)].let { add(source.byCreator(it), "You like $it") }
            else -> {
                // the genre one believable version of their taste likes best
                val imagined = taste.imagine(random)
                val genre = Genres.ALL.maxBy { imagined(Song("", "", "", 0, "", it.name)) + random.nextDouble() * 0.05 }
                val sure = taste.songs >= 5 && taste.guess(Song("", "", "", 0, "", genre.name)) > 0.15
                add(source.genre(genre).map { it.copy(genre = genre.name) }, if (sure) "You like ${genre.name}" else "Something new: ${genre.name}")
            }
        }
        // (old leftovers make room)
        while (pool.size > 300) pool.remove(pool.keys.first())
    }

    /** From the genre that they'd like best of those that aren't in the pool yet, for a mixed playlist. */
    private fun searchOther(taste: Taste) {
        val there = pool.values.groupingBy { kind(it.song) ?: it.near }.eachCount()
        val imagined = taste.imagine(random)
        val genre = Genres.ALL.filter { (there[it.name] ?: 0) < 5 }.ifEmpty { Genres.ALL }.maxBy { imagined(Song("", "", "", 0, "", it.name)) }
        add(source.genre(genre).map { it.copy(genre = genre.name) }, "Something new: ${genre.name}")
    }

    /** The same for a playlist: from one of its songs, or one of its artists. */
    private fun searchNear(songs: List<Song>) {
        val seed = songs[random.nextInt(songs.size)]
        val found = if (random.nextDouble() < 0.8) source.similar(seed) else source.byCreator(seed.artist)
        add(found, "Goes well with ${seed.title}", pool = near)
        while (near.size > 300) near.remove(near.keys.first())
    }

    private fun add(songs: List<Song>, why: String, fresh: Boolean = true, pool: MutableMap<String, Found> = this.pool, near: String? = null) {
        for (s in songs.filter { it.pickable }.shuffled(random).take(15)) if (s.key !in pool) pool[s.key] = Found(s, why, fresh, near)
    }

    private fun choose(taste: Taste, mix: Mix, fitting: List<Song>, choices: List<Found>): Found? {
        if (choices.isEmpty()) return null
        // (in a playlist, a daring choice would be a wrong one)
        val daring = if (fitting.isEmpty()) 1.0 else 0.4
        val imagined = taste.imagine(random, daring)
        fun score(f: Found, guess: Double): Double {
            val kind = kind(f.song) ?: f.near
            return (if (fitting.isEmpty()) mix.score(guess, kind, recentKinds.count { it == kind }, KINDS) else guess) -
                if (f.song.artist.lowercase() in recentArtists) 1.0 else 0.0
        }
        // listen to the most promising ones before choosing
        val best = choices.sortedByDescending { score(it, imagined(it.song)) }.take(LISTEN)
        listen(best.map { it.song }, patience / 3)
        val heard = if (ear.ahead) best.filter { library.sound(it.song.id) != null } else best
        if (heard.isEmpty()) return best.first()
        val wiser = library.taste(fitting, mood).imagine(random, daring)
        return heard.maxBy { score(it, wiser(it.song)) }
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
        const val KINDS = 10
        const val CROWD = 0.2
    }
}

/**
 * Getting to know somebody: songs of very different genres (and by the creators they named) to rate
 * from 1 to 10, for as long as they want. Later songs are the ones the DJ would learn the most from.
 */
class Quiz(private val library: Library, private val source: Source, private val ear: Ear, private val random: Random = Random(), private val mood: Long = library.mood) {
    private val creators = ArrayDeque(library.creators(mood).shuffled(random))
    private val genres = ArrayList(Genres.ALL)
    // (nor the songs they rated another time)
    private val shown = library.events().filter { it.mood == mood && it.what == What.RATED }.mapNotNullTo(HashSet()) { library.song(it.song)?.key }
    private val liked = ArrayList<Song>()
    private val ratings = LinkedHashMap<String, MutableList<Int>>()  // of each genre
    private var turn = 0
    var rated = 0
        private set
    /** Whether the DJ knows enough for a playlist (going on makes it better). */
    val enough: Boolean get() = rated >= ENOUGH
    val progress: String get() = if (enough) "$rated songs rated. Go on for as long as you like: the more, the better the DJ knows you." else "$rated of $ENOUGH songs rated"

    /** The next song to rate. */
    @Synchronized
    fun next(): Song {
        var failure: Exception? = null
        repeat(8) {
            val song = try { candidate() } catch (e: Exception) { failure = e; null }
            if (song != null) {
                shown += song.key
                turn++
                return song
            }
        }
        throw NoMusic("No music found", failure)
    }

    private fun candidate(): Song? {
        if (genres.isEmpty()) genres.addAll(Genres.ALL)
        // every third song is by a creator they named
        if (turn % 3 == 1 && creators.isNotEmpty()) return source.byCreator(creators.removeFirst()).choose()
        // one song says little about a genre: another one of those they loved or hated
        val again = synchronized(ratings) { if (turn >= 8 && turn % 3 == 2) ratings.entries.firstOrNull { it.value.size == 1 && it.value[0] !in 4..7 }?.key else null }
        if (again != null) of(Genres.ALL.first { it.name == again })?.let { return it }
        // later also songs that go well with the ones they gave a high rating
        val seed = synchronized(liked) { if (turn >= MIX && turn % 2 == 0 && liked.isNotEmpty()) liked[random.nextInt(liked.size)] else null }
        if (seed != null) source.similar(seed).choose()?.let { return it }
        if (turn >= MIX && creators.isEmpty() && turn % 9 == 1) creators.addAll(library.creators(mood).shuffled(random))
        // the first ones go down the list; after that, the genre the DJ is least sure about
        val genre = if (turn < 6) genres.first() else library.taste(mood = mood).let { t ->
            genres.maxBy { g -> t.doubt(Song("", "", "", 0, "", g.name)) + 0.3 * t.guess(Song("", "", "", 0, "", g.name)) }
        }
        genres.remove(genre)
        return of(genre)
    }

    private fun of(genre: Genre) = source.genre(genre).map { it.copy(genre = genre.name) }.choose()

    /** (one of the first ones: those are the best known) */
    private fun List<Song>.choose() = filter { it.pickable && it.key !in shown }.take(12).shuffled(random).firstOrNull()

    /** [rating] 1 to 10, or null for "I can't say". */
    fun rate(song: Song, rating: Int?) {
        if (rating == null) return
        require(rating in 1..10)
        rated++
        song.genre?.let { synchronized(ratings) { ratings.getOrPut(it, ::ArrayList) += rating } }
        if (rating >= 7) synchronized(liked) { liked += song }
        library.happened(song, What.RATED, rating.toDouble(), mood)
    }

    /** Listens to a rated song, so that the DJ knows what it is they liked about it. */
    fun hear(song: Song) {
        if (library.sound(song.id) == null) ear.listen(song)?.let { library.heard(song, it) }
    }

    companion object {
        const val ENOUGH = 8
        private const val MIX = 15
    }
}
