// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(close: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val music = app.music
    app.changes
    val song = music.song
    var adding by remember { mutableStateOf(false) }
    if (adding && song != null) AddToPlaylist(song) { adding = false }
    LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Row(Modifier.fillMaxWidth()) { IconButton(close) { Icon(Icons.Default.KeyboardArrowDown, "Close the player") } } }
        if (song == null) {
            item { if (music.choosing) Waiting("The DJ is choosing your first song…") else Note("Nothing is playing.") }
            item { TellTheDj(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            return@LazyColumn
        }
        item {
            Cover(song, 200.dp, Modifier.padding(vertical = 8.dp))
            Text(song.title, Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(song.artist, Modifier.padding(horizontal = 24.dp), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (if (music.waiting) "The DJ is choosing the next song…" else music.whys[song.id])?.let { Text(it, Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        item { Position(music, song) }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                val liked = app.library.isLiked(song.id)
                IconButton({ app.library.happened(song, if (liked) What.UNLIKED else What.LIKED) }) {
                    Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (liked) "Unlike" else "Like", tint = if (liked) MaterialTheme.colorScheme.primary else muted)
                }
                IconButton(music::previous) { Icon(painterResource(R.drawable.skip_previous), "Back", Modifier.size(36.dp)) }
                if (music.loading) CircularProgressIndicator(Modifier.size(64.dp).padding(8.dp)) else PlayButton(Modifier.size(64.dp))
                IconButton(music::next) { Icon(painterResource(R.drawable.skip_next), "Skip", Modifier.size(36.dp)) }
                IconButton({ adding = true }) { Icon(Icons.Default.Add, "Add to playlist", tint = muted) }
            }
        }
        item { TellTheDj(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) }
        item {
            val part = app.downloading[song.id]
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (part != null) {
                    CircularProgressIndicator({ part }, Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text("Making the MP3… ${(part * 100).toInt()}%", Modifier.padding(start = 8.dp), color = muted)
                } else if (song.id in app.library.downloads()) Text("On your phone as an MP3", color = muted)
                else androidx.compose.material3.TextButton({ DownloadService.download(context, listOf(song)) }) {
                    Icon(painterResource(R.drawable.download), null)
                    Text("Download as MP3", Modifier.padding(start = 8.dp))
                }
            }
        }
        item {
            val rated = app.library.rating(song.id)
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (rated == null) "Rate this song" else "Your rating: $rated of 10", Modifier.padding(bottom = 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
                Numbers(rated) { app.rate(song, it) }
            }
        }
        val next = music.queue.drop(music.index + 1)
        item {
            Column(Modifier.fillMaxWidth()) {
                Heading("Up next")
                if (next.isEmpty()) Note("The DJ is thinking about the next song…")
            }
        }
        itemsIndexed(next) { i, s ->
            SongRow(s, "Remove from the queue" to { music.removeAt(music.index + 1 + i) }, music.whys[s.id]?.let { "${s.artist} · $it" }) { music.jump(music.index + 1 + i) }
        }
    }
}

/** Where they say what they want to hear next, and what they said lately: the fainter, the less it counts. */
@Composable
fun TellTheDj(modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val keyboard = LocalSoftwareKeyboardController.current
    val elsewhere = remember { FocusRequester() }
    var words by rememberSaveable { mutableStateOf("") }
    fun tell() {
        if (words.isBlank()) return
        // (somewhere else than the field, or the keyboard comes back after every menu)
        elsewhere.requestFocus()
        keyboard?.hide()
        if (app.music.wish(words)) words = "" else app.say("Tell the DJ what you want more or less of, like: more jazz, never rap")
    }
    Column(modifier.fillMaxWidth().focusRequester(elsewhere).focusable()) {
        OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Tell the DJ") }, placeholder = { Text("more jazz, never rap, happy songs") },
            trailingIcon = { if (words.isNotBlank()) IconButton({ tell() }) { Icon(Icons.AutoMirrored.Filled.Send, "Tell the DJ now") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { tell() }))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // (read again when one of them changes)
            app.changes
            app.music.wishes
            for (w in app.wishes.shown()) InputChip(true, { app.music.forget(w) }, { Text(w.words, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.alpha(0.45f + 0.55f * w.strength.toFloat()),
                trailingIcon = { Icon(Icons.Default.Close, "Forget ${w.words}") })
        }
    }
}

@Composable
private fun Position(music: Music, song: Song) {
    var at by remember(song.id) { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(song.id) {
        while (true) {
            if (!dragging) at = music.player.currentPosition / 1000f
            delay(500)
        }
    }
    Column(Modifier.padding(horizontal = 24.dp)) {
        Slider(at.coerceIn(0f, song.seconds.toFloat()), { dragging = true; at = it }, valueRange = 0f..song.seconds.toFloat(),
            onValueChangeFinished = { music.seek((at * 1000).toLong()); dragging = false })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(minutes(at.toInt()), color = muted, style = MaterialTheme.typography.bodySmall)
            Text(minutes(song.seconds), color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
