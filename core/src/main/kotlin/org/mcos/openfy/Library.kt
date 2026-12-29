// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/** Something the person did with a song. */
enum class What { FINISHED, SKIPPED, RATED, LIKED, UNLIKED }

/** [value]: how much of the song was played (0 to 1) for SKIPPED, the 1 to 10 for RATED. */
data class Event(val song: String, val what: What, val value: Double, val time: Long, val mood: Long = 0)

/** Every mood has a DJ of its own, which only knows what happened in it. The name says nothing to the DJ. */
data class Mood(val id: Long, val name: String, val creators: List<String> = emptyList())

/** [byDj]: the songs of it that the DJ chose, not the person. [added]: when the person added theirs (0.0.2 didn't write that down). [download]: its songs are kept as MP3s. [moods]: the mood in which the person added a song, if it wasn't the first. */
data class Playlist(val id: Long, val name: String, val songs: List<String>, val byDj: Set<String> = emptySet(), val added: Map<String, Long> = emptyMap(), val download: Boolean = false, val moods: Map<String, Long> = emptyMap())

/** Everything Openfy remembers, in one file. Safe to use from several threads. */
class Library(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val songs = LinkedHashMap<String, Song>()
    private val sounds = HashMap<String, FloatArray>()
    private val events = ArrayList<Event>()
    private val lists = ArrayList<Playlist>()
    private val files = LinkedHashMap<String, String>()
    private val forLists = HashSet<String>()  // the files that are only there because of a downloaded playlist
    private var downloadLiked = false
    private val moodList = arrayListOf(Mood(0, "Main"))
    private var current = 0L

    /** Called after every change (on the thread that made it). */
    @Volatile var changed: () -> Unit = {}

    init {
        load(file) || load(File(file.path + ".old"))
    }

    // -- what's in it
    @Synchronized fun song(id: String): Song? = songs[id]
    @Synchronized fun songs(ids: List<String>): List<Song> = ids.mapNotNull { songs[it] }
    @Synchronized fun playlists(): List<Playlist> = lists.toList()
    @Synchronized fun playlist(id: Long): Playlist? = lists.find { it.id == id }
    @Synchronized fun events(): List<Event> = events.toList()
    @Synchronized fun sound(id: String): FloatArray? = sounds[id]
    @Synchronized fun creators(mood: Long = this.mood): List<String> = moodList.find { it.id == mood }?.creators.orEmpty()
    /** The mood they're in: what happens counts for its DJ. */
    val mood: Long @Synchronized get() = current
    @Synchronized fun moods(): List<Mood> = moodList.toList()
    @Synchronized fun downloads(): Map<String, String> = files.toMap()
    @Synchronized fun isLiked(id: String): Boolean = events.lastOrNull { it.song == id && (it.what == What.LIKED || it.what == What.UNLIKED) }?.what == What.LIKED
    /** The 1 to 10 they gave it last, in this mood. */
    @Synchronized fun rating(id: String, mood: Long = this.mood): Int? = events.lastOrNull { it.song == id && it.what == What.RATED && it.mood == mood }?.value?.toInt()
    /** Newest first. */
    @Synchronized fun liked(): List<Song> {
        val last = LinkedHashMap<String, What>()
        for (e in events) if (e.what == What.LIKED || e.what == What.UNLIKED) { last.remove(e.song); last[e.song] = e.what }
        return last.filterValues { it == What.LIKED }.keys.reversed().mapNotNull { songs[it] }
    }

    // -- changing it
    fun happened(song: Song, what: What, value: Double = 1.0, mood: Long = this.mood) = change {
        keep(song)
        events.add(Event(song.id, what, value, now(), mood))
    }
    fun heard(song: Song, sound: FloatArray) = heard(listOf(song to sound))
    fun heard(all: List<Pair<Song, FloatArray>>) = change { for ((song, sound) in all) { keep(song); sounds[song.id] = sound } }
    fun chooseCreators(names: List<String>, mood: Long = this.mood) = editMood(mood) { it.copy(creators = names.distinct()) }

    fun newMood(name: String): Mood {
        lateinit var made: Mood
        change {
            // (never the number of a deleted one: its hearts are still there)
            val last = maxOf(moodList.maxOf { it.id }, events.maxOfOrNull { it.mood } ?: 0, lists.flatMap { it.moods.values }.maxOrNull() ?: 0)
            made = Mood(last + 1, name.trim().ifEmpty { "Mood" })
            moodList.add(made)
        }
        return made
    }
    fun chooseMood(id: Long) = change { if (moodList.any { it.id == id }) current = id }
    fun renameMood(id: Long, name: String) = editMood(id) { if (name.isBlank()) it else it.copy(name = name.trim()) }
    /** Its DJ is gone; playlists and hearts stay. The first mood can't be deleted. */
    fun deleteMood(id: Long) = change {
        if (id != 0L && moodList.removeAll { it.id == id }) {
            events.removeAll { it.mood == id && it.what != What.LIKED && it.what != What.UNLIKED }
            if (current == id) current = 0
        }
    }
    private fun editMood(id: Long, how: (Mood) -> Mood) = change {
        val i = moodList.indexOfFirst { it.id == id }
        if (i >= 0) moodList[i] = how(moodList[i])
    }
    /** [where] the MP3 is, or null when it's gone. [forList]: a downloaded playlist wanted it, not the person. */
    fun downloaded(song: Song, where: String?, forList: Boolean = false) = change {
        keep(song)
        if (where == null) files.remove(song.id) else files[song.id] = where
        if (where != null && forList) forLists.add(song.id) else forLists.remove(song.id)
    }

    // -- downloaded playlists ([LIKED]: the liked songs)
    @Synchronized fun isDownloaded(list: Long): Boolean = if (list == LIKED) downloadLiked else playlist(list)?.download == true
    /** All songs that a downloaded playlist wants to have as MP3s. */
    @Synchronized fun wanted(): Set<String> = lists.filter { it.download }.flatMapTo(LinkedHashSet()) { it.songs }.also { all -> if (downloadLiked) liked().mapTo(all) { it.id } }
    @Synchronized fun missing(): List<Song> = songs((wanted() - files.keys).toList())
    /** MP3s that were there for a playlist, and no downloaded playlist has them any more. */
    @Synchronized fun leftover(): List<Song> = songs((forLists - wanted()).filter { it in files })
    /** Switches it on or off. [keepFiles]: when switching off, the MP3s stay, as if the person had downloaded each. */
    fun downloadList(list: Long, on: Boolean, keepFiles: Boolean = false) = change {
        val had = if (list == LIKED) liked().map { it.id } else playlist(list)?.songs.orEmpty()
        if (list == LIKED) downloadLiked = on
        else lists.indexOfFirst { it.id == list }.let { if (it >= 0) lists[it] = lists[it].copy(download = on) }
        if (!on && keepFiles) forLists.removeAll(had.toSet() - wanted())
    }

    fun newPlaylist(name: String, of: List<Song> = emptyList(), byDj: Boolean = false): Playlist {
        lateinit var made: Playlist
        change {
            of.forEach(::keep)
            made = Playlist((lists.maxOfOrNull { it.id } ?: 0) + 1, freeName(name.trim().ifEmpty { "Playlist" }), of.map { it.id }.distinct(),
                if (byDj) of.mapTo(LinkedHashSet()) { it.id } else emptySet(), if (byDj) emptyMap() else of.associate { it.id to now() },
                moods = if (byDj || mood == 0L) emptyMap() else of.associate { it.id to mood })
            lists.add(made)
        }
        return made
    }
    fun rename(id: Long, name: String) = edit(id) { if (name.isBlank()) it else it.copy(name = name.trim()) }
    /** Adds a song at the end. When the person does it, it's a song they like ([opinions]), also when the DJ had put it there before. */
    fun add(id: Long, song: Song, byDj: Boolean = false) = edit(id) {
        keep(song)
        val songs = if (song.id in it.songs) it.songs else it.songs + song.id
        if (!byDj) it.copy(songs = songs, byDj = it.byDj - song.id, added = it.added + (song.id to now()), moods = if (mood == 0L) it.moods - song.id else it.moods + (song.id to mood))
        else if (song.id in it.songs) it else it.copy(songs = songs, byDj = it.byDj + song.id)
    }
    fun remove(id: Long, song: String) = edit(id) { it.copy(songs = it.songs - song, byDj = it.byDj - song, added = it.added - song, moods = it.moods - song) }
    /** Takes songs out again that the DJ added; the ones the person added stay. */
    fun takeBack(id: Long, songs: Collection<String>) {
        val gone = playlist(id)?.byDj.orEmpty().intersect(songs.toSet())
        if (gone.isNotEmpty()) edit(id) { it.copy(songs = it.songs - gone, byDj = it.byDj - gone) }
    }
    fun deletePlaylist(id: Long) = change { lists.removeAll { it.id == id } }
    /** The DJ starts over; playlists, hearts and downloads stay. */
    fun forgetTaste(mood: Long = this.mood) = change {
        events.removeAll { it.mood == mood && it.what != What.LIKED && it.what != What.UNLIKED }
        moodList.replaceAll { if (it.id == mood) it.copy(creators = emptyList()) else it }
    }

    private fun freeName(name: String): String {
        val taken = lists.map { it.name }
        return if (name !in taken) name else generateSequence(2) { it + 1 }.map { "$name $it" }.first { it !in taken }
    }
    private fun keep(song: Song) {
        val before = songs[song.id]
        songs[song.id] = if (song.genre == null && before?.genre != null) song.copy(genre = before.genre) else song
    }
    private fun edit(id: Long, how: (Playlist) -> Playlist) = change {
        val i = lists.indexOfFirst { it.id == id }
        if (i >= 0) lists[i] = how(lists[i])
    }
    private fun change(what: () -> Unit) {
        synchronized(this) { what(); save() }
        changed()
    }

    /** The opinions behind the events of a mood, one for each song. */
    @Synchronized fun opinions(mood: Long = this.mood): List<Opinion> {
        val happened = events.filter { it.mood == mood }.groupBy { it.song }
        // songs the person put in a playlist and didn't skip or rate since
        val chosen = lists.flatMapTo(LinkedHashSet()) { list ->
            (list.songs - list.byDj).filter { (list.moods[it] ?: 0) == mood }.filter { id -> happened[id]?.none { (it.what == What.SKIPPED || it.what == What.RATED) && it.time > (list.added[id] ?: 0) } ?: true }
        }
        return (chosen - happened.keys + happened.keys).mapNotNull { id -> songs[id]?.let { opinion(it, happened[id].orEmpty(), id in chosen) } }
    }

    private fun opinion(song: Song, all: List<Event>, chosen: Boolean): Opinion? {
        var sum = 0.0
        var weight = 0.0
        fun count(liked: Double, w: Double) { sum += liked * w; weight += w }
        // (a new rating replaces the older ones, and so does a heart)
        val rated = all.indexOfLast { it.what == What.RATED }
        if (rated >= 0) count((all[rated].value - 5.5) / 4.5, 2.0)
        if (all.lastOrNull { it.what == What.LIKED || it.what == What.UNLIKED }?.what == What.LIKED) count(1.0, 2.0)
        if (chosen) count(0.8, 1.5)
        // (a rating says it better than what they did with the song before)
        for (e in all.drop(rated + 1)) when (e.what) {
            // played to the end: neutral
            What.FINISHED -> count(0.0, 0.5)
            // skipped: not their music, and the sooner the clearer
            What.SKIPPED -> count(-1.0 + 0.5 * e.value.coerceIn(0.0, 1.0), 1.0)
            else -> {}
        }
        return if (weight == 0.0) null else Opinion(song, sum / weight, minOf(weight, 4.0))
    }

    /** What they like. [fitting]: what would go well with these songs, seen by what they like. */
    fun taste(fitting: List<Song> = emptyList(), mood: Long = this.mood): Taste {
        val (opinions, heard) = synchronized(this) { opinions(mood).takeLast(MOST) to HashMap(sounds) }
        if (fitting.isEmpty()) return Taste(opinions, heard)
        val fit = fitting.mapTo(HashSet()) { it.id }
        return Taste(opinions.filter { it.song.id !in fit }.map { Opinion(it.song, it.liked, it.weight * 0.3) } + fitting.takeLast(200).map { Opinion(it, 1.0, 2.0) }, heard)
    }

    // -- the file
    private fun save() {
        val used = events.mapTo(HashSet()) { it.song } + files.keys + lists.flatMap { it.songs }
        val out = JSONObject()
            .put("version", 1)
            .put("songs", JSONArray(songs.values.filter { it.id in used }.map {
                JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist).put("seconds", it.seconds)
                    .put("cover", it.cover).put("genre", it.genre ?: JSONObject.NULL)
                    .put("sound", sounds[it.id]?.let(::pack) ?: JSONObject.NULL)
            }))
            .put("events", JSONArray(events.map { JSONArray(listOf(it.song, it.what.name, it.value, it.time, it.mood)) }))
            .put("playlists", JSONArray(lists.map { JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songs)).put("byDj", JSONArray(it.byDj)).put("added", JSONObject(it.added)).put("download", it.download).put("moods", JSONObject(it.moods)) }))
            .put("creators", JSONArray(moodList[0].creators))
            .put("moods", JSONArray(moodList.map { JSONObject().put("id", it.id).put("name", it.name).put("creators", JSONArray(it.creators)) }))
            .put("mood", current)
            .put("downloads", JSONObject(files as Map<*, *>))
            .put("forLists", JSONArray(forLists))
            .put("downloadLiked", downloadLiked)
        // written beside it first, so that a crash never leaves half a file
        val new = File(file.path + ".new")
        new.writeText(out.toString())
        // (File.renameTo doesn't replace files on Windows)
        if (file.exists()) Files.move(file.toPath(), File(file.path + ".old").toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun load(from: File): Boolean {
        try {
            if (!from.exists()) return false
            val all = JSONObject(from.readText())
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear(); forLists.clear()
            for (o in all.getJSONArray("songs").objects()) {
                val id = o.getString("id")
                songs[id] = Song(id, o.getString("title"), o.getString("artist"), o.getInt("seconds"), o.getString("cover"),
                    if (o.isNull("genre")) null else o.getString("genre"))
                if (!o.isNull("sound")) unpack(o.getString("sound"))?.let { sounds[id] = it }
            }
            val e = all.getJSONArray("events")
            for (i in 0 until e.length()) e.getJSONArray(i).let {
                events.add(Event(it.getString(0), What.valueOf(it.getString(1)), it.getDouble(2), it.getLong(3), it.optLong(4)))
            }
            for (o in all.getJSONArray("playlists").objects()) {
                val name = o.getString("name")
                val list = o.getJSONArray("songs").strings()
                // (0.0.2 didn't write down who chose a song: its "Made for you" playlists were the DJ's)
                val byDj = o.optJSONArray("byDj")?.strings() ?: if (name.startsWith("Made for you")) list else emptyList()
                lists.add(Playlist(o.getLong("id"), name, list, byDj.toSet(), o.numbers("added"), o.optBoolean("download"), o.numbers("moods")))
            }
            // (0.0.2 had no moods: what its DJ learned is the first one's)
            moodList[0] = moodList[0].copy(creators = all.getJSONArray("creators").strings())
            all.optJSONArray("moods")?.objects()?.map { Mood(it.getLong("id"), it.getString("name"), it.getJSONArray("creators").strings()) }
                ?.takeIf { it.isNotEmpty() }?.let { moodList.clear(); moodList.addAll(it) }
            current = all.optLong("mood").takeIf { m -> moodList.any { it.id == m } } ?: 0
            all.getJSONObject("downloads").let { d -> for (k in d.keys()) files[k] = d.getString(k) }
            all.optJSONArray("forLists")?.strings()?.let(forLists::addAll)
            downloadLiked = all.optBoolean("downloadLiked")
            return true
        } catch (e: Exception) {
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear(); forLists.clear(); moodList.clear(); moodList.add(Mood(0, "Main")); current = 0
            return false
        }
    }

    companion object {
        const val LIKED = -1L
        /** The DJ learns from this many of the latest songs. */
        private const val MOST = 3000

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONObject.numbers(name: String): Map<String, Long> = optJSONObject(name)?.let { a -> a.keySet().associateWith(a::getLong) }.orEmpty()
        private fun JSONArray.strings() = (0 until length()).map { getString(it) }
        private fun pack(sound: FloatArray): String = Base64.getEncoder().encodeToString(ByteArray(sound.size) { (sound[it] * 255).toInt().toByte() })
        private fun unpack(text: String): FloatArray? =
            Base64.getDecoder().decode(text).takeIf { it.size == Sounds.SIZE }?.let { b -> FloatArray(b.size) { (b[it].toInt() and 255) / 255f } }
    }
}
