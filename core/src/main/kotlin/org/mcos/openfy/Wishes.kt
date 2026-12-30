// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

/**
 * What a wish is about: a genre ("jazz"), a feeling ("happy"), an instrument ("piano"), somebody or
 * anything else that can be searched for ("walker"), or the song that played ("more like this").
 */
class Topic internal constructor(
    val name: String,
    /** What the listening AI hears in such music. */
    internal val sounds: List<Int> = emptyList(),
    /** It's about music that doesn't sound like this ("instrumental": no singing). */
    internal val inverted: Boolean = false,
    /** How to search for it; null: it's somebody's name. */
    internal val genre: Genre? = null,
    /** It's one of [Genres.ALL]. */
    internal val isGenre: Boolean = false,
    internal val song: Song? = null,
) {
    /** For the name of a song, a film, a game...: the first song YouTube has for it. */
    @Volatile internal var top: Song? = null
    /** Whether YouTube was asked for [top]. */
    @Volatile internal var looked = false
    /** They asked for this one thing, and not for more of it: it's over when it has played. */
    @Volatile internal var once = false
    internal val isName get() = genre == null && song == null

    /** How much a song sounds like it, 0 to 1. [all]: how other songs sound. */
    internal fun heard(sound: FloatArray, all: List<FloatArray>): Double {
        if (sounds.isEmpty()) return 0.0
        if (inverted) return 1 - sounds.maxOf { sound[it].toDouble() }
        return sounds.maxOf { i ->
            if (isGenre) (sound[i] - 0.4) / 0.3
            // (feelings are heard faintly in every song: what counts is whether it's more than in others)
            else if (all.size < 10) sound[i].toDouble()
            else (all.count { it[i] < sound[i] }.toDouble() / all.size - 0.5) * 2
        }.coerceIn(0.0, 1.0)
    }
}

/** What somebody never wants to hear, until they take it back. [except]: songs that go well with a playlist of theirs, which may be full of it. */
internal class Never(private val library: Library, mood: Long, except: List<Song> = emptyList()) {
    private val all = library.sounds()
    private val artists = library.artists().mapTo(HashSet()) { it.lowercase() }
    private val loved = library.opinions(mood).filter { it.liked > 0.3 }.mapTo(HashSet()) { it.song.id }
    val topics = library.never(mood).map(Wishes::topic).filter { t -> except.isEmpty() || except.count { blocks(t, it) } < except.size * 0.3 }

    fun blocks(song: Song): Boolean = song.id !in loved && topics.any { blocks(it, song) }
    fun blocks(genre: Genre): Boolean = topics.any { it.genre?.name.equals(genre.name, ignoreCase = true) || it.genre == null && it.name.equals(genre.name, ignoreCase = true) }

    private fun blocks(topic: Topic, song: Song): Boolean {
        if (topic.genre == null) {
            val name = Regex("(^|\\W)${Regex.escape(topic.name)}(\\W|$)", RegexOption.IGNORE_CASE)
            if (name.containsMatchIn(song.artist)) return true
            // ("remix" is nobody's name; "Queen" is, and then "Dancing Queen" is still fine)
            val at = if (topic.name.lowercase() in artists) Regex("\\W(feat|ft|featuring|with)\\W", RegexOption.IGNORE_CASE).find(song.title)?.range?.last ?: return false else 0
            return name.containsMatchIn(song.title.substring(at))
        }
        if (song.genre.equals(topic.genre.name, ignoreCase = true)) return true
        val sound = library.sound(song.id) ?: return false
        return topic.heard(sound, all) >= if (topic.isGenre) 0.9 else 0.6
    }
}

