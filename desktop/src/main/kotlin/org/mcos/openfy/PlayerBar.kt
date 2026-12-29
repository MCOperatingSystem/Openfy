// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.SwingConstants
import javax.swing.Timer
import javax.swing.plaf.basic.BasicSliderUI

/** What's playing, at the bottom of the window. */
class PlayerBar(private val app: App, showQueue: () -> Unit) : JPanel(GridBagLayout()) {
    private val music = app.music
    private val cover = Cover(56)
    private val title = label("", "h4")
    private val artist = label()
    private val why = label("", "small")
    private val like = IconButton(Icons.favoriteBorder, "Like") { music.song?.let(app::like) }
    private val back = IconButton(Icons.skipPrevious, "Back", 24) { music.previous() }
    private val play = IconButton(Icons.playArrow, "Play", 34) { music.toggle() }
    private val skip = IconButton(Icons.skipNext, "Skip", 24) { music.next() }
    private val at = label("0:00", "small", Theme.muted)
    private val end = label("0:00", "small", Theme.muted)
    private val place = slider(0, 1000, 0, "Position") { music.song?.let { s -> music.seek(value * 1L * s.seconds) } }
    private val rate: IconButton = IconButton(Icons.starBorder, "Rate from 1 to 10") { music.song?.let { s -> rateMenu(app, s).let { it.show(this, width / 2 - it.preferredSize.width / 2, -it.preferredSize.height - 16) } } }
    private val list = IconButton(Icons.add, "Add to playlist") { music.song?.let { addToPlaylist(app, it) } }
    private val save = IconButton(Icons.download, "Download as MP3") { music.song?.let { app.downloads.start(listOf(it)) } }
    private val queue = IconButton(Icons.queueMusic, "Up next") { showQueue() }
    private var loud = 1f
    private val mute: IconButton = IconButton(Icons.volumeUp, "Mute") { setVolume(if (music.volume > 0) 0f.also { loud = music.volume } else loud) }
    private val volume = slider(0, 100, (music.volume * 100).toInt(), "Volume") { setVolume(value / 100f) }

