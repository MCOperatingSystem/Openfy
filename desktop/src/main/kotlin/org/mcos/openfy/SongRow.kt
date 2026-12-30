// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Insets
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JProgressBar
import javax.swing.JTextField
import javax.swing.SwingUtilities

/** A song in a list. [remove]: for lists it can be taken out of. */
class Line(val song: Song, val remove: Pair<String, () -> Unit>? = null, val below: String? = null, val play: () -> Unit)

/** One song on the screen. */
class SongRow(private val app: App) : Box({ null }, 12, BorderLayout(12, 0), 6) {
    private lateinit var line: Line
    private var over = false
    private val cover = Cover(44)
    private val title = label()
    private val below = label()
    private val bar = JProgressBar(0, 100).apply { preferredSize = Dimension(100, 3) }
    private val like = IconButton(Icons.favoriteBorder, "Like", 18) { app.like(line.song) }
    private val more = IconButton(Icons.moreVert, "More", 18) { menu(this, 0, height) }

    init {
        fill = { if (over) Theme.raised else null }
        add(cover, BorderLayout.WEST)
        add(Column(2, Insets(4, 0, 0, 0)).apply { add(title); add(below); add(bar) }, BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.RIGHT, 2, 5)).apply { isOpaque = false; add(like); add(more) }, BorderLayout.EAST)
        pressable("", { over = it; repaint() }, ::menu) { line.play() }
    }

    fun show(line: Line) {
        this.line = line
        val song = line.song
        cover.song = song
        title.text = song.title
        title.foreground = if (app.music.song?.id == song.id) Theme.accent else Theme.text
        below.text = line.below ?: "${song.artist} · ${minutes(song.seconds)}"
        below.foreground = Theme.muted
        val part = app.downloads.progress[song.id]
        bar.isVisible = part != null
        if (part != null) bar.value = (part * 100).toInt()
        val liked = app.library.isLiked(song.id)
        like.colour = { if (liked) Theme.accent else Theme.muted }
        like.set(if (liked) Icons.favorite else Icons.favoriteBorder, if (liked) "Unlike" else "Like")
        more.colour = { Theme.muted }
        more.set(Icons.moreVert, "More for ${song.title}")
        name = "Play ${song.title}"
        getAccessibleContext().accessibleName = "Play ${song.title} by ${song.artist}"
    }

    private fun menu(at: Component, x: Int, y: Int) = songMenu(app, line).show(at, x, y)
}

fun App.like(song: Song) {
    val loved = !library.isLiked(song.id)
    library.happened(song, if (loved) What.LIKED else What.UNLIKED)
    if (loved) music.hear(song)
}

/** 1 to 10 to choose from. The DJ of this mood learns it at once. */
fun rateMenu(app: App, song: Song) = JPopupMenu().also { menu ->
    val now = app.library.rating(song.id)
    menu.add(Column(8, Insets(10, 12, 12, 12)).apply {
        add(label("How much do you like it?"))
        add(label(song.title, "small", Theme.muted))
        add(JPanel(java.awt.GridLayout(1, 10, 6, 0)).apply {
            isOpaque = false
            for (n in 1..10) add(button("$n", n == now) { menu.isVisible = false; app.library.happened(song, What.RATED, n.toDouble()); app.say("Rated $n of 10") }.apply { putClientProperty("FlatLaf.style", "${getClientProperty("FlatLaf.style")}; margin: 6,2,6,2"); preferredSize = Dimension(38, 34) })
        })
    })
}