/** "More jazz", "less walker". [strength]: 1 when it was said, and less with every song. */
class Wish internal constructor(val topic: Topic, val more: Boolean, val strength: Double, /** "Never rap": it doesn't fade, and the library remembers it. */ val always: Boolean = false) {
    val words: String get() = when {
        always && topic.song == null -> "never ${topic.name}"
        topic.top != null && topic.once && more -> topic.name
        topic.song != null -> if (more) "more like ${topic.name}" else "less like ${topic.name}"
        topic.genre != null && !topic.isGenre && topic.name in Wishes.FEELINGS -> if (more) topic.name else "not ${topic.name}"
        else -> if (more) "more ${topic.name}" else "less ${topic.name}"
    }
    internal fun faded() = Wish(topic, more, strength * FADE)
    private companion object { const val FADE = 0.8 }
}

/** The words as they were typed: they may be the name of a song ("Never gonna give you up"). [all], [never]: how it was before. */
internal class Request(val text: String, val all: List<Wish>, val never: List<String>)

/** What the person told the DJ lately. Safe to use from several threads. */
class Wishes(private val library: Library) {
    @Volatile var all: List<Wish> = emptyList()
        private set

    /** What was typed last, until it's known whether it's the name of a song. */
    @Volatile internal var request: Request? = null
        private set

    /** What was typed is the name of [song], or of no song (null). */
    @Synchronized internal fun meant(asked: Request, song: Song?) {
        if (request !== asked) return  // (something else was said since)
        request = null
        if (song == null) return
        if (library.never() != asked.never) library.chooseNever(asked.never)
        all = asked.all.filter { it.topic.name != song.title } + Wish(Topic(song.title).also { it.top = song; it.looked = true; it.once = !MORE_OF.containsMatchIn(asked.text) }, true, 1.0)
    }

    /** The first song for a name was found. */
    @Synchronized internal fun found(topic: Topic, song: Song?) { topic.top = song; topic.looked = true; all = all.toList() }

    /** Understands what somebody typed; empty when there was nothing in it. [now]: what "this" is. */
    @Synchronized fun say(text: String, now: Song? = null): List<Wish> {
        val new = read(text, now).map { (topic, more, always) -> Wish(topic, more, 1.0, always) }.reversed().distinctBy { it.topic.name.lowercase() }.reversed()
        if (new.isEmpty()) return new
        if (!MORE_OF.containsMatchIn(text)) for (w in new) if (w.topic.isName) w.topic.once = true
        request = if (new.any { it.topic.isName }) Request(text.replace(ASKING, "").replace(PLEASE, "").trim(), all, library.never()) else null
        fun same(a: String, b: String) = a.equals(b, ignoreCase = true)
        // ("more rap" takes "never rap" back)
        val never = library.never().filter { old -> new.none { it.more && same(it.topic.name, old) } } + new.filter { it.always && it.topic.song == null }.map { it.topic.name }
        library.chooseNever(never)
        for (w in new) if (w.always) w.topic.song?.let { library.happened(it, What.RATED, 1.0) }
        // (what's said now replaces what was said about the same before)
        all = all.filter { old -> new.none { it.topic.name.equals(old.topic.name, ignoreCase = true) } } + new.filter { !it.always || it.topic.song != null }.map { Wish(it.topic, it.more, 1.0) }
        return new
    }
    /** What they never want to hear, and then what they wished for lately. */
    fun shown(): List<Wish> = library.never().map { Wish(topic(it), false, 1.0, true) } + all
    @Synchronized fun forget(wish: Wish) { if (wish.always) library.chooseNever(library.never() - wish.topic.name) else all = all.filter { it.topic.name != wish.topic.name } }
    /** A song is over: every wish counts less. */
    @Synchronized fun played() { request = null; all = all.map { it.faded() }.filter { it.strength > GONE } }

