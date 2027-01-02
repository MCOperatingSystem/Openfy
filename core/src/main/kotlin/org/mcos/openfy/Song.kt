// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

/** One song. [genre] is the genre it was found under, when that's known (a Genres name). */
data class Song(val id: String, val title: String, val artist: String, val seconds: Int, val cover: String, val genre: String? = null) {
    /** The same song uploaded twice (video and audio only) has the same key. */
    val key: String = simple(title.replace(BRACKETS, " ")) + "|" + simple(artist)
    /** The title without what's in brackets, for comparing. */
    internal val name: String get() = key.substringBefore("|")

    /** Whether the DJ may pick it: hour-long mixes, whole albums and shorts are not songs. */
    val pickable: Boolean get() = seconds in 60..600 && NOT_A_SONG.none { it in title.lowercase() }

    /** Somebody's remix, cover, sped-up version or the like, and not the song itself. */
    val version: Boolean get() = isVersion(title) || COPIERS.containsMatchIn(artist)

    companion object {
        private val CHANGED = Regex("\\b(karaoke|sped[ -]?up|speed[ -]?up|slowed|nightcore|8d|bass[ -]?boosted|mash-?up|workout (mix|version|remix)|party hits|\\d+ ?bpm|made (famous|popular) by|originally performed by|in the style of)\\b", RegexOption.IGNORE_CASE)
        private val COPIERS = Regex("\\b(karaoke|tribute|workout|fitness|kidz bop|cover band|hit crew|party hits)\\b", RegexOption.IGNORE_CASE)
        // (these are also words in names of songs: "Cover Me Up")
        private val MAYBE = "\\b(remix(es|ed)?|covers?|parody|tribute|trailer|bootleg)\\b"
        private val AT_THE_END = Regex("[(\\[][^)\\]]*$MAYBE|\\s[-–|:]\\s.*$MAYBE|\\S\\s+$MAYBE\\s*$", RegexOption.IGNORE_CASE)
        fun isVersion(title: String) = CHANGED.containsMatchIn(title) || AT_THE_END.containsMatchIn(title)
        /** Whether somebody asks for such versions. */
        fun wantsVersion(words: String) = CHANGED.containsMatchIn(words) || Regex(MAYBE, RegexOption.IGNORE_CASE).containsMatchIn(words)

        internal val BRACKETS = Regex("[(\\[].*?[)\\]]")
        private val NOT_A_SONG = listOf("full album", "playlist", "#short", "compilation", "greatest hits", "nonstop", "non-stop", "megamix")
        internal fun simple(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        /** Whether [words] are the name of [song], with or without who it's by. */
        internal fun named(song: Song, words: String): Boolean {
            val (title, artist) = simple(song.title.replace(BRACKETS, " ")).ifEmpty { simple(song.title) } to simple(song.artist)
            return simple(words) == title || simple(words.replace(Regex("\\s+by\\s+", RegexOption.IGNORE_CASE), " ")).let { it == title + artist || it == artist + title }
        }
    }
}

/** Where music comes from. Every call asks the internet, so never call it on the screen's thread. */
interface Source {
    fun search(words: String): List<Song>
    fun creators(words: String): List<String>
    fun byCreator(name: String): List<Song>
    /** Songs that go well with this one. */
    fun similar(song: Song): List<Song>
    fun genre(genre: Genre): List<Song>
    /** Songs with this title, by whoever, and how often each was played; empty when nobody knows. */
    fun versions(title: String): List<Played> = emptyList()
    /** The web address of a song's sound right now (it stops working after some hours). */
    fun audio(id: String): String
    /** Whether asking again can't help. */
    fun hopeless(e: Throwable): Boolean = false
}

/** Hears a song: how much of each of [Sounds.NAMES] is in it, or null when it couldn't listen. */
fun interface Ear {
    fun listen(song: Song): FloatArray?
    /** Whether it may listen to songs that aren't played yet (it uses the internet). */
    val ahead: Boolean get() = true
}

/** [words]: what to search for. [sound]: the name the listening AI has for it, when it has one. [label]: what people call it. [also]: other names for it. */
data class Genre(val name: String, val words: String, val sound: String? = name, val label: String = name, val also: List<String> = emptyList()) {
    /** For buttons: "rap" is what most people look for. */
    val title: String get() = if (name == "Hip hop") "Hip hop, rap" else label
}

object Genres {
    /** In an order where neighbours sound very different, so that the first few of the quiz cover a lot. */
    val ALL = listOf(
        Genre("Pop", "pop hits", "Pop music"),
        Genre("Heavy metal", "heavy metal", also = listOf("metal")),
        Genre("Jazz", "jazz classics"),
        Genre("Hip hop", "hip hop hits", "Hip hop music", also = listOf("rap")),
        Genre("Classical", "classical music", "Classical music"),
        Genre("House", "house music", "House music"),
        Genre("Country", "country hits"),
        Genre("Drum and bass", "drum and bass", also = listOf("dnb", "drum & bass", "drum n bass")),
        Genre("Reggae", "reggae classics"),
        Genre("Rock", "rock classics", "Rock music"),
        Genre("R&B", "r&b hits", "Rhythm and blues", also = listOf("rnb")),
        Genre("Ambient", "ambient music", "Ambient music"),
        Genre("Latin", "latin hits", "Music of Latin America"),
        Genre("Techno", "techno"),
        Genre("Soundtrack", "film score", "Soundtrack music", "Film music", listOf("film", "films", "film score", "film scores", "movie", "movies", "soundtracks", "movie soundtracks")),
        Genre("Punk", "punk rock", "Punk rock"),
        Genre("K-pop", "k-pop hits", null),
        Genre("Blues", "blues classics"),
        Genre("Funk", "funk classics"),
        Genre("Lo-fi", "lofi hip hop songs", null),
        Genre("Folk", "folk songs", "Folk music"),
        Genre("Dubstep", "dubstep"),
        Genre("Soul", "soul classics", "Soul music"),
        Genre("Indie", "indie hits", "Independent music"),
        Genre("Afrobeats", "afrobeats hits", "Afrobeat"),
        Genre("Trance", "trance classics", "Trance music"),
        Genre("Disco", "disco classics"),
        Genre("Video games", "video game music", "Video game music", "Game music", listOf("game", "games", "video game", "gaming", "game soundtracks")),
    )
    private val byName = ALL.associateBy { it.name }
    operator fun get(name: String?): Genre? = byName[name]

    /** One of [ALL], or a kind of music they typed themselves. */
    fun of(name: String): Genre = byName[name] ?: Genre(name, if ("music" in name.lowercase() || "songs" in name.lowercase()) name else "$name music", null)

    /** The name of the kind of music somebody typed: one of [ALL] when it's one of those. */
    fun typed(words: String): String {
        fun simple(s: String) = s.lowercase().removeSuffix(" music").filter { it.isLetterOrDigit() || it == '&' }
        val all = words.trim().replace(Regex("\\s+"), " ")
        return ALL.find { g -> (g.also + g.name + g.label).any { simple(it) == simple(all) } }?.name ?: all
    }
}
