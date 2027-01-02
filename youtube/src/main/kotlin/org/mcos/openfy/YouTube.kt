// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory as Filter
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Finds music on YouTube (with NewPipe Extractor: no account, no key). [aac]: only give out sound as M4A/AAC, which every song has. */
class YouTube(private val aac: Boolean = false) : Source {
    private val service = ServiceList.YouTube

    init {
        val here = Locale.getDefault()
        NewPipe.init(Web, Localization("en", "GB"), ContentCountry(here.country.ifEmpty { "US" }))
    }

    /** (YouTube Music now and then answers with nothing: ask again, then ask the normal YouTube) */
    override fun search(words: String): List<Song> {
        for (where in listOf(Filter.MUSIC_SONGS, Filter.MUSIC_SONGS, Filter.VIDEOS)) {
            val songs = find(words, where).filterIsInstance<StreamInfoItem>().mapNotNull(::song)
            if (songs.isNotEmpty()) return songs
        }
        return emptyList()
    }

    /** (YouTube Music's own artist search is unfinished in NewPipe Extractor: the artists of the songs it finds instead) */
    override fun creators(words: String): List<String> {
        val found = search(words).flatMap { it.artist.split(", ", " & ").map(String::trim) }.filter { it.isNotEmpty() }
        val often = found.groupingBy { it }.eachCount()
        return often.keys.sortedWith(compareByDescending<String> { it.contains(words.trim(), ignoreCase = true) }.thenByDescending { often[it] }).take(6)
    }

    override fun byCreator(name: String): List<Song> {
        val all = search(name)
        return all.filter { it.artist.contains(name, ignoreCase = true) }.ifEmpty { all }
    }

