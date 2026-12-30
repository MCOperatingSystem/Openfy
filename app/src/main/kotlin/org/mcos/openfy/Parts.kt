// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
fun Cover(song: Song, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(if (size > 100.dp) 16.dp else 8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.music_note), null, Modifier.size(size / 3), tint = muted)
        AsyncImage(song.cover, null, Modifier.size(size), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = muted)

fun minutes(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/** One song in a list. [onRemove] is for lists it can be taken out of. */
@Composable
fun SongRow(song: Song, onRemove: Pair<String, () -> Unit>? = null, below: String? = null, onClick: () -> Unit) {
    val app = LocalContext.current.app
    val now = app.music.song?.id == song.id
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(song, 48.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(below ?: "${song.artist} · ${minutes(song.seconds)}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted, style = MaterialTheme.typography.bodyMedium)
            app.downloading[song.id]?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth().padding(top = 4.dp)) }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More for ${song.title}", tint = muted) }
            SongMenu(song, menu, onRemove) { menu = false }
        }
    }
}

@Composable
private fun SongMenu(song: Song, open: Boolean, onRemove: Pair<String, () -> Unit>?, close: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    var adding by remember { mutableStateOf(false) }
    var rating by remember { mutableStateOf(false) }
    if (adding) AddToPlaylist(song) { adding = false }
    if (rating) AlertDialog(onDismissRequest = { rating = false }, title = { Text("How much do you like it?") }, text = {
        Column {
            Text(song.title, Modifier.padding(bottom = 12.dp), color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Numbers(app.library.rating(song.id)) { rating = false; app.rate(song, it) }
        }
    }, confirmButton = { TextButton({ rating = false }) { Text("Cancel") } })
    if (!open) return
    val liked = app.library.isLiked(song.id)
    val saved = song.id in app.library.downloads()
    DropdownMenu(true, close) {
        @Composable fun choice(text: String, what: () -> Unit) = DropdownMenuItem({ Text(text) }, { close(); what() })
        choice(if (liked) "Unlike" else "Like") { app.love(song, !liked) }
        choice(app.library.rating(song.id)?.let { "Your rating: $it of 10" } ?: "Rate from 1 to 10") { rating = true }
        choice("Add to playlist") { adding = true }
        choice("Play next") { app.music.playNext(song) }
        // (the songs of a downloaded playlist come and go with it)
        if (saved) { if (song.id !in app.library.wanted()) choice("Delete the MP3") { DownloadService.delete(context, song) } }
        else choice("Download as MP3") { DownloadService.download(context, listOf(song)) }
        onRemove?.let { (words, what) -> choice(words, what) }
    }
}

/** 1 to 10 to choose from; [now] is the one they gave before. */
@Composable
fun Numbers(now: Int? = null, rate: (Int) -> Unit) =
    FlowRow(maxItemsInEachRow = 5, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in 1..10) {
            val modifier = Modifier.weight(1f).semantics { selected = n == now }
            if (n == now) Button({ rate(n) }, modifier, contentPadding = PaddingValues(0.dp)) { Text("$n") }
            else FilledTonalButton({ rate(n) }, modifier, contentPadding = PaddingValues(0.dp)) { Text("$n") }
        }
    }

/** The DJ of this mood learns it at once. */
fun App.love(song: Song, loved: Boolean) {
    library.happened(song, if (loved) What.LIKED else What.UNLIKED)
    if (loved) music.hear(song)
}

fun App.rate(song: Song, rating: Int) {
    library.happened(song, What.RATED, rating.toDouble())
    say("Rated $rating of 10")
}

@Composable
fun AddToPlaylist(song: Song, close: () -> Unit) {
    val app = LocalContext.current.app
    var naming by remember { mutableStateOf(false) }
    if (naming) return NameDialog("New playlist", "", { name -> app.library.newPlaylist(name, listOf(song)); app.say("Added to $name"); close() }, close)
    AlertDialog(onDismissRequest = close, confirmButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Add to playlist") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            item {
                Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Add, null, Modifier.padding(end = 12.dp))
                    Text("New playlist")
                }
            }
            items(app.library.playlists().reversed(), key = { it.id }) { list ->
                Text(list.name, Modifier.fillMaxWidth().clickable { app.library.add(list.id, song); app.music.added(list.id, song); app.say("Added to ${list.name}"); close() }.padding(vertical = 14.dp))
            }
        }
    })
}

@Composable
fun NameDialog(title: String, name: String, done: (String) -> Unit, close: () -> Unit) {
    var text by remember { mutableStateOf(name) }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text("Name") }, singleLine = true) },
        confirmButton = { TextButton({ done(text.trim()) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
fun Sure(question: String, yes: String, close: () -> Unit, what: () -> Unit) =
    AlertDialog(onDismissRequest = close, text = { Text(question) },
        confirmButton = { TextButton({ close(); what() }) { Text(yes) } }, dismissButton = { TextButton(close) { Text("Cancel") } })

@Composable
fun Waiting(text: String) = Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
    Text(text, Modifier.padding(start = 12.dp), color = muted)
}

/** Does something slow away from the screen's thread, and says it when it fails. */
@Composable
fun rememberWorker(): Worker {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    return remember { Worker(app, scope) }
}

class Worker(private val app: App, private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    private var job: kotlinx.coroutines.Job? = null

    /** (a newer job replaces the one before) */
    fun <T> run(slow: suspend () -> T, failed: () -> Unit = {}, then: (T) -> Unit) {
        job?.cancel()
        job = scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) { runCatching { slow() } }
            busy = false
            result.onSuccess(then).onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("Openfy", "Didn't work", it)
                app.say(app.explain(it))
                failed()
            }
        }
    }
}
