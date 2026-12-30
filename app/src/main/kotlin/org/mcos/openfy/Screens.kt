// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private enum class Tab(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home), SEARCH("Search", Icons.Default.Search), LIBRARY("Library", Icons.AutoMirrored.Filled.List)
}

/** Special lists in the library, next to the playlists (which have ids from 1 on). */
private const val LIKED = -1L
private const val DOWNLOADS = -2L

@Composable
fun Openfy() {
    val app = LocalContext.current.app
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var list by rememberSaveable { mutableStateOf<Long?>(null) }
    var player by rememberSaveable { mutableStateOf(false) }
    var quiz by rememberSaveable { mutableStateOf(false) }
    var sync by rememberSaveable { mutableStateOf(false) }
    var loved by rememberSaveable { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { app.messages.collectLatest { snack.showSnackbar(it) } }
    fun open(id: Long) { tab = Tab.LIBRARY; list = id; quiz = false; sync = false; loved = false; player = false }

    BackHandler(player || quiz || sync || loved || list != null || tab != Tab.HOME) {
        when {
            player -> player = false
            quiz -> { quiz = false; app.music.endQuiz() }
            sync -> sync = false
            loved -> loved = false
            list != null -> list = null
            else -> tab = Tab.HOME
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            if (!player && !quiz) Column {
                if (app.music.song != null || app.music.choosing) MiniPlayer { player = true }
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    for (t in Tab.entries) NavigationBarItem(tab == t, { list = null; sync = false; loved = false; tab = t }, { Icon(t.icon, null) }, label = { Text(t.title) })
                }
            }
        },
    ) { space ->
        Box(Modifier.fillMaxSize().padding(space)) {
            when {
                quiz -> QuizScreen(leave = { quiz = false; app.music.endQuiz() }, listen = { quiz = false; player = true })
                player -> PlayerScreen { player = false }
                sync -> SyncScreen { sync = false }
                loved -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading("Songs you love", Modifier.weight(1f))
                        IconButton({ loved = false }) { Icon(Icons.Default.Close, "Close") }
                    }
                    LovedSongs()
                }
                tab == Tab.HOME -> HomeScreen(startQuiz = { quiz = true }, open = ::open, showPlayer = { player = true }, showSync = { sync = true }, showLoved = { loved = true })
                tab == Tab.SEARCH -> SearchScreen()
                list != null -> ListScreen(list!!) { list = null }
                else -> LibraryScreen { list = it }
            }
        }
    }
}

@Composable
private fun MiniPlayer(open: () -> Unit) {
    val music = LocalContext.current.app.music
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = open).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val song = music.song
        if (song == null) return@Row Waiting("The DJ is choosing…")
        Cover(song, 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted, style = MaterialTheme.typography.bodyMedium)
        }
        PlayButton()
        IconButton(music::next) { Icon(painterResource(R.drawable.skip_next), "Skip") }
    }
}

@Composable
fun PlayButton(modifier: Modifier = Modifier) {
    val music = LocalContext.current.app.music
    IconButton(music::toggle, modifier) {
        if (music.playing) Icon(painterResource(R.drawable.pause), "Pause", modifier) else Icon(Icons.Default.PlayArrow, "Play", modifier)
    }
}

// -- Home
private class Learned(val songs: Int, val likes: List<String>, val dislikes: List<String>)