    /** (NewPipe Extractor leaves out how often songs were played, so this asks YouTube Music by itself) */
    override fun versions(title: String): List<Played> {
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20261201.01.00").put("hl", "en").put("gl", "US")
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("query", title).put("params", "EgWKAQIIAWoKEAkQChAFEAMQBA==").toString().toByteArray()
        val answer = Web.execute(Request.newBuilder().post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body).setHeader("Content-Type", "application/json").build())
        if (answer.responseCode() >= 400) throw IOException("YouTube said ${answer.responseCode()}")
        return played(JSONObject(answer.responseBody()))
    }

    /** YouTube's own mix for this song. */
    override fun similar(song: Song): List<Song> =
        PlaylistInfo.getInfo(service, "https://www.youtube.com/watch?v=${song.id}&list=RD${song.id}").relatedItems
            .mapNotNull(::song).filter { it.id != song.id }

    /** From one of the first few playlists people made of that genre. */
    override fun genre(genre: Genre): List<Song> {
        val lists = find(genre.words, Filter.MUSIC_PLAYLISTS).filterIsInstance<PlaylistInfoItem>().take(5).shuffled()
        for (list in lists) {
            val songs = try { PlaylistInfo.getInfo(service, list.url).relatedItems.mapNotNull(::song) } catch (e: Exception) { continue }
            if (songs.count { it.pickable } >= 5) return songs
        }
        // (some genres are mostly hour-long mixes)
        return search(genre.words).filter { it.pickable }.ifEmpty { search("${genre.name} song") }
    }

    /**
     * In some of its sessions YouTube only gives out the first megabyte of a song (since the summer of
     * 2026). Every call here is a new session, so the address is tried out: when it's one of those,
     * another of YouTube's apps is asked, and after that [Steady] asks again.
     */
    override fun audio(id: String): String {
        val address = usual(id)
        if (whole(address)) return address
        return try { other(id)?.takeIf(::whole) } catch (e: Exception) { null } ?: throw IOException("YouTube only gives out the beginning of the song")
    }

    override fun hopeless(e: Throwable) = e is ReCaptchaException || e is SignInConfirmNotBotException || e is PrivateContentException ||
        e is PaidContentException || e is AgeRestrictedContentException || e is GeographicRestrictionException || e is YoutubeMusicPremiumContentException

    /** Whether the end of the file can be had too. */
    private fun whole(address: String): Boolean {
        val size = Regex("[?&]clen=(\\d+)").find(address)?.groupValues?.get(1)?.toLongOrNull() ?: return true
        if (size <= 1_000_000) return true
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("Range", "bytes=${size - 2}-${size - 1}")
            return c.responseCode < 400
        } finally {
            c.disconnect()
        }
    }

    /** The sound as YouTube gives it to its app for people who make videos (yt-dlp uses it for the same reason). */
    private fun other(id: String): String? {
        val client = JSONObject().put("clientName", "IOS_PRODUCER").put("clientVersion", "0.147.945").put("deviceMake", "Apple")
            .put("deviceModel", "iPhone16,2").put("osName", "iPhone").put("osVersion", "18.3.2.22D82").put("hl", "en").put("gl", "US")
        fun ask(what: String, more: JSONObject): JSONObject {
            val body = more.put("context", JSONObject().put("client", client)).toString().toByteArray()
            val answer = Web.execute(Request.newBuilder().post("https://www.youtube.com/youtubei/v1/$what?prettyPrint=false", body)
                .setHeader("Content-Type", "application/json").setHeader("X-YouTube-Client-Name", "92").setHeader("X-YouTube-Client-Version", "0.147.945")
                .setHeader("User-Agent", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)").build())
            return JSONObject(answer.responseBody())
        }
        client.put("visitorData", ask("visitor_id", JSONObject()).getJSONObject("responseContext").getString("visitorData"))
        val formats = ask("player", JSONObject().put("videoId", id).put("contentCheckOk", true).put("racyCheckOk", true))
            .getJSONObject("streamingData").getJSONArray("adaptiveFormats")
        // (140 is the same M4A file that every other way gives)
        return (0 until formats.length()).map(formats::getJSONObject).firstOrNull { it.optInt("itag") == 140 && it.has("url") }?.getString("url")
    }

    private fun usual(id: String): String {
        val streams = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id").audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && (!aac || it.format == MediaFormat.M4A) }
        // (dubbed videos have several languages: the first is the original)
        val original = streams.firstOrNull()?.audioTrackId
        return streams.filter { it.audioTrackId == original }.maxByOrNull { it.averageBitrate }?.content
            ?: throw IOException("YouTube gave no sound for this song")
    }

    private fun find(words: String, filter: String) =
        SearchInfo.getInfo(service, service.searchQHFactory.fromQuery(words, listOf(filter), "")).relatedItems

    private fun song(item: StreamInfoItem): Song? {
        if (item.isShortFormContent || item.duration <= 0) return null
        val id = ID.find(item.url)?.groupValues?.get(1) ?: return null
        val (artist, title) = names(item.uploaderName.orEmpty(), item.name)
        return Song(id, title, artist, item.duration.toInt(), "https://i.ytimg.com/vi/$id/mqdefault.jpg")
    }

    internal companion object {
        private val ID = Regex("(?:v=|youtu\\.be/)([\\w-]{11})")
        private val EXTRA = Regex("\\s*[(\\[][^)\\]]*\\b(official|lyrics?|audio|video|visuali[sz]er|hd|hq|4k|m/v)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
        private val VERSION = Regex("^(\\d{4}|remaster|live|radio|extended|original|from|single|album|mono|stereo|acoustic|remix|instrumental|edit).*", RegexOption.IGNORE_CASE)

        /** The songs of an answer of YouTube Music: title; artist, album and length; "1.9B plays". */
        fun played(answer: JSONObject): List<Played> {
            val rows = ArrayList<JSONObject>()
            fun look(at: Any?) {
                // (Android's own JSON can't do more than this)
                if (at is JSONObject) for (k in at.keys()) { if (k == "musicResponsiveListItemRenderer") rows += at.getJSONObject(k) else look(at.get(k)) }
                else if (at is JSONArray) for (i in 0 until at.length()) look(at.get(i))
            }
            look(answer)
            return rows.mapNotNull { row ->
                val columns = row.optJSONArray("flexColumns") ?: return@mapNotNull null
                val (title, about, plays) = (0 until 3).map { i ->
                    val runs = columns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs")
                    runs?.let { r -> (0 until r.length()).joinToString("") { r.getJSONObject(it).optString("text") } }.orEmpty()
                }
                val id = row.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
                val parts = about.split(" \u2022 ")
                val seconds = parts.last().split(":").map { it.toIntOrNull() ?: return@mapNotNull null }.fold(0) { all, n -> all * 60 + n }
                val many = Regex("^([\\d.]+)([KMB]?) play").find(plays) ?: return@mapNotNull null
                if (id.isEmpty()) return@mapNotNull null
                Played(Song(id, title, parts[0], seconds, "https://i.ytimg.com/vi/$id/mqdefault.jpg"),
                    (many.groupValues[1].toDouble() * mapOf("K" to 1e3, "M" to 1e6, "B" to 1e9).getOrDefault(many.groupValues[2], 1.0)).toLong())
            }
        }

        /** The artist and the title. Videos are often called "Artist - Title (Official Video)", by anybody. */
        fun names(by: String, called: String): Pair<String, String> {
            val uploader = by.removeSuffix(" - Topic").removeSuffix("VEVO").trim()
            val title = called.replace(EXTRA) { if (Song.isVersion(it.value)) it.value else "" }.trim().ifEmpty { called }
            val parts = title.split(" - ", " \u2013 ", limit = 2).map { it.trim().trim('"') }
            if (parts.size < 2 || parts.any { it.isEmpty() } || VERSION.matches(parts[1])) return uploader to title
            fun simple(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
            // "Title - Artist", by the artist
            if (simple(parts[1]) == simple(uploader)) return uploader to parts[0]
            return parts[0] to parts[1]
        }
    }

    /** NewPipe Extractor's way to the internet. */
    private object Web : Downloader() {
        override fun execute(request: Request): Response {
            val c = URL(request.url()).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.requestMethod = request.httpMethod()
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0")
                for ((name, values) in request.headers()) {
                    values.forEachIndexed { i, v -> if (i == 0) c.setRequestProperty(name, v) else c.addRequestProperty(name, v) }
                }
                request.dataToSend()?.let { c.doOutput = true; c.outputStream.use { o -> o.write(it) } }
                val code = c.responseCode
                if (code == 429) throw ReCaptchaException("YouTube is asking to wait", request.url())
                val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
                return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, body, c.url.toString())
            } finally {
                c.disconnect()
            }
        }
    }
}
