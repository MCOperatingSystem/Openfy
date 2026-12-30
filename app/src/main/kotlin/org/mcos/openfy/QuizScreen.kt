// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers

/** First the creators, the songs and the kinds of music they like, and what they never want to hear (all can be skipped), then songs to rate, then the DJ plays. */
@Composable
fun QuizScreen(leave: () -> Unit, listen: () -> Unit) {
    val app = LocalContext.current.app
    var quiz by remember { mutableStateOf<Quiz?>(null) }
    var songs by remember { mutableStateOf(false) }
    var kinds by remember { mutableStateOf(false) }
    var never by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading("Find my taste", Modifier.weight(1f))
            IconButton(leave) { Icon(Icons.Default.Close, "Close") }
        }
        val q = quiz
        when {
            q == null && never -> key("never") {
                Kinds("What do you never want to hear?", app.library.never().map(Genres::typed), keep = true) { names ->
                    app.library.chooseNever(names)
                    quiz = Quiz(app.library, app.source, app.ear)
                }
            }
            q == null && kinds -> Kinds("What kinds of music do you like?", app.library.kinds()) { names ->
                app.library.chooseKinds(names)
                never = true
            }
            q == null && songs -> {
                LovedSongs { Button({ kinds = true }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Text("Next") } }
            }
            q == null -> Creators { names ->
                app.library.chooseCreators(names)
                songs = true
            }
            else -> Rating(q) { app.music.endQuiz(); app.music.startDj(); listen() }
        }
    }
}

@Composable
private fun Creators(done: (List<String>) -> Unit) {
    val app = LocalContext.current.app
    var chosen by remember { mutableStateOf(app.library.creators()) }
    var words by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(listOf<String>()) }
    val worker = rememberWorker()
    LaunchedEffect(words) {
        if (words.trim().length < 2) { found = emptyList(); return@LaunchedEffect }
        delay(500)  // (until they stop typing)
        val w = words.trim()
        worker.run({ app.source.creators(w) }) { found = it }
    }
    fun add(name: String) { chosen = (chosen + name).distinct(); words = "" }
    Note("Which artists or creators do you like?")
    OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, placeholder = { Text("Type a name") },
        leadingIcon = { Icon(Icons.Default.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (words.isNotBlank()) add(found.firstOrNull() ?: words.trim()) }))
    if (worker.busy) Waiting("Searching…")
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (name in found) if (name !in chosen) SuggestionChip({ add(name) }, { Text(name) })
    }
    if (chosen.isNotEmpty()) {
        Note("You like:")
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (name in chosen) InputChip(true, { chosen = chosen - name }, { Text(name) }, trailingIcon = { Icon(Icons.Default.Close, "Remove $name") })
        }
    }
    Row(Modifier.padding(16.dp)) {
        if (chosen.isNotEmpty()) Button({ done(chosen) }) { Text("Next") }
        TextButton({ done(emptyList()) }) { Text("Skip this question") }
    }
}

/** Searching for songs they love, without waiting until the DJ finds them. */
@Composable
fun LovedSongs(next: @Composable () -> Unit = {}) {
    val app = LocalContext.current.app
    val keyboard = LocalSoftwareKeyboardController.current
    var words by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(listOf<Song>()) }
    var added by remember { mutableStateOf(listOf<Song>()) }
    val worker = rememberWorker()
    LaunchedEffect(words) {
        val w = words.trim()
        if (w.length < 2) { found = emptyList(); return@LaunchedEffect }
        delay(700)  // (until they stop typing)
        worker.run({ app.source.search(w) }) { found = it.filter(Song::pickable).take(8) }
    }
    app.changes  // (the hearts)
    Note("Which songs do you love? The DJ looks for more like them.")
    OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, placeholder = { Text("Type a song") },
        leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (words.isNotEmpty()) IconButton({ words = "" }) { Icon(Icons.Default.Close, "Clear") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }))
    val mine = added.filter { app.library.isLiked(it.id) }
    if (mine.isNotEmpty()) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (s in mine) InputChip(true, { app.love(s, false) }, { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, trailingIcon = { Icon(Icons.Default.Close, "Remove ${s.title}") })
    }
    next()  // (above the songs, which can be many)
    if (worker.busy) Waiting("Searching…")
    for (s in found) {
        val loved = app.library.isLiked(s.id)
        Row(Modifier.fillMaxWidth().clickable { app.love(s, !loved); if (!loved) added = (added + s).distinctBy { it.id } }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s, 48.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${s.artist} · ${minutes(s.seconds)}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(if (loved) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (loved) "You love ${s.title}" else "Love ${s.title}", tint = if (loved) MaterialTheme.colorScheme.primary else muted)
        }
    }
}

@Composable
private fun Kinds(question: String, now: List<String>, /** Skipping changes nothing. */ keep: Boolean = false, done: (List<String>) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var chosen by remember { mutableStateOf(now) }
    var words by remember { mutableStateOf("") }
    fun add() { if (words.isNotBlank()) chosen = (chosen + Genres.typed(words)).distinct(); words = "" }
    Note(question)
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (name in chosen) if (Genres[name] == null) InputChip(true, { chosen = chosen - name }, { Text(name) }, trailingIcon = { Icon(Icons.Default.Close, "Remove $name") })
        for (g in Genres.ALL.sortedBy { it.label }) FilterChip(g.name in chosen, { chosen = if (g.name in chosen) chosen - g.name else chosen + g.name }, { Text(g.title) })
    }
    OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), singleLine = true, placeholder = { Text("Type something else") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add(); keyboard?.hide() }))
    Row(Modifier.padding(16.dp)) {
        // (what's still in the field counts too)
        if (chosen.isNotEmpty() || words.isNotBlank()) Button({ add(); done(chosen) }) { Text("Next") }
        TextButton({ done(if (keep && chosen.isNotEmpty()) now else emptyList()) }) { Text("Skip this question") }
    }
}

@Composable
private fun Rating(quiz: Quiz, done: () -> Unit) {
    val app = LocalContext.current.app
    val worker = rememberWorker()
    var song by remember { mutableStateOf<Song?>(null) }
    var failed by remember { mutableStateOf(false) }
    var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(turn) {
        failed = false
        worker.run({ quiz.next() }, { failed = true }) { song = it; app.music.preview(it) }
    }
    fun rate(rating: Int?) {
        val s = song ?: return
        song = null
        // (on the app's own scope: leaving the screen doesn't lose the answer)
        app.scope.launch {
            kotlinx.coroutines.withContext(Dispatchers.IO) { quiz.rate(s, rating) }
            launch(Dispatchers.IO) { if (rating != null) try { quiz.hear(s) } catch (e: Exception) { android.util.Log.w("Openfy", "Couldn't listen", e) } }
            turn++
        }
    }
    turn  // (the counts below change with it)
    if (!quiz.enough) LinearProgressIndicator({ quiz.rated / Quiz.ENOUGH.toFloat() }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp))
    Note(quiz.progress)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val s = song
        if (failed) {
            Note("No song arrived.")
            Button({ turn++ }) { Text("Try again") }
        } else if (s == null) Waiting("Looking for the next song…")
        else {
            Cover(s, 200.dp)
            Text(s.title, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(s.artist, color = muted, textAlign = TextAlign.Center)
            if (app.music.loading) Waiting("Loading…") else PlayButton()
            Text("How much do you like it?", Modifier.padding(8.dp))
            Numbers { rate(it) }
            TextButton({ rate(null) }) { Text("I can't say") }
        }
        if (quiz.enough) Button(done, Modifier.padding(vertical = 8.dp)) { Text("Start the DJ now") }
    }
}
