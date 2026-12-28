// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** The player for the lock screen, headphones and cars: "next" works while the DJ is still choosing too. */
private class ForAndroid(private val music: Music) : ForwardingSimpleBasePlayer(music.player) {
    override fun getState(): State {
        val state = super.getState()
        if (music.quiz || music.song == null) return state
        val commands = state.availableCommands.buildUpon().addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build()
        return state.buildUpon().setAvailableCommands(commands).build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (seekCommand != Player.COMMAND_SEEK_TO_NEXT && seekCommand != Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        music.next()
        return Futures.immediateVoidFuture()
    }
}

/** Keeps the music on with the screen off, and gives Android its buttons for it. */
class PlayerService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, ForAndroid(app.music)).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }
}
