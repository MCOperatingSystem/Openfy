// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import javax.swing.Timer

/** Connects a phone, and shows whether it's in sync. */
class SyncScreen(private val app: App) : Screen(14) {
    private val sync = app.sync
    private val body = Column(14)
    private var shown: Any? = null
    // ("5 minutes ago" gets older)
    private val clock = Timer(10_000) { refresh() }

    init {
        page.add(label("Sync with your phone", "h1"))
        page.add(note("Playlists, liked songs, ratings, moods and what the DJs learned are the same on both. No account: the two talk to each other directly, encrypted."))
        page.add(body)
    }

    override fun shown() { clock.start(); if (sync.devices.isEmpty()) sync.startMeeting() }
    override fun left() { clock.stop(); sync.stopMeeting() }

    override fun refresh() {
        val meeting = sync.meeting
        if (meeting is Meeting.Done) { app.say("${meeting.name} is connected"); sync.stopMeeting(); return }
        val devices = sync.devices.map { it to status(it) }
        val playlists = app.library.playlists().size
        val now = Triple(meeting, devices, playlists)
        if (shown == now) return
        shown = now
        body.removeAll()
        for ((device, words) in devices) body.add(Box().apply {
            add(label(device.name, "h2"))
            add(note(words))
            if (device.last != 0L) add(note(when (playlists) { 0 -> "No playlists yet."; 1 -> "Your playlist is on both: here on the left, on your phone under Library."; else -> "Your $playlists playlists are on both: here on the left, on your phone under Library." }))
            add(row(button("Stop syncing") { sure("Stop syncing with ${device.name}? Both keep everything they have now.", "Stop syncing") { sync.forget(device) } }))
        })
        when (meeting) {
            null, is Meeting.Done -> body.add(row(button(if (devices.isEmpty()) "Connect a phone" else "Connect another phone", devices.isEmpty()) { sync.startMeeting() }))
            Meeting.Looking -> {
                body.add(busy("Looking for your phone…"))
                body.add(note("On your phone, open Openfy and press Sync with your computer on its Home screen. Both need to be in the same network, such as your Wi-Fi at home.", Theme.text))
            }
            is Meeting.Compare -> body.add(Box().apply {
                add(note("Does ${meeting.name} show this number?", Theme.text))
                add(label(meeting.number.chunked(3).joinToString(" "), "h00").apply { name = "The number" })
                if (meeting.said) add(busy("Now press Yes on ${meeting.name} too."))
                else add(row(button("Yes, it's the same", true) { sync.compared(true) }, button("No") { sync.compared(false) }))
            })
            is Meeting.Failed -> {
                body.add(note("Not connected: the number wasn't confirmed on both.", Theme.text))
                body.add(row(button("Try again", true) { sync.startMeeting() }))
            }
        }
        page.revalidate()
        page.repaint()
    }

    private fun status(device: Device): String = when {
        device.refused -> "It doesn't sync with this computer any more. Connect it again to go on."
        device.last == 0L -> "Connected. It syncs when Openfy is open on both."
        device.older -> "In sync, but one of the two has an older Openfy, so some things can't be the same. Update Openfy on both."
        else -> ago(device.last)
    }
}