@Composable
private fun HomeScreen(startQuiz: () -> Unit, open: (Long) -> Unit, showPlayer: () -> Unit, showSync: () -> Unit, showLoved: () -> Unit) {
    val app = LocalContext.current.app
    val worker = rememberWorker()
    var forget by remember { mutableStateOf(false) }
    var ahead by remember { mutableStateOf(app.listenOnMobileData) }
    val learned by produceState<Learned?>(null, app.changes) {
        value = withContext(Dispatchers.Default) { app.library.taste().let { Learned(it.songs, it.words(true), it.words(false)) } }
    }
    if (forget) Sure("The DJ forgets what you finished, skipped and rated. Your playlists, liked songs and downloads stay.", "Start over", { forget = false }) { app.library.forgetTaste() }

    app.changes
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Text("Openfy", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Moods(app)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(if (app.library.moods().size == 1) "Your DJ" else "Your DJ for ${app.library.moods().first { it.id == app.library.mood }.name}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val l = learned
                Text(if (l == null || l.songs == 0) "This DJ knows nothing about you yet. It learns from what you skip, or from Find my taste." else "Learned from ${l.songs} ${if (l.songs == 1) "song" else "songs"} so far.",
                    Modifier.padding(vertical = 4.dp), color = muted)
                Button({ app.music.startDj(); showPlayer() }, Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Icon(Icons.Default.PlayArrow, null)
                    Text("Start the DJ", Modifier.padding(start = 8.dp))
                }
                TellTheDj(Modifier.padding(top = 8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text("Teach the DJ", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("Rate some songs from 1 to 10 and the DJ knows what music you like.", Modifier.padding(vertical = 4.dp), color = muted)
                Button(startQuiz, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Find my taste") }
                OutlinedButton(showLoved, Modifier.fillMaxWidth()) { Text("Add songs you love") }
                if ((learned?.songs ?: 0) >= 5) {
                    if (worker.busy) Waiting("Making your playlist. This takes about a minute.")
                    else OutlinedButton({ worker.run({ makePlaylist(app) }) { open(it.id) } }, Modifier.fillMaxWidth()) { Text("Make a playlist of 25 songs") }
                }
            }
        }
        learned?.let { l ->
            if (l.likes.isNotEmpty() || l.dislikes.isNotEmpty()) {
                Heading("What the DJ thinks", Modifier.padding(top = 12.dp))
                if (l.likes.isNotEmpty()) Note("You like: " + l.likes.joinToString(", "))
                if (l.dislikes.isNotEmpty()) Note("Not your thing: " + l.dislikes.joinToString(", "))
            }
        }
        app.syncs
        Column(Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClick = showSync).padding(horizontal = 16.dp, vertical = 8.dp)) {
            val computers = app.sync.devices
            Text("Sync with your computer")
            Text(if (computers.isEmpty()) "The same playlists, ratings and moods on both" else "Connected with ${computers.joinToString(", ") { it.name }}", color = muted, style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use mobile data freely")
                Text("For the DJ to listen to bits of songs before it picks, and for new songs of downloaded playlists. On Wi-Fi both always happen.", color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(ahead, { ahead = it; app.listenOnMobileData = it; DownloadService.sync(app) }, Modifier.padding(start = 12.dp),
                colors = SwitchDefaults.colors(uncheckedThumbColor = muted, uncheckedBorderColor = muted))
        }
        if ((learned?.songs ?: 0) > 0) TextButton({ forget = true }, Modifier.padding(horizontal = 4.dp)) { Text("Start the DJ over") }
    }
}

fun makePlaylist(app: App): Playlist {
    val mood = app.library.moods().first { it.id == app.library.mood }
    return app.library.newPlaylist(if (mood.id == 0L) "Made for you" else "Made for ${mood.name}", app.dj.playlist(25), byDj = true)
}

/** The moods to choose from. Each has its own DJ, which starts from nothing. */
@Composable
private fun Moods(app: App) {
    val now = app.library.moods().first { it.id == app.library.mood }
    var making by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (making) NameDialog("New mood", "", { making = false; app.newMood(it) }) { making = false }
    if (naming) NameDialog("Rename mood", now.name, { naming = false; app.library.renameMood(now.id, it) }) { naming = false }
    if (deleting) Sure("Delete the mood ${now.name}? What its DJ learned is gone. Your playlists, liked songs and downloads stay.", "Delete", { deleting = false }) { app.deleteMood(now.id) }
    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Mood", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        IconButton({ naming = true }) { Icon(Icons.Default.Edit, "Rename mood") }
        if (now.id != 0L) IconButton({ deleting = true }) { Icon(Icons.Default.Delete, "Delete mood") }
    }
    FlowRow(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in app.library.moods()) FilterChip(m.id == now.id, { app.chooseMood(m.id) }, { Text(m.name) })
        AssistChip({ making = true }, { Text("Create a new mood") }, leadingIcon = { Icon(Icons.Default.Add, null) })
    }
}

// -- Search
@Composable
private fun SearchScreen() {
    val app = LocalContext.current.app
    val worker = rememberWorker()
    val keyboard = LocalSoftwareKeyboardController.current
    val elsewhere = remember { FocusRequester() }
    var words by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Song>?>(null) }
    fun search() {
        if (words.isBlank()) return
        // (somewhere else than the field: with nothing chosen Android chooses the field again, and the keyboard comes back after every menu)
        elsewhere.requestFocus()
        keyboard?.hide()
        val w = words.trim()
        worker.run({ app.source.search(w) }) { found = it }
    }
    Column(Modifier.fillMaxSize().focusRequester(elsewhere).focusable()) {
        OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(16.dp), singleLine = true, placeholder = { Text("Songs or artists") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (words.isNotEmpty()) IconButton({ words = "" }) { Icon(Icons.Default.Close, "Clear") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
        if (worker.busy) Waiting("Searching…")
        val songs = found
        if (songs != null && songs.isEmpty()) Note("Nothing found.")
        LazyColumn(Modifier.fillMaxSize()) {
            // (the DJ goes on after the song that was tapped)
            itemsIndexed(songs.orEmpty()) { _, song -> SongRow(song) { app.music.play(listOf(song)) } }
        }
    }
}

// -- Library
@Composable
private fun LibraryScreen(open: (Long) -> Unit) {
    val app = LocalContext.current.app
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog("New playlist", "", { naming = false; app.library.newPlaylist(it) }) { naming = false }
    app.changes  // (read again after every change)
    val lists = app.library.playlists().reversed()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heading("Library", Modifier.weight(1f))
                TextButton({ naming = true }) { Icon(Icons.Default.Add, null); Text("New playlist") }
            }
        }
        item { ListRow("Liked songs", app.library.liked().size, { Icon(Icons.Default.Favorite, null, tint = MaterialTheme.colorScheme.primary) }) { open(LIKED) } }
        item { ListRow("Downloads", app.library.downloads().size, { Icon(painterResource(R.drawable.download), null, tint = MaterialTheme.colorScheme.primary) }) { open(DOWNLOADS) } }
        itemsIndexed(lists, key = { _, l -> l.id }) { _, l ->
            val first = l.songs.firstOrNull()?.let(app.library::song)
            ListRow(l.name, l.songs.size, { if (first != null) Cover(first, 48.dp) else Icon(painterResource(R.drawable.music_note), null, tint = muted) }) { open(l.id) }
        }
    }
}