fun songMenu(app: App, line: Line) = JPopupMenu().apply {
    val song = line.song
    fun choice(text: String, what: () -> Unit) = add(JMenuItem(text).apply { putClientProperty("html.disable", true); name = text; addActionListener { what() } })
    choice("Play next") { app.music.playNext(song) }
    choice(if (app.library.isLiked(song.id)) "Unlike" else "Like") { app.like(song) }
    choice(app.library.rating(song.id)?.let { "Your rating: $it of 10…" } ?: "Rate from 1 to 10…") {
        // (after this menu is gone)
        val at = activeWindow().mousePosition ?: java.awt.Point(activeWindow().width / 2, activeWindow().height / 2)
        SwingUtilities.invokeLater { rateMenu(app, song).show(activeWindow(), at.x, at.y) }
    }
    choice("Add to playlist…") { addToPlaylist(app, song) }
    // (the songs of a downloaded playlist come and go with it)
    if (song.id in app.library.downloads()) { if (song.id !in app.library.wanted()) choice("Delete the MP3") { app.downloads.delete(song) } }
    else choice("Download as MP3") { app.downloads.start(listOf(song)) }
    line.remove?.let { (words, what) -> choice(words, what) }
}

fun addToPlaylist(app: App, song: Song) {
    val lists = app.library.playlists().reversed()
    val menu = JPopupMenu()
    menu.add(JMenuItem("New playlist…", Icons.add.icon(16)).apply {
        name = "New playlist…"
        addActionListener { askName("New playlist", "") { name -> app.library.newPlaylist(name, listOf(song)); app.say("Added to $name") } }
    })
    if (lists.isNotEmpty()) menu.addSeparator()
    for (list in lists.take(25)) menu.add(JMenuItem().apply {
        putClientProperty("html.disable", true)
        text = list.name
        name = list.name
        addActionListener { app.library.add(list.id, song); app.music.added(list.id, song); app.say("Added to ${list.name}") }
    })
    val window = activeWindow()
    val at = window.mousePosition ?: java.awt.Point(window.width / 2, window.height / 2)
    // (after the menu this was chosen from is gone)
    SwingUtilities.invokeLater { menu.show(window, at.x, at.y) }
}

fun activeWindow(): java.awt.Window = java.awt.Window.getWindows().first { it.isVisible && it is javax.swing.JFrame }

fun askName(title: String, name: String, done: (String) -> Unit) {
    val field = JTextField(name, 24).apply { this.name = "Name"; selectAll() }
    val pane = JOptionPane(arrayOf<Any>(label("Name"), field), JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION, null, arrayOf("Save", "Cancel"), "Save")
    val dialog = pane.createDialog(activeWindow(), title)
    field.addActionListener { pane.value = "Save" }
    dialog.addWindowListener(object : java.awt.event.WindowAdapter() { override fun windowOpened(e: java.awt.event.WindowEvent) { field.requestFocusInWindow() } })
    dialog.isVisible = true
    dialog.dispose()
    if (pane.value == "Save" && field.text.isNotBlank()) done(field.text.trim())
}

fun sure(question: String, yes: String, what: () -> Unit) {
    val words = note(question, Theme.text).apply { columns = 34; setSize(380, 10) }
    if (JOptionPane.showOptionDialog(activeWindow(), words, "Openfy", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, arrayOf(yes, "Cancel"), "Cancel") == 0) what()
}

/** Asks to choose one of [answers] (0, 1…); closing the window chooses none. */
fun choose(question: String, vararg answers: String, what: (Int) -> Unit) {
    val words = note(question, Theme.text).apply { columns = 34; setSize(380, 10) }
    val got = JOptionPane.showOptionDialog(activeWindow(), words, "Openfy", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, arrayOf(*answers, "Cancel"), answers.last())
    if (got in answers.indices) what(got)
}

/** Songs below each other. The rows are kept and only shown again, so that nothing jumps. */
class SongList(private val app: App) : Column() {
    private var ids = listOf<String>()
    private val rows = ArrayList<SongRow>()
    fun show(lines: List<Line>) {
        while (rows.size > lines.size) remove(rows.removeLast())
        while (rows.size < lines.size) rows += SongRow(app).also { add(it) }
        for ((row, line) in rows.zip(lines)) row.show(line)
        val now = lines.map { it.song.id }
        if (now != ids) { ids = now; revalidate(); repaint() }
    }
}
