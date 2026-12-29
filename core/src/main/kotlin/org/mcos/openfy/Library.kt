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
data class Event(val song: String, val what: What, val value: Double, val time: Long)

data class Playlist(val id: Long, val name: String, val songs: List<String>)

/** Everything Openfy remembers, in one file. Safe to use from several threads. */
class Library(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val songs = LinkedHashMap<String, Song>()
    private val sounds = HashMap<String, FloatArray>()
    private val events = ArrayList<Event>()
    private val lists = ArrayList<Playlist>()
    private val files = LinkedHashMap<String, String>()
    private var creatorNames = listOf<String>()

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
    @Synchronized fun creators(): List<String> = creatorNames
    @Synchronized fun downloads(): Map<String, String> = files.toMap()
    @Synchronized fun isLiked(id: String): Boolean = events.lastOrNull { it.song == id && (it.what == What.LIKED || it.what == What.UNLIKED) }?.what == What.LIKED
    /** Newest first. */
    @Synchronized fun liked(): List<Song> {
        val last = LinkedHashMap<String, What>()
        for (e in events) if (e.what == What.LIKED || e.what == What.UNLIKED) { last.remove(e.song); last[e.song] = e.what }
        return last.filterValues { it == What.LIKED }.keys.reversed().mapNotNull { songs[it] }
    }

    // -- changing it
    fun happened(song: Song, what: What, value: Double = 1.0) = change {
        keep(song)
        events.add(Event(song.id, what, value, now()))
    }
    fun heard(song: Song, sound: FloatArray) = heard(listOf(song to sound))
    fun heard(all: List<Pair<Song, FloatArray>>) = change { for ((song, sound) in all) { keep(song); sounds[song.id] = sound } }
    fun chooseCreators(names: List<String>) = change { creatorNames = names.distinct() }
    fun downloaded(song: Song, where: String?) = change { keep(song); if (where == null) files.remove(song.id) else files[song.id] = where }

    fun newPlaylist(name: String, of: List<Song> = emptyList()): Playlist {
        lateinit var made: Playlist
        change {
            of.forEach(::keep)
            made = Playlist((lists.maxOfOrNull { it.id } ?: 0) + 1, freeName(name.trim().ifEmpty { "Playlist" }), of.map { it.id }.distinct())
            lists.add(made)
        }
        return made
    }
    fun rename(id: Long, name: String) = edit(id) { if (name.isBlank()) it else it.copy(name = name.trim()) }
    fun add(id: Long, song: Song) = edit(id) { keep(song); if (song.id in it.songs) it else it.copy(songs = it.songs + song.id) }
    fun remove(id: Long, song: String) = edit(id) { it.copy(songs = it.songs - song) }
    fun deletePlaylist(id: Long) = change { lists.removeAll { it.id == id } }
    /** The DJ starts over; playlists, hearts and downloads stay. */
    fun forgetTaste() = change {
        events.removeAll { it.what != What.LIKED && it.what != What.UNLIKED }
        creatorNames = emptyList()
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

    /** The opinions behind the events, one for each song. */
    @Synchronized fun opinions(): List<Opinion> = events.groupBy { it.song }.mapNotNull { (id, all) ->
        val song = songs[id] ?: return@mapNotNull null
        var sum = 0.0
        var weight = 0.0
        fun count(liked: Double, w: Double) { sum += liked * w; weight += w }
        // (a new rating replaces the older ones, and so does a heart)
        all.lastOrNull { it.what == What.RATED }?.let { count((it.value - 5.5) / 4.5, 2.0) }
        if (all.lastOrNull { it.what == What.LIKED || it.what == What.UNLIKED }?.what == What.LIKED) count(1.0, 2.0)
        for (e in all) when (e.what) {
            // played to the end: neutral
            What.FINISHED -> count(0.0, 0.5)
            // skipped: not their music, and the sooner the clearer
            What.SKIPPED -> count(-1.0 + 0.5 * e.value.coerceIn(0.0, 1.0), 1.0)
            else -> {}
        }
        if (weight == 0.0) null else Opinion(song, sum / weight, minOf(weight, 4.0))
    }

    fun taste(): Taste {
        val (opinions, heard) = synchronized(this) { opinions().takeLast(MOST) to HashMap(sounds) }
        return Taste(opinions, heard)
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
            .put("events", JSONArray(events.map { JSONArray(listOf(it.song, it.what.name, it.value, it.time)) }))
            .put("playlists", JSONArray(lists.map { JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songs)) }))
            .put("creators", JSONArray(creatorNames))
            .put("downloads", JSONObject(files as Map<*, *>))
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
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear()
            for (o in all.getJSONArray("songs").objects()) {
                val id = o.getString("id")
                songs[id] = Song(id, o.getString("title"), o.getString("artist"), o.getInt("seconds"), o.getString("cover"),
                    if (o.isNull("genre")) null else o.getString("genre"))
                if (!o.isNull("sound")) unpack(o.getString("sound"))?.let { sounds[id] = it }
            }
            val e = all.getJSONArray("events")
            for (i in 0 until e.length()) e.getJSONArray(i).let {
                events.add(Event(it.getString(0), What.valueOf(it.getString(1)), it.getDouble(2), it.getLong(3)))
            }
            for (o in all.getJSONArray("playlists").objects()) lists.add(Playlist(o.getLong("id"), o.getString("name"), o.getJSONArray("songs").strings()))
            creatorNames = all.getJSONArray("creators").strings()
            all.getJSONObject("downloads").let { d -> for (k in d.keys()) files[k] = d.getString(k) }
            return true
        } catch (e: Exception) {
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear(); creatorNames = emptyList()
            return false
        }
    }

    private companion object {
        /** The DJ learns from this many of the latest songs. */
        const val MOST = 3000

        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        fun JSONArray.strings() = (0 until length()).map { getString(it) }
        fun pack(sound: FloatArray): String = Base64.getEncoder().encodeToString(ByteArray(sound.size) { (sound[it] * 255).toInt().toByte() })
        fun unpack(text: String): FloatArray? =
            Base64.getDecoder().decode(text).takeIf { it.size == Sounds.SIZE }?.let { b -> FloatArray(b.size) { (b[it].toInt() and 255) / 255f } }
    }
}