    // -- understanding
    private fun read(text: String, now: Song?): List<Triple<Topic, Boolean, Boolean>> {
        val out = ArrayList<Triple<Topic, Boolean, Boolean>>()
        val artists = (library.moods().flatMap { it.creators } + library.artists()).map { it.lowercase() }.filter { it !in STOPS && it !in FILLERS }.toSet()
        // (a comma is a word of its own)
        val words = text.replace("’", "'").replace(Regex("([,;.!?\\n]+)(?=\\s|$)"), " , ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val low = words.map { it.lowercase() }
        var more = true
        var always = false
        var said = false  // whether "more" or "less" was said for what comes now
        var name = ArrayList<String>()
        fun flush() {
            while (name.isNotEmpty() && name.first().lowercase() in FILLERS) name.removeAt(0)
            while (name.isNotEmpty() && name.last().lowercase() in FILLERS) name.removeAt(name.lastIndex)
            if (name.isNotEmpty()) out += Triple(Topic(name.joinToString(" ")), more, always)
            name = ArrayList()
        }
        var i = 0
        while (i < words.size) {
            // the longest thing it knows that begins here
            val known = (minOf(5, words.size - i) downTo 1).firstNotNullOfOrNull { n ->
                val part = low.subList(i, i + n).joinToString(" ")
                (KNOWN[part] ?: (if (part in artists) Topic(words.subList(i, i + n).joinToString(" ")) else null)
                    ?: if (part in THIS && now != null && low.getOrNull(i + n).let { it == null || it in STOPS || it == "please" || it == "now" }) Topic(now.title, song = now) else null)?.let { it to n }
            }
            val w = low[i]
            when {
                // (a word in the middle of a name doesn't mean what it means alone: "Lana Del Rey", "Black Pop Band")
                known != null && (name.all { it.lowercase() in FILLERS }) && !(known.second == 1 && name(low, i + 1)) -> {
                    // ("never rap, happy songs")
                    if (known.first.name in FEELINGS && low.getOrNull(i - 1) == ",") { more = true; always = false }
                    name.clear(); out += Triple(known.first, more, always); i += known.second; continue
                }
                // ("I don't like rap", "no rap ever")
                w == "like" && low.getOrNull(i - 1) in LESS || w == "stand" && low.getOrNull(i - 1) in CANT -> { always = true; more = false; said = true }
                w in CANT -> { }
                (w == "ever" || w == "forever") && !more -> { flush(); out.removeLastOrNull()?.let { out += it.copy(third = true) } }
                w == "," || w == "but" -> { flush(); if (w != "," || !always) { more = true; always = false; said = false } }
                w == "and" || w == "or" || w == "&" -> if (low.getOrNull(i + 1) == "the" && name.isNotEmpty()) name += words[i] else flush()
                w in NEVER -> { flush(); more = false; always = true; said = true }
                w in LESS -> { flush(); if (!(always && low.getOrNull(i - 1) in NEVER)) always = false; more = false; said = true }
                // ("no more rap")
                w in MORE -> { flush(); if (!(said && !more && low.getOrNull(i - 1) in LESS + NEVER)) { more = true; always = false }; said = true }
                else -> name += words[i]
            }
            i++
        }
        flush()
        return out
    }
    /** Whether a name goes on at [i]: a word that means nothing special. */
    private fun name(low: List<String>, i: Int): Boolean = low.getOrNull(i)?.let { it !in STOPS && it !in FILLERS && it !in KNOWN } == true

    companion object {
        private const val GONE = 0.1
        private val MORE_OF = Regex("\\b(more|only)\\b", RegexOption.IGNORE_CASE)
        private val ASKING = Regex("^\\s*((please|can you|could you|now|i want to hear|i want|play|put on|the song)\\s+)+", RegexOption.IGNORE_CASE)
        private val PLEASE = Regex("(\\s+(please|now|next)|[\\s.!?,])+$", RegexOption.IGNORE_CASE)
        /** What a name is about. */
        internal fun topic(name: String): Topic = KNOWN[name.trim().lowercase()] ?: Topic(name.trim())

        private class Feeling(val name: String, val search: String, val sounds: List<String>, val also: String, val inverted: Boolean = false)
        private val ALL_FEELINGS = listOf(
            Feeling("happy", "happy songs", listOf("Happy music"), "happier,cheerful,joyful,upbeat,uplifting,feel good,feel-good,fun,funny,positive,good mood"),
            Feeling("sad", "sad songs", listOf("Sad music"), "sadder,melancholic,melancholy,depressing,emotional"),
            Feeling("calm", "calm songs", listOf("Tender music", "Ambient music", "New-age music"), "calmer,chill,chilled,relaxing,relaxed,quiet,quieter,soft,softer,gentle,slow,slower,peaceful,sleepy,romantic,tender"),
            Feeling("energetic", "energetic songs", listOf("Exciting music", "Dance music"), "energy,exciting,hype,fast,faster,party,workout,gym,powerful,epic,loud,louder,danceable,dance"),
            Feeling("angry", "angry songs", listOf("Angry music"), "angrier,aggressive,hard,harder"),
            Feeling("scary", "scary music", listOf("Scary music"), "scarier,creepy,spooky,dark,darker"),
            Feeling("instrumental", "instrumental music", listOf("Singing", "Rapping", "Vocal music"), "instrumentals", inverted = true),
            Feeling("singing", "songs with great vocals", listOf("Singing", "Vocal music"), "vocals,vocal,voice,voices,lyrics,singers"),
        )
        internal val FEELINGS = ALL_FEELINGS.map { it.name }.toSet() - "singing"

        /** Everything it knows by name, in small letters. */
        private val KNOWN: Map<String, Topic> = HashMap<String, Topic>().also { all ->
            fun add(topic: Topic, names: List<String>) { for (n in names) for (k in listOf(n, "$n music", "$n songs")) all.putIfAbsent(k.lowercase(), topic) }
            for (f in ALL_FEELINGS) add(Topic(f.name, f.sounds.map { Sounds.NAMES.indexOf(it) }, f.inverted, Genre(f.name, f.search, null)), listOf(f.name) + f.also.split(","))
            for (g in Genres.ALL) add(Topic(if (g.label == g.name && g.name !in listOf("R&B", "K-pop")) g.name.lowercase() else g.label.replaceFirstChar { if (g.label == "R&B" || g.label == "K-pop") it else it.lowercaseChar() },
                listOfNotNull(g.sound, if (g.name == "Hip hop") "Rapping" else null).map { Sounds.NAMES.indexOf(it) }, genre = g, isGenre = true), listOf(g.name, g.label, g.name.replace("-", ""), g.name.replace("-", " ")) + g.also)
            val skip = setOf("Music", "Song", "Musical instrument", "Background music", "Theme music", "Vocal music", "Independent music", "Sampler", "Tapping", "Strum", "Chant", "Bell", "Chime")
            for ((i, n) in Sounds.NAMES.withIndex()) if (n !in skip) for (part in n.replace(Regex("\\(.*?\\)"), "").split(",")) {
                val name = part.trim().removePrefix("Music of ").removePrefix("Music for ").removeSuffix(" music").lowercase()
                if (name.isNotEmpty() && name !in skip.map { it.lowercase() }) add(Topic(name, listOf(i), genre = Genre(name, "$name music", null)), listOf(name, "${name}s"))
            }
        }
        private val THIS = setOf("this", "that", "like this", "like that", "this one", "that one", "this song", "that song", "songs like this", "music like this", "like this one", "like this song")
        private val MORE = setOf("more", "only", "play", "pick", "want", "add", "love", "again")
        private val LESS = setOf("less", "no", "not", "without", "fewer", "stop", "dont", "don't", "avoid", "skip", "isn't", "aren't", "nothing")
        private val NEVER = setOf("never", "hate", "hates", "dislike", "ban", "block")
        private val CANT = setOf("can't", "cant", "cannot")
        private val STOPS = MORE + LESS + NEVER + setOf(",", "and", "or", "but", "&")
        private val FILLERS = ("a,an,the,bit,little,lot,lots,some,much,many,so,too,of,song,songs,music,something,anything,stuff,tracks,track,choose,put,give,me,i,i'd,you,we,let's,lets,would,like,please,that,that's,which,are,is,be,it,to,hear,listen," +
            "by,from,with,for,now,really,very,on,in,just,sound,sounds,sounding,can,could,should,dj,kind,kinds,next,mood,feeling,feel,am,i'm").split(",").toSet()
    }
}
