// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Connects a computer, and shows whether it's in sync. */
@Composable
fun SyncScreen(back: () -> Unit) {
    val app = LocalContext.current.app
    val sync = app.sync
    app.syncs  // (read again after every change)
    app.changes
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var stopping by remember { mutableStateOf<Device?>(null) }
    LaunchedEffect(app.syncs) { while (true) { now = System.currentTimeMillis(); delay(10_000) } }
    // (a phone that falls asleep can't be found)
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        if (sync.devices.isEmpty()) sync.startMeeting()
        onDispose { view.keepScreenOn = false; sync.stopMeeting() }
    }
    stopping?.let { d -> Sure("Stop syncing with ${d.name}? Both keep everything they have now.", "Stop syncing", { stopping = null }) { sync.forget(d) } }

    val meeting = sync.meeting
    LaunchedEffect(meeting) { if (meeting is Meeting.Done) { app.say("${meeting.name} is connected"); sync.stopMeeting() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Sync with your computer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Note("Playlists, liked songs, ratings, moods and what the DJs learned are the same on both. No account: the two talk to each other directly, encrypted.")
        val devices = sync.devices
        for (d in devices) Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(d.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (d.last == 0L) "Connected. It syncs when Openfy is open on both." else ago(d.last, now), color = muted)
                val playlists = app.library.playlists().size
                if (d.last != 0L) Text(when (playlists) { 0 -> "No playlists yet."; 1 -> "Your playlist is on both: here under Library, on your computer on the left."; else -> "Your $playlists playlists are on both: here under Library, on your computer on the left." }, color = muted)
                TextButton({ stopping = d }) { Text("Stop syncing") }
            }
        }
        when (meeting) {
            null, is Meeting.Done -> OutlinedButton(sync::startMeeting, Modifier.padding(16.dp)) { Text(if (devices.isEmpty()) "Connect a computer" else "Connect another computer") }
            Meeting.Looking -> {
                Waiting("Waiting for your computer…")
                Text("On your computer, open Openfy and press Sync with phone. Both need to be in the same network, such as your Wi-Fi at home.", Modifier.padding(horizontal = 16.dp))
            }
            is Meeting.Compare -> Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Does ${meeting.name} show this number?")
                Text(meeting.number.chunked(3).joinToString(" "), Modifier.padding(16.dp), style = MaterialTheme.typography.displayMedium)
                if (meeting.said) Waiting("Now press Yes on ${meeting.name} too.")
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ sync.compared(true) }) { Text("Yes, it's the same") }
                    OutlinedButton({ sync.compared(false) }) { Text("No") }
                }
            }
            is Meeting.Failed -> {
                Note("Not connected: the number wasn't confirmed on both.")
                Button(sync::startMeeting, Modifier.padding(horizontal = 16.dp)) { Text("Try again") }
            }
        }
    }
}
