// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import kotlin.random.Random

/** Something the person did with a song. */
enum class What { FINISHED, SKIPPED, RATED, LIKED, UNLIKED }

/** [value]: how much of the song was played (0 to 1) for SKIPPED, the 1 to 10 for RATED. */
data class Event(val song: String, val what: What, val value: Double, val time: Long, val mood: Long = 0)

/** Every mood has a DJ of its own, which only knows what happened in it. The name says nothing to the DJ. */
data class Mood(val id: Long, val name: String, val creators: List<String> = emptyList(), /** When it got that name, and those creators and kinds. */ val named: Long = 0, val chosen: Long = 0,
    /** The kinds of music they said they like ([Genres.of]). */ val kinds: List<String> = emptyList(),
    /** What they never want to hear ([Wishes.topic]), and when they said so last. */ val never: List<String> = emptyList(), val refused: Long = 0)

/** [byDj]: the songs of it that the DJ chose, not the person. [added]: when the person added theirs (0.0.2 didn't write that down). [download]: its songs are kept as MP3s. [moods]: the mood in which the person added a song, if it wasn't the first.
 * For [Library.merge], [named]: when it got its name, [placed]: what its songs are sorted by, [changed]: when a song came, went or became the person's (also of songs that aren't in it any more). */
data class Playlist(val id: Long, val name: String, val songs: List<String>, val byDj: Set<String> = emptySet(), val added: Map<String, Long> = emptyMap(), val download: Boolean = false, val moods: Map<String, Long> = emptyMap(),
    val named: Long = 0, val placed: Map<String, Long> = emptyMap(), val changed: Map<String, Long> = emptyMap())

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
    private val gone = HashSet<Long>()  // the numbers of deleted playlists and moods
    private val forgotten = HashMap<Long, Long>()  // until when each mood's DJ forgot everything
    private var latest = 0L

    /** The time now, but always later than everything that happened before, also on a device whose clock is ahead. */
    private fun stamp(): Long { latest = maxOf(now(), latest + 1); return latest }
    /** (never the same on two devices) */
    private fun newId() = generateSequence { Random.nextLong(1L shl 32, 1L shl 53) }.first { id -> id !in gone && lists.none { it.id == id } && moodList.none { it.id == id } }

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
    /** Everybody whose songs it knows. */
    @Synchronized fun artists(): Set<String> = songs.values.mapTo(LinkedHashSet()) { it.artist }
    @Synchronized fun sounds(): List<FloatArray> = sounds.values.toList()
    /** What played last, newest first, and whether it was skipped. */
    @Synchronized fun played(count: Int, mood: Long = this.mood): List<Pair<Song, Boolean>> =
        events.asReversed().asSequence().filter { it.mood == mood && (it.what == What.FINISHED || it.what == What.SKIPPED) }.distinctBy { it.song }
            .mapNotNull { e -> songs[e.song]?.let { it to (e.what == What.SKIPPED) } }.take(count).toList()
    @Synchronized fun sound(id: String): FloatArray? = sounds[id]
    @Synchronized fun creators(mood: Long = this.mood): List<String> = moodList.find { it.id == mood }?.creators.orEmpty()
    @Synchronized fun kinds(mood: Long = this.mood): List<String> = moodList.find { it.id == mood }?.kinds.orEmpty()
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
        events.add(Event(song.id, what, value, stamp(), mood))
    }
    fun heard(song: Song, sound: FloatArray) = heard(listOf(song to sound))
    fun heard(all: List<Pair<Song, FloatArray>>) = change { for ((song, sound) in all) { keep(song); sounds[song.id] = sound } }
    fun chooseCreators(names: List<String>, mood: Long = this.mood) { allowed(mood, names); editMood(mood) { it.copy(creators = names.distinct(), chosen = stamp()) } }
    fun chooseKinds(names: List<String>, mood: Long = this.mood) { allowed(mood, names); editMood(mood) { it.copy(kinds = names.distinct(), chosen = stamp()) } }

    @Synchronized fun never(mood: Long = this.mood): List<String> = moodList.find { it.id == mood }?.never.orEmpty()
    fun chooseNever(names: List<String>, mood: Long = this.mood) {
        // (nobody likes and hates the same: what was said last counts)
        val new = names.mapTo(LinkedHashSet()) { Wishes.topic(it).name }.toList()
        fun gone(all: List<String>) = all.filter { k -> new.none { it.equals(Wishes.topic(k).name, ignoreCase = true) } }
        if (new != never(mood)) editMood(mood) { m ->
            val (creators, kinds) = gone(m.creators) to gone(m.kinds)
            m.copy(never = new, refused = stamp(), creators = creators, kinds = kinds, chosen = if (creators == m.creators && kinds == m.kinds) m.chosen else stamp())
        }
    }
    /** What they like can't be something they never want to hear. */
    private fun allowed(mood: Long, names: List<String>) = names.mapTo(HashSet()) { Wishes.topic(it).name.lowercase() }.let { liked ->
        never(mood).filter { it.lowercase() !in liked }.let { if (it != never(mood)) chooseNever(it, mood) }
    }

    fun newMood(name: String): Mood {
        lateinit var made: Mood
        change {
            made = Mood(newId(), name.trim().ifEmpty { "Mood" }, named = stamp())
            moodList.add(made)
        }
        return made
    }
    fun chooseMood(id: Long) = change { if (moodList.any { it.id == id }) current = id }
    fun renameMood(id: Long, name: String) = editMood(id) { if (name.isBlank()) it else it.copy(name = name.trim(), named = stamp()) }
    /** Its DJ is gone; playlists and hearts stay. The first mood can't be deleted. */
    fun deleteMood(id: Long) = change {
        if (id != 0L && moodList.removeAll { it.id == id }) {
            gone += id
            events.removeAll { !counts(it) }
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
            val placed = of.map { it.id }.distinct().associateWith { stamp() }
            made = Playlist(newId(), freeName(name.trim().ifEmpty { "Playlist" }), placed.keys.toList(),
                if (byDj) placed.keys else emptySet(), if (byDj) emptyMap() else placed,
                moods = if (byDj || mood == 0L) emptyMap() else placed.mapValues { mood }, named = stamp(), placed = placed, changed = placed)
            lists.add(made)
        }
        return made
    }
    fun rename(id: Long, name: String) = edit(id) { if (name.isBlank()) it else it.copy(name = name.trim(), named = stamp()) }
    /** Adds a song at the end. When the person does it, it's a song they like ([opinions]), also when the DJ had put it there before. */
    fun add(id: Long, song: Song, byDj: Boolean = false) = edit(id) {
        keep(song)
        val songs = if (song.id in it.songs) it.songs else it.songs + song.id
        if (!byDj) it.copy(songs = songs, byDj = it.byDj - song.id, added = it.added + (song.id to stamp()), moods = if (mood == 0L) it.moods - song.id else it.moods + (song.id to mood))
        else if (song.id in it.songs) it else it.copy(songs = songs, byDj = it.byDj + song.id)
    }
    fun remove(id: Long, song: String) = edit(id) { it.copy(songs = it.songs - song, byDj = it.byDj - song, added = it.added - song, moods = it.moods - song) }
    /** Takes songs out again that the DJ added; the ones the person added stay. */
    fun takeBack(id: Long, songs: Collection<String>) {
        val gone = playlist(id)?.byDj.orEmpty().intersect(songs.toSet())
        if (gone.isNotEmpty()) edit(id) { it.copy(songs = it.songs - gone, byDj = it.byDj - gone) }
    }
    fun deletePlaylist(id: Long) = change { if (lists.removeAll { it.id == id }) gone += id }
    /** The DJ starts over; playlists, hearts and downloads stay. */
    fun forgetTaste(mood: Long = this.mood) = change {
        forgotten[mood] = stamp()
        events.removeAll { !counts(it) }
        moodList.replaceAll { if (it.id == mood) it.copy(creators = emptyList(), kinds = emptyList(), chosen = stamp()) else it }
    }

    /** Whether it still counts: not from before its DJ forgot everything, or from a deleted mood. Hearts always do. */
    private fun counts(e: Event) = e.what == What.LIKED || e.what == What.UNLIKED || e.mood !in gone && e.time > (forgotten[e.mood] ?: 0)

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
        if (i < 0) return@change
        val was = lists[i]
        var new = how(was)
        val came = (new.songs - was.songs.toSet()).associateWith { stamp() }
        val changed = (was.songs + new.songs).toSet().filter { was.said(it) != new.said(it) }.associateWith { stamp() }
        if (changed.isNotEmpty()) new = new.copy(placed = (new.placed + came).filterKeys { it in new.songs }, changed = new.changed + changed)
        lists[i] = new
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

    // -- the same on two devices. Everything is kept with its time, and the newer one counts: in whatever
    // order devices give each other what they have, all end with the same. Downloads are each device's own
    /** The same on two devices that need nothing from each other. */
    @Synchronized fun fingerprint(): String {
        val out = MessageDigest.getInstance("SHA-256")
        fun say(vararg parts: Any?) = out.update((parts.joinToString("\u0001") + "\n").toByteArray())
        for (e in events.sortedWith(ORDER)) say("event", e.song, e.what.name, e.value.toRawBits(), e.time, e.mood)
        for (l in lists.sortedBy { it.id }) {
            say("list", l.id, l.name, l.named)
            for (id in l.changed.keys.sorted()) say(id, l.said(id), l.changed[id], l.placed[id])
        }
        for (m in moodList.sortedBy { it.id }) say("mood", m.id, m.name, m.named, m.creators, m.chosen, m.kinds, m.never, m.refused)
        say("gone", gone.sorted())
        say("forgotten", forgotten.toSortedMap())
        say("sounds", shared().filter { it in sounds }.sorted())
        return out.digest().joinToString("") { "%02x".format(it) }
    }

    /** Everything for another device, without the sounds of the songs: only what "heard" says is there. */
    @Synchronized fun toShare(): JSONObject = shared().let { used ->
        common(songs.values.filter { it.id in used }) { null }.put("heard", JSONArray(used.filter { it in sounds }))
    }
    /** The sounds that another device doesn't have, seen by its [toShare]. */
    @Synchronized fun soundsFor(theirs: JSONObject): JSONObject {
        val have = theirs.getJSONArray("heard").strings().toSet()
        return JSONObject().also { out -> shared().forEach { id -> if (id !in have) sounds[id]?.let { out.put(id, pack(it)) } } }
    }

    /** Takes in what another device has. [first]: the two just met, so both creators' lists count. True when the mood they were in is gone. */
    fun merge(theirs: JSONObject, theirSounds: JSONObject, first: Boolean = false): Boolean {
        // (all read before anything is changed, in case something is wrong with it)
        val newSongs = theirs.getJSONArray("songs").objects().map(::songOf)
        val newSounds = theirSounds.keys().asSequence().mapNotNull { id -> unpack(theirSounds.getString(id))?.let { id to it } }.toMap()
        val newGone = goneOf(theirs)
        val newForgotten = forgottenOf(theirs)
        val newEvents = eventsOf(theirs)
        val newMoods = theirs.getJSONArray("moods").objects().map(::moodOf)
        val newLists = theirs.getJSONArray("playlists").objects().map { o ->
            Playlist(o.getLong("id"), o.getString("name"), o.getJSONArray("songs").strings(), o.getJSONArray("byDj").strings().toSet(), o.numbers("added"),
                moods = o.numbers("moods"), named = o.getLong("named"), placed = o.numbers("placed"), changed = o.numbers("changed"))
        }
        var moodGone = false
        change {
            for (s in newSongs) if (songs[s.id]?.genre == null) songs[s.id] = songs[s.id]?.copy(genre = s.genre) ?: s
            for ((id, sound) in newSounds) if (id in songs) sounds.putIfAbsent(id, sound)
            gone += newGone
            for ((mood, time) in newForgotten) forgotten[mood] = maxOf(time, forgotten[mood] ?: 0)

            val all = (events + newEvents).toSet().filter(::counts).sortedWith(ORDER)
            events.clear()
            events += all

            for (m in newMoods) {
                val i = moodList.indexOfFirst { it.id == m.id }
                if (i < 0) { moodList += m; continue }
                val mine = moodList[i]
                val name = listOf(mine, m).maxWith(compareBy({ it.named }, { it.name }))
                val creators = listOf(mine, m).maxWith(compareBy({ it.chosen }, { it.creators.joinToString("\n") }, { it.kinds.joinToString("\n") }))
                val never = listOf(mine, m).maxWith(compareBy({ it.refused }, { it.never.joinToString("\n") }))
                moodList[i] = Mood(m.id, name.name, creators.creators, name.named, creators.chosen, creators.kinds, never.never, never.refused)
                val both = (mine.creators + m.creators).distinct()
                val kinds = (mine.kinds + m.kinds).distinct()
                if (first && (both.size > creators.creators.size || kinds.size > creators.kinds.size)) moodList[i] = moodList[i].copy(creators = both, kinds = kinds, chosen = stamp())
                val nevers = (mine.never + m.never).distinct()
                if (first && nevers.size > never.never.size) moodList[i] = moodList[i].copy(never = nevers, refused = stamp())
            }
            moodList.removeAll { it.id != 0L && it.id in gone }
            if (moodList.none { it.id == current }) { current = 0; moodGone = true }

            for (other in newLists) {
                val i = lists.indexOfFirst { it.id == other.id }
                if (i < 0) lists += other else lists[i] = both(lists[i], other)
            }
            lists.removeAll { it.id in gone }
            latest = maxOf(latest, events.lastOrNull()?.time ?: 0, lists.maxOfOrNull { l -> maxOf(l.named, l.changed.values.maxOrNull() ?: 0) } ?: 0,
                moodList.maxOf { maxOf(it.named, it.chosen, it.refused) }, forgotten.values.maxOrNull() ?: 0)
        }
        return moodGone
    }

    private fun both(a: Playlist, b: Playlist): Playlist {
        val name = listOf(a, b).maxWith(compareBy({ it.named }, { it.name }))
        val from = (a.changed.keys + b.changed.keys).associateWith { id ->
            listOf(a, b).maxWith(compareBy({ it.changed[id] ?: -1L }, { id in it.placed }, { id !in it.byDj }, { it.added[id] ?: 0L }, { it.placed[id] ?: 0L }, { it.moods[id] ?: 0L }))
        }
        fun numbers(of: (Playlist) -> Map<String, Long>) = from.mapNotNull { (id, l) -> of(l)[id]?.let { id to it } }.toMap()
        val placed = numbers { it.placed }
        return a.copy(name = name.name, named = name.named, songs = placed.keys.sortedWith(compareBy({ placed[it] }, { it })), byDj = from.filter { (id, l) -> id in l.byDj }.keys,
            added = numbers { it.added }, moods = numbers { it.moods }, placed = placed, changed = numbers { it.changed })
    }
    /** What a playlist says about a song. */
    private fun Playlist.said(id: String) = listOf(id in songs, id in byDj, added[id], moods[id])

    // -- the file
    private fun save() {
        val used = shared() + files.keys
        val out = common(songs.values.filter { it.id in used }) { id -> sounds[id]?.let(::pack) }
            .put("version", 1)
            .put("creators", JSONArray(moodList.first { it.id == 0L }.creators))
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

    /** The songs that playlists and events are about. */
    private fun shared(): Set<String> = events.mapTo(HashSet()) { it.song }.also { all -> lists.forEach { all += it.songs } }

    /** What a file and another device both get. */
    private fun common(which: List<Song>, sound: (String) -> String?) = JSONObject()
        .put("songs", JSONArray(which.map {
            JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist).put("seconds", it.seconds)
                .put("cover", it.cover).put("genre", it.genre ?: JSONObject.NULL)
                .put("sound", sound(it.id) ?: JSONObject.NULL)
        }))
        .put("events", JSONArray(events.map { JSONArray(listOf(it.song, it.what.name, it.value, it.time, it.mood)) }))
        .put("playlists", JSONArray(lists.map { JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songs)).put("byDj", JSONArray(it.byDj)).put("added", JSONObject(it.added)).put("download", it.download).put("moods", JSONObject(it.moods))
            .put("named", it.named).put("placed", JSONObject(it.placed)).put("changed", JSONObject(it.changed)) }))
        .put("moods", JSONArray(moodList.map { JSONObject().put("id", it.id).put("name", it.name).put("creators", JSONArray(it.creators)).put("named", it.named).put("chosen", it.chosen).put("kinds", JSONArray(it.kinds)).put("never", JSONArray(it.never)).put("refused", it.refused) }))
        .put("gone", JSONArray(gone))
        .put("forgotten", JSONObject(forgotten.mapKeys { "${it.key}" }))

    private fun songOf(o: JSONObject) = Song(o.getString("id"), o.getString("title"), o.getString("artist"), o.getInt("seconds"), o.getString("cover"),
        if (o.isNull("genre")) null else o.getString("genre"))
    /** (what a newer Openfy wrote about something this one doesn't know is left out) */
    private fun eventsOf(all: JSONObject): List<Event> = all.getJSONArray("events").let { e -> (0 until e.length()).map(e::getJSONArray) }.mapNotNull {
        val what = What.entries.find { w -> w.name == it.getString(1) } ?: return@mapNotNull null
        Event(it.getString(0), what, it.getDouble(2), it.getLong(3), it.optLong(4))
    }
    private fun moodOf(o: JSONObject) = Mood(o.getLong("id"), o.getString("name"), o.getJSONArray("creators").strings(), o.optLong("named"), o.optLong("chosen"), o.optJSONArray("kinds")?.strings().orEmpty(),
        o.optJSONArray("never")?.strings().orEmpty(), o.optLong("refused"))
    private fun goneOf(all: JSONObject): List<Long> = all.optJSONArray("gone")?.let { g -> (0 until g.length()).map(g::getLong) }.orEmpty()
    private fun forgottenOf(all: JSONObject) = all.numbers("forgotten").mapKeys { it.key.toLong() }

    private fun load(from: File): Boolean {
        try {
            if (!from.exists()) return false
            val all = JSONObject(from.readText())
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear(); forLists.clear()
            for (o in all.getJSONArray("songs").objects()) {
                val song = songOf(o)
                songs[song.id] = song
                if (!o.isNull("sound")) unpack(o.getString("sound"))?.let { sounds[song.id] = it }
            }
            events += eventsOf(all)
            gone += goneOf(all)
            forgotten += forgottenOf(all)
            for (o in all.getJSONArray("playlists").objects()) {
                val name = o.getString("name")
                val list = o.getJSONArray("songs").strings()
                // (0.0.2 didn't write down who chose a song: its "Made for you" playlists were the DJ's)
                val byDj = o.optJSONArray("byDj")?.strings() ?: if (name.startsWith("Made for you")) list else emptyList()
                val added = o.numbers("added")
                // (older ones didn't write down when the DJ's songs came: in the order they're in)
                var last = 0L
                val placed = o.numbers("placed").takeIf { p -> list.all { it in p } } ?: list.associateWith { last = maxOf(last + 1, added[it] ?: 0); last }
                lists.add(Playlist(o.getLong("id"), name, list, byDj.toSet(), added, o.optBoolean("download"), o.numbers("moods"), o.optLong("named"), placed, placed + o.numbers("changed")))
            }
            // (0.0.2 had no moods: what its DJ learned is the first one's)
            moodList[0] = Mood(0, "Main", creators = all.getJSONArray("creators").strings())
            all.optJSONArray("moods")?.objects()?.map(::moodOf)
                ?.takeIf { it.isNotEmpty() }?.let { moodList.clear(); moodList.addAll(it) }
            current = all.optLong("mood").takeIf { m -> moodList.any { it.id == m } } ?: 0
            all.getJSONObject("downloads").let { d -> for (k in d.keys()) files[k] = d.getString(k) }
            all.optJSONArray("forLists")?.strings()?.let(forLists::addAll)
            downloadLiked = all.optBoolean("downloadLiked")
            latest = maxOf(events.maxOfOrNull { it.time } ?: 0, lists.maxOfOrNull { l -> maxOf(l.named, l.changed.values.maxOrNull() ?: 0, l.added.values.maxOrNull() ?: 0) } ?: 0,
                moodList.maxOf { maxOf(it.named, it.chosen, it.refused) }, forgotten.values.maxOrNull() ?: 0)
            // (older ones counted 1, 2, 3…, which would be the same on every device)
            if (lists.any { it.id < OWN } || moodList.any { it.id in 1 until OWN }) {
                val moods = (moodList.map { it.id } + events.map { it.mood } + lists.flatMap { it.moods.values } + current).filter { it in 1 until OWN }.distinct().associateWith { newId() }
                fun of(mood: Long) = moods[mood] ?: mood
                lists.replaceAll { l -> l.copy(id = if (l.id < OWN) newId() else l.id, moods = l.moods.mapValues { of(it.value) }) }
                moodList.replaceAll { it.copy(id = of(it.id)) }
                events.replaceAll { it.copy(mood = of(it.mood)) }
                current = of(current)
                try { save() } catch (e: java.io.IOException) { }
            }
            return true
        } catch (e: Exception) {
            songs.clear(); sounds.clear(); events.clear(); lists.clear(); files.clear(); forLists.clear(); gone.clear(); forgotten.clear(); latest = 0; moodList.clear(); moodList.add(Mood(0, "Main")); current = 0
            return false
        }
    }

    companion object {
        const val LIKED = -1L
        private const val OWN = 1L shl 32
        /** The DJ learns from this many of the latest songs. */
        private const val MOST = 3000

        private val ORDER = compareBy<Event>({ it.time }, { it.song }, { it.what }, { it.value }, { it.mood })
        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONObject.numbers(name: String): Map<String, Long> = optJSONObject(name)?.let { a -> a.keys().asSequence().associateWith(a::getLong) }.orEmpty()
        private fun JSONArray.strings() = (0 until length()).map { getString(it) }
        private fun pack(sound: FloatArray): String = Base64.getEncoder().encodeToString(ByteArray(sound.size) { (sound[it] * 255).toInt().toByte() })
        private fun unpack(text: String): FloatArray? =
            Base64.getDecoder().decode(text).takeIf { it.size == Sounds.SIZE }?.let { b -> FloatArray(b.size) { (b[it].toInt() and 255) / 255f } }
    }
}
