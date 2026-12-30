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
)

/** "More jazz", "less walker". [strength]: 1 when it was said, and less with every song. */
class Wish internal constructor(val topic: Topic, val more: Boolean, val strength: Double) {
    val words: String get() = when {
        topic.song != null -> if (more) "more like ${topic.name}" else "less like ${topic.name}"
        topic.genre != null && !topic.isGenre && topic.name in Wishes.FEELINGS -> if (more) topic.name else "not ${topic.name}"
        else -> if (more) "more ${topic.name}" else "less ${topic.name}"
    }
    internal fun faded() = Wish(topic, more, strength * FADE)
    private companion object { const val FADE = 0.8 }
}

/** What the person told the DJ lately. Safe to use from several threads. */
class Wishes(private val library: Library) {
    @Volatile var all: List<Wish> = emptyList()
        private set

    /** Understands what somebody typed; empty when there was nothing in it. [now]: what "this" is. */
    @Synchronized fun say(text: String, now: Song? = null): List<Wish> {
        val new = read(text, now).map { (topic, more) -> Wish(topic, more, 1.0) }.reversed().distinctBy { it.topic.name.lowercase() }.reversed()
        // (what's said now replaces what was said about the same before)
        all = all.filter { old -> new.none { it.topic.name.equals(old.topic.name, ignoreCase = true) } } + new
        return new
    }
    @Synchronized fun forget(wish: Wish) { all = all.filter { it.topic.name != wish.topic.name } }
    /** A song is over: every wish counts less. */
    @Synchronized fun played() { all = all.map { it.faded() }.filter { it.strength > GONE } }

    // -- understanding
    private fun read(text: String, now: Song?): List<Pair<Topic, Boolean>> {
        val out = ArrayList<Pair<Topic, Boolean>>()
        val artists = (library.moods().flatMap { it.creators } + library.artists()).map { it.lowercase() }.filter { it !in STOPS && it !in FILLERS }.toSet()
        // (a comma is a word of its own)
        val words = text.replace("’", "'").replace(Regex("([,;.!?\\n]+)(?=\\s|$)"), " , ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val low = words.map { it.lowercase() }
        var more = true
        var said = false  // whether "more" or "less" was said for what comes now
        var name = ArrayList<String>()
        fun flush() {
            while (name.isNotEmpty() && name.first().lowercase() in FILLERS) name.removeAt(0)
            while (name.isNotEmpty() && name.last().lowercase() in FILLERS) name.removeAt(name.lastIndex)
            if (name.isNotEmpty()) out += Topic(name.joinToString(" ")) to more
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
                known != null && (name.all { it.lowercase() in FILLERS }) && !(known.second == 1 && name(low, i + 1)) -> { name.clear(); out += known.first to more; i += known.second; continue }
                w == "," || w == "but" -> { flush(); more = true; said = false }
                w == "and" || w == "or" || w == "&" -> if (low.getOrNull(i + 1) == "the" && name.isNotEmpty()) name += words[i] else flush()
                w in LESS -> { flush(); more = false; said = true }
                // ("no more rap")
                w in MORE -> { flush(); if (!(said && !more && low.getOrNull(i - 1) in LESS)) more = true; said = true }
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
                listOfNotNull(g.sound?.let { Sounds.NAMES.indexOf(it) }), genre = g, isGenre = true), listOf(g.name, g.label, g.name.replace("-", ""), g.name.replace("-", " ")) + g.also)
            val skip = setOf("Music", "Song", "Musical instrument", "Background music", "Theme music", "Vocal music", "Independent music", "Sampler", "Tapping", "Strum", "Chant", "Bell", "Chime")
            for ((i, n) in Sounds.NAMES.withIndex()) if (n !in skip) for (part in n.replace(Regex("\\(.*?\\)"), "").split(",")) {
                val name = part.trim().removePrefix("Music of ").removePrefix("Music for ").removeSuffix(" music").lowercase()
                if (name.isNotEmpty() && name !in skip.map { it.lowercase() }) add(Topic(name, listOf(i), genre = Genre(name, "$name music", null)), listOf(name, "${name}s"))
            }
        }
        private val THIS = setOf("this", "that", "like this", "like that", "this one", "that one", "this song", "that song", "songs like this", "music like this", "like this one", "like this song")
        private val MORE = setOf("more", "only", "play", "pick", "want", "add", "love", "again")
        private val LESS = setOf("less", "no", "not", "without", "fewer", "never", "stop", "dont", "don't", "hate", "avoid", "skip", "isn't", "aren't", "nothing")
        private val STOPS = MORE + LESS + setOf(",", "and", "or", "but", "&")
        private val FILLERS = ("a,an,the,bit,little,lot,lots,some,much,many,so,too,of,song,songs,music,something,anything,stuff,tracks,track,choose,put,give,me,i,i'd,you,we,let's,lets,would,like,please,that,that's,which,are,is,be,it,to,hear,listen," +
            "by,from,with,for,now,really,very,on,in,just,sound,sounds,sounding,can,could,should,dj,kind,kinds,next,mood,feeling,feel,am,i'm").split(",").toSet()
    }
}