    init {
        background = Theme.card
        border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.line), BorderFactory.createEmptyBorder(10, 16, 10, 16))
        why.foreground = Theme.accent
        artist.foreground = Theme.muted
        volume.preferredSize = Dimension(100, volume.preferredSize.height)
        // (the volume follows while it's dragged)
        volume.addChangeListener { if (volume.valueIsAdjusting) setVolume(volume.value / 100f) }
        val names = Column(1, Insets(0, 0, 0, 0)).apply { add(title); add(artist); add(why) }
        val centred = JPanel(GridBagLayout()).apply { isOpaque = false; add(names, GridBagConstraints().apply { weightx = 1.0; fill = GridBagConstraints.HORIZONTAL }) }
        val left = JPanel(BorderLayout(12, 0)).apply { isOpaque = false; add(cover, BorderLayout.WEST); add(centred, BorderLayout.CENTER); add(like, BorderLayout.EAST) }
        val buttons = JPanel(FlowLayout(FlowLayout.CENTER, 10, 0)).apply { isOpaque = false; add(back); add(play); add(skip) }
        val line = JPanel(BorderLayout(8, 0)).apply { isOpaque = false; add(at, BorderLayout.WEST); add(place, BorderLayout.CENTER); add(end, BorderLayout.EAST) }
        val middle = Column().apply { add(buttons); add(line) }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 0)).apply { isOpaque = false; add(rate); add(list); add(save); add(queue); add(mute); add(volume) }
        fun put(c: JComponent, x: Int, wide: Double) {
            c.preferredSize = Dimension(10, c.preferredSize.height)
            c.minimumSize = Dimension(10, c.preferredSize.height)
            add(c, GridBagConstraints(x, 0, 1, 1, wide, 0.0, GridBagConstraints.CENTER, GridBagConstraints.HORIZONTAL, Insets(0, 8, 0, 8), 0, 0))
        }
        names.minimumSize = Dimension(10, 10)
        put(left, 0, 1.0)
        put(middle, 1, 1.4)
        put(right, 2, 1.0)
        preferredSize = Dimension(10, 92)
        Timer(250) { tick() }.start()
        refresh()
    }

    private fun setVolume(v: Float) {
        music.volume = v
        if (!volume.valueIsAdjusting) volume.value = (v * 100).toInt()
        mute.set(if (v > 0) Icons.volumeUp else Icons.volumeOff, if (v > 0) "Mute" else "Unmute")
    }

    private fun tick() {
        val song = music.song
        if (place.valueIsAdjusting) { if (song != null) at.text = minutes((place.value * 1L * song.seconds / 1000).toInt()); return }
        val ms = music.position
        at.text = minutes((ms / 1000).toInt())
        place.value = if (song == null) 0 else (ms / song.seconds).toInt()
    }

    fun refresh() {
        val song = music.song
        cover.song = song
        title.text = song?.title ?: if (music.choosing) "The DJ is choosing…" else "Nothing is playing"
        artist.text = song?.artist ?: ""
        why.text = when {
            song == null -> ""
            music.waiting -> "The DJ is choosing the next song…"
            music.loading -> "Loading…"
            else -> music.whys[song.id] ?: ""
        }
        artist.isVisible = artist.text.isNotEmpty()
        why.isVisible = why.text.isNotEmpty()
        val liked = song != null && app.library.isLiked(song.id)
        like.colour = { if (liked) Theme.accent else Theme.muted }
        like.set(if (liked) Icons.favorite else Icons.favoriteBorder, if (liked) "Unlike" else "Like")
        like.repaint()
        val rated = song?.let { app.library.rating(it.id) }
        rate.colour = { if (rated != null) Theme.accent else Theme.muted }
        rate.set(if (rated != null) Icons.star else Icons.starBorder, if (rated != null) "Your rating: $rated of 10" else "Rate from 1 to 10")
        rate.repaint()
        val on = music.wanted && (music.playing || music.loading)
        play.set(if (on) Icons.pause else Icons.playArrow, if (on) "Pause" else "Play")
        for (b in listOf(like, rate, back, skip, list, place)) b.isEnabled = song != null && !(music.quiz && (b === skip || b === back || b === rate))
        val part = song?.let { app.downloads.progress[it.id] }
        val saved = song != null && song.id in app.library.downloads()
        save.isEnabled = song != null && part == null && !saved
        save.set(Icons.download, if (part != null) "Making the MP3… ${(part * 100).toInt()}%" else if (saved) "Saved as an MP3" else "Download as MP3")
        end.text = minutes(song?.seconds ?: 0)
        mute.set(if (music.volume > 0) Icons.volumeUp else Icons.volumeOff, if (music.volume > 0) "Mute" else "Unmute")
        tick()
    }

    /** A slider that goes right to where it's clicked. [set] is called when the person lets go. */
    private fun slider(from: Int, to: Int, now: Int, says: String, set: JSlider.() -> Unit) = JSlider(SwingConstants.HORIZONTAL, from, to, now).apply {
        name = says
        getAccessibleContext().accessibleName = says
        isOpaque = false
        isFocusable = false
        for (l in mouseListeners) if (l is BasicSliderUI.TrackListener) removeMouseListener(l)
        for (l in mouseMotionListeners) if (l is BasicSliderUI.TrackListener) removeMouseMotionListener(l)
        val mouse = object : MouseAdapter() {
            private fun go(e: MouseEvent) { value = from + ((e.x - 8.0) / (width - 16) * (to - from)).toInt().coerceIn(0, to - from) }
            override fun mousePressed(e: MouseEvent) { if (isEnabled) { valueIsAdjusting = true; go(e) } }
            override fun mouseDragged(e: MouseEvent) { if (isEnabled) go(e) }
            override fun mouseReleased(e: MouseEvent) { if (isEnabled) { go(e); valueIsAdjusting = false; set() } }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }
}