@Composable
private fun ListRow(name: String, songs: Int, icon: @Composable () -> Unit, open: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { icon() }
        Column(Modifier.padding(start = 12.dp)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (songs == 1) "1 song" else "$songs songs", color = muted, style = MaterialTheme.typography.bodyMedium)
        }
    }

@Composable
private fun ListScreen(id: Long, back: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    app.changes
    val playlist = if (id > 0) app.library.playlist(id) else null
    if (id > 0 && playlist == null) return LaunchedEffect(Unit) { back() }
    val name = playlist?.name ?: if (id == LIKED) "Liked songs" else "Downloads"
    val songs = when (id) {
        LIKED -> app.library.liked()
        DOWNLOADS -> app.library.songs(app.library.downloads().keys.reversed())
        else -> app.library.songs(playlist!!.songs)
    }
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    if (stopping) AlertDialog(onDismissRequest = { stopping = false }, text = { Text("The MP3s of this playlist were downloaded by this switch. Delete them?") },
        confirmButton = { TextButton({ stopping = false; DownloadService.downloadList(app, id, false) }) { Text("Delete them") } },
        dismissButton = { TextButton({ stopping = false; DownloadService.downloadList(app, id, false, keepFiles = true) }) { Text("Keep them") } })
    if (naming) NameDialog("Rename playlist", name, { naming = false; app.library.rename(id, it) }) { naming = false }
    if (deleting) Sure("Delete the playlist $name? ${if (app.library.isDownloaded(id)) "Its MP3s are deleted too." else "Downloaded songs stay on your phone."}", "Delete", { deleting = false }) { app.library.deletePlaylist(id); back() }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(name, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (playlist != null) {
                    IconButton({ naming = true }) { Icon(Icons.Default.Edit, "Rename") }
                    IconButton({ deleting = true }) { Icon(Icons.Default.Delete, "Delete playlist") }
                }
            }
        }
        if (songs.isEmpty()) item {
            Note(when (id) {
                LIKED -> "Songs you like with the heart are here."
                DOWNLOADS -> "Songs you download are here, and in Music/Openfy on your phone."
                else -> "Empty. Add songs with the three dots next to them. When you play the playlist, the DJ goes on adding more like them."
            })
        } else item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Button({ app.music.play(songs, of = playlist) }) { Text("Play all") }
                OutlinedButton({ app.music.play(songs.shuffled(), of = playlist) }, Modifier.padding(horizontal = 8.dp)) { Text("Shuffle") }
            }
        }
        if (id != DOWNLOADS && (songs.isNotEmpty() || app.library.isDownloaded(id))) item {
            val on = app.library.isDownloaded(id)
            val have = app.library.downloads().let { have -> songs.count { it.id in have } }
            Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { if (it || have == 0) DownloadService.downloadList(app, id, it) else stopping = true }
                .padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Download playlist")
                    if (on) Text(when {
                        have == songs.size -> "All songs are downloaded. New ones will be too."
                        !app.mayListenAhead && songs.none { it.id in app.downloading } -> "$have of ${songs.size} songs downloaded. The rest waits for Wi-Fi."
                        else -> "$have of ${songs.size} songs downloaded"
                    }, color = muted, style = MaterialTheme.typography.bodyMedium)
                }
                Switch(on, null)
            }
        }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, song ->
            SongRow(song, if (playlist != null) "Remove from this playlist" to { app.library.remove(id, song.id) } else null,
                if (playlist != null && song.id in playlist.byDj) "${song.artist} · Added by the DJ" else null) { app.music.play(songs, i, playlist) }
        }
    }
}
