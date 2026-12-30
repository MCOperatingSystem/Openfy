// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Insets
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** Does something slow away from the window's thread, and says it when it fails. */
class Worker(private val app: App) {
    private var job: Job? = null
    val busy get() = job?.isActive == true
    fun stop() { job?.cancel() }
    /** (a newer job replaces the one before) */
    fun <T> run(slow: () -> T, failed: () -> Unit = {}, after: Long = 0, then: (T) -> Unit) {
        job?.cancel()
        job = app.scope.launch {
            delay(after)
            val result = try { runInterruptible(Dispatchers.IO) { slow() } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                App.log("Didn't work", e)
                app.say(app.explain(e))
                app.scope.launch { failed() }
                return@launch
            }
            app.scope.launch { then(result) }
        }
    }
}

/** One screen. [refresh] is called whenever something changed while it's shown. */
abstract class Screen(gap: Int = 0) {
    val page = Page(gap)
    val view: JScrollPane = page.scrolling()
    open fun refresh() {}
    open fun shown() {}
    open fun left() {}
}

private const val LIKED = -1L
private const val DOWNLOADS = -2L

class Window(private val app: App) : JFrame("Openfy") {
    private val main = JPanel(BorderLayout()).apply { isOpaque = false; isFocusable = true }
    private val side = Column(2, Insets(18, 12, 12, 12))
    private val lists = Column(2)
    private val message = label()
    private val messages = JPanel(FlowLayout(FlowLayout.CENTER, 0, 6)).apply {
        isOpaque = false
        isVisible = false
        add(Box({ Theme.raised }, 999, BorderLayout(), 0).apply { border = BorderFactory.createEmptyBorder(8, 18, 8, 18); add(message) })
    }
    private val hide = Timer(5000) { messages.isVisible = false }.apply { isRepeats = false }
    private val home = Home(app, this)
    private val search = Search(app)
    private var screen: Screen = home
    private var fresh = false
    private val bar: PlayerBar

    init {
        iconImages = listOf(16, 24, 32, 48, 64, 128, 256).map(::ownIcon)
        contentPane.background = Theme.background
        contentPane.layout = BorderLayout()
        bar = PlayerBar(app) { if (screen is UpNext) show(home) else show(UpNext(app)) }
        val left = JPanel(BorderLayout()).apply {
            background = Theme.card
            preferredSize = Dimension(210, 10)
            add(side, BorderLayout.NORTH)
            add(Page().apply { border = BorderFactory.createEmptyBorder(0, 12, 12, 12); add(lists) }.scrolling(), BorderLayout.CENTER)
        }
        contentPane.add(left, BorderLayout.WEST)
        contentPane.add(JPanel(BorderLayout()).apply { isOpaque = false; add(main, BorderLayout.CENTER); add(messages, BorderLayout.SOUTH) }, BorderLayout.CENTER)
        contentPane.add(bar, BorderLayout.SOUTH)
        app.say = { message.text = it; messages.isVisible = true; messages.revalidate(); hide.restart(); App.log("says: $it") }
        app.changed = { if (!fresh) { fresh = true; SwingUtilities.invokeLater { fresh = false; refresh() } } }

        minimumSize = Dimension(780, 520)
        size = Dimension(1040, 700)
        setLocationRelativeTo(null)
        app.settings.getProperty("window")?.split(" ")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }?.let { (x, y, w, h) ->
            val place = Rectangle(x, y, w, h)
            // (not on a screen that isn't there any more)
            if (java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { it.defaultConfiguration.bounds.intersection(place).let { i -> i.width > 200 && i.height > 200 } }) bounds = place
        }
        if (app.settings.getProperty("maximised") == "true") extendedState = MAXIMIZED_BOTH
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() { override fun windowClosing(e: WindowEvent) = leave()
            override fun windowOpened(e: WindowEvent) { main.requestFocusInWindow() }
        })
        // the space bar plays and pauses, except while typing or on a button
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher { e ->
            val on = e.component
            if (e.id != KeyEvent.KEY_PRESSED || e.keyCode != KeyEvent.VK_SPACE || !isActive || on is JTextField || on is JButton || on is SongRow || on is Entry) false
            else { app.music.toggle(); true }
        }
        show(home)
    }

    fun leave() {
        if (app.downloads.left > 0) return sure("Songs are still being downloaded. Close Openfy anyway?", "Close") { exit() }
        exit()
    }
    private fun exit() {
        if (extendedState and MAXIMIZED_BOTH == 0) app.settings["window"] = "$x $y $width $height"
        app.settings["maximised"] = "${extendedState and MAXIMIZED_BOTH != 0}"
        app.saveSettings()
        dispose()
        System.exit(0)
    }

    fun show(screen: Screen) {
        this.screen.left()
        this.screen = screen
        main.removeAll()
        main.add(screen.view, BorderLayout.CENTER)
        main.requestFocusInWindow()
        screen.shown()
        refresh()
        main.revalidate()
        main.repaint()
    }
    fun home() = show(home)
    fun openList(id: Long) = show(ListScreen(app, this, id))

    private fun refresh() {
        screen.refresh()
        bar.refresh()
        val now = screen
        fun entry(name: String, glyph: Glyph, on: Boolean, open: () -> Unit) = Entry(name, glyph, on, open)
        side.show(listOf(
            entry("Home", Icons.home, now is Home || now is QuizScreen) { show(home) },
            entry("Search", Icons.search, now is Search) { show(search) },
            entry("Liked songs", Icons.favorite, now is ListScreen && now.id == LIKED) { openList(LIKED) },
            entry("Downloads", Icons.download, now is ListScreen && now.id == DOWNLOADS) { openList(DOWNLOADS) },
            entry("Sync with phone", Icons.sync, now is SyncScreen) { show(SyncScreen(app)) },
        ), head = label("Openfy", "h1").apply { border = BorderFactory.createEmptyBorder(0, 10, 12, 0) })
        lists.show(listOf(entry("New playlist", Icons.add, false) { askName("New playlist", "") { openList(app.library.newPlaylist(it).id) } }) +
            app.library.playlists().reversed().map { l -> entry(l.name, Icons.queueMusic, now is ListScreen && now.id == l.id) { openList(l.id) } },
            head = label("Playlists", colour = Theme.muted).apply { border = BorderFactory.createEmptyBorder(8, 10, 4, 0) })
    }

    /** (only when they changed: the one with the keyboard's focus stays) */
    private fun Column.show(entries: List<Entry>, head: Component) {
        val now = components.filterIsInstance<Entry>()
        if (now.map { it.says } == entries.map { it.says }) return now.zip(entries).forEach { (a, b) -> a.become(b) }
        removeAll()
        add(head)
        entries.forEach(::add)
        revalidate()
        repaint()
    }

    companion object {
        /** The app's own icon (art/Openfy.svg). */
        fun ownIcon(size: Int): BufferedImage {
            var icon = javax.imageio.ImageIO.read(Window::class.java.getResource("/icon.png"))
            // (by halves: shrinking it a lot at once would leave rough edges)
            while (icon.width != size) {
                val next = maxOf(size, icon.width / 2)
                val small = BufferedImage(next, next, BufferedImage.TYPE_INT_ARGB)
                small.createGraphics().apply {
                    setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    drawImage(icon, 0, 0, next, next, null)
                    dispose()
                }
                icon = small
            }
            return icon
        }
    }
}

/** A line of the menu on the left. */
class Entry(val says: String, glyph: Glyph, private var on: Boolean, private var open: () -> Unit) : Box({ null }, 12, BorderLayout(10, 0), 0) {
    private var over = false
    private val text = label(says)
    init {
        border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
        fill = { if (on) Theme.raised else if (over) Theme.line else null }
        add(javax.swing.JLabel(glyph.icon(18) { if (on) Theme.accent else Theme.muted }), BorderLayout.WEST)
        add(text, BorderLayout.CENTER)
        pressable(says, { over = it; repaint() }) { open() }
    }
    fun become(other: Entry) { open = other.open; if (on != other.on) { on = other.on; repaint() } }
}

// -- Home
private class Learned(val songs: Int, val likes: List<String>, val dislikes: List<String>)

class Home(private val app: App, private val window: Window) : Screen(14) {
    private val worker = Worker(app)
    private val reading = Worker(app)
    private var making = false
    private var learned: Learned? = null
    private var events: Any? = null
    private val moods = JPanel(Wrap()).apply { isOpaque = false }
    private var shown: Any? = null
    private val title = label("Your DJ", "h2")
    private val know = note("")
    private val make = button("Make a playlist of 25 songs") {
        making = true
        refresh()
        worker.run({ makePlaylist(app) }, { making = false; refresh() }) { making = false; refresh(); window.openList(it.id) }
    }
    private val tell = TellTheDj(app)
    private val wait = busy("Making your playlist. This takes about a minute.")
    private val thinks = Column(2)
    private val forget = button("Start the DJ over") { sure("The DJ forgets what you finished, skipped and rated. Your playlists, liked songs and downloads stay.", "Start over") { app.library.forgetTaste() } }

    init {
        page.add(moods)
        page.add(Box().apply {
            add(title)
            add(know)
            add(row(button("Start the DJ", true, Icons.playArrow.icon(18) { Theme.onAccent }) { app.music.startDj() }))
            add(tell)
        })
        page.add(Box().apply {
            add(label("Teach the DJ", "h2"))
            add(note("Rate some songs from 1 to 10 and the DJ knows what music you like."))
            add(row(button("Find my taste", true) { window.show(QuizScreen(app, window)) }, button("Add songs you love") { window.show(LovedScreen(app)) }, make))
            add(wait)
        })
        page.add(thinks)
        page.add(row(forget))
    }

    override fun refresh() {
        val now = app.library.mood to app.library.events().size
        showMoods()
        tell.refresh()
        if (now != events) {
            events = now
            reading.run({ app.library.taste().let { Learned(it.songs, it.words(true), it.words(false)) } }) { learned = it; draw() }
        }
        draw()
    }

    /** The moods to choose from. Each has its own DJ, which starts from nothing. */
    private fun showMoods() {
        val all = app.library.moods()
        val id = app.library.mood
        if (shown == all to id) return
        shown = all to id
        val now = all.first { it.id == id }
        title.text = if (all.size == 1) "Your DJ" else "Your DJ for ${now.name}"
        moods.removeAll()
        moods.add(label("Mood", colour = Theme.muted))
        for (m in all) moods.add(button(m.name, m.id == id) { app.chooseMood(m.id) }.apply { name = "Mood ${m.name}"; putClientProperty("html.disable", true) })
        moods.add(button("Create a new mood", icon = Icons.add.icon(16)) { askName("New mood", "") { app.newMood(it) } })
        moods.add(IconButton(Icons.edit, "Rename mood", 18) { askName("Rename mood", now.name) { app.library.renameMood(id, it) } })
        if (id != 0L) moods.add(IconButton(Icons.delete, "Delete mood", 18) {
            sure("Delete the mood ${now.name}? What its DJ learned is gone. Your playlists, liked songs and downloads stay.", "Delete") { app.deleteMood(id) }
        })
    }

    private fun draw() {
        val l = learned
        know.text = if (l == null || l.songs == 0) "This DJ knows nothing about you yet. It learns from what you skip, or from Find my taste." else "Learned from ${l.songs} ${if (l.songs == 1) "song" else "songs"} so far."
        make.isVisible = !making && (l?.songs ?: 0) >= 5
        wait.isVisible = making
        forget.isVisible = (l?.songs ?: 0) > 0
        val words = listOfNotNull(l?.likes?.takeIf { it.isNotEmpty() }?.let { "You like: " + it.joinToString(", ") },
            l?.dislikes?.takeIf { it.isNotEmpty() }?.let { "Not your thing: " + it.joinToString(", ") })
        if (thinks.components.drop(1).map { (it as javax.swing.JTextArea).text } != words) {
            thinks.removeAll()
            if (words.isNotEmpty()) { thinks.add(heading("What the DJ thinks")); words.forEach { thinks.add(note(it)) } }
        }
        page.revalidate()
        page.repaint()
    }
}

fun makePlaylist(app: App): Playlist {
    val mood = app.library.moods().first { it.id == app.library.mood }
    return app.library.newPlaylist(if (mood.id == 0L) "Made for you" else "Made for ${mood.name}", app.dj.playlist(25), byDj = true)
}

/** Where they say what they want to hear next, and what they said lately: the fainter, the less it counts. */
class TellTheDj(private val app: App) : Column(4) {
    private val said = JPanel(Wrap()).apply { isOpaque = false }
    private var shown = listOf<Wish>()
    private val field: JTextField = searchField("Tell the DJ: more jazz, never rap, happy songs", icon = Icons.queueMusic) { tell(it) }

    init { add(field); add(said); refresh() }

    private fun tell(words: String) {
        if (words.isEmpty()) return
        if (app.music.wish(words)) field.text = "" else app.say("Tell the DJ what you want more or less of, like: more jazz, never rap")
    }
    fun refresh() {
        val now = app.wishes.shown()
        if (now.map { it.words to it.strength } == shown.map { it.words to it.strength } && said.isVisible == now.isNotEmpty()) return
        shown = now
        said.removeAll()
        for (w in now) said.add(button(w.words, icon = Icons.close.icon(14)) { app.music.forget(w) }.apply {
            name = "Forget ${w.words}"
            putClientProperty("html.disable", true)
            val by = (0.45 + 0.55 * w.strength).toFloat()
            fun mix(a: Int, b: Int) = (a * by + b * (1 - by)).toInt()
            foreground = Color(mix(Theme.text.red, Theme.card.red), mix(Theme.text.green, Theme.card.green), mix(Theme.text.blue, Theme.card.blue))
        })
        said.isVisible = now.isNotEmpty()
        revalidate()
        repaint()
    }
}

/** A field to type a name into. [typed]: after every change, [enter]: with the Enter key. */
fun searchField(hint: String, typed: (String) -> Unit = {}, icon: Glyph = Icons.search, enter: (String) -> Unit) = JTextField().apply {
    name = hint
    getAccessibleContext().accessibleName = hint
    putClientProperty("JTextField.placeholderText", hint)
    putClientProperty("JTextField.leadingIcon", icon.icon(18) { Theme.muted })
    putClientProperty("JTextField.showClearButton", true)
    putClientProperty("FlatLaf.style", "margin: 8,10,8,10")
    addActionListener { enter(text.trim()) }
    document.addDocumentListener(object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent?) = typed(text.trim())
        override fun removeUpdate(e: DocumentEvent?) = typed(text.trim())
        override fun changedUpdate(e: DocumentEvent?) {}
    })
}

// -- Search
class Search(private val app: App) : Screen(10) {
    private val worker = Worker(app)
    private var found = listOf<Song>()
    private val wait = busy("Searching…").apply { isVisible = false }
    private val nothing = note("Nothing found.").apply { isVisible = false }
    private val list = SongList(app)
    private val field = searchField("Songs or artists") { search(it) }

    init { page.add(field); page.add(wait); page.add(nothing); page.add(list) }

    private fun search(words: String) {
        if (words.isEmpty()) return
        wait.isVisible = true
        nothing.isVisible = false
        worker.run({ app.source.search(words) }, { wait.isVisible = false }) {
            wait.isVisible = false
            found = it
            nothing.isVisible = it.isEmpty()
            refresh()
            view.verticalScrollBar.value = 0
        }
    }
    override fun shown() { SwingUtilities.invokeLater { field.requestFocusInWindow() } }
    // (the DJ goes on after the song that was clicked)
    override fun refresh() = list.show(found.map { s -> Line(s) { app.music.play(listOf(s)) } })
}

// -- a playlist, the liked songs, the downloads
class ListScreen(private val app: App, private val window: Window, val id: Long) : Screen(6) {
    private val title = label("", "h1")
    private val empty = note("")
    private var songs = listOf<Song>()
    private val list = SongList(app)
    private val edit = row(
        button("Rename", icon = Icons.edit.icon(16)) { askName("Rename playlist", title.text) { app.library.rename(id, it) } },
        button("Delete playlist", icon = Icons.delete.icon(16)) {
            sure("Delete the playlist ${title.text}? ${if (app.library.isDownloaded(id)) "Its MP3s are deleted too." else "Downloaded songs stay on your computer."}", "Delete") { window.home(); app.library.deletePlaylist(id) }
        })
    private val folder = button("Open the folder") {
        try { app.downloads.folder.mkdirs(); java.awt.Desktop.getDesktop().open(app.downloads.folder) } catch (e: Exception) { app.say("The songs are in ${app.downloads.folder.path}") }
    }
    private val save = Switch("Download playlist") { on ->
        if (on || songs.none { it.id in app.library.downloads() }) app.downloads.download(id, on)
        else choose("The MP3s of this playlist were downloaded by this switch. Delete them?", "Delete them", "Keep them") { app.downloads.download(id, false, keepFiles = it == 1) }
        refresh()
    }
    private val saved = note("")
    private val all = row(button("Play all", true, Icons.playArrow.icon(18) { Theme.onAccent }) { app.music.play(songs, of = app.library.playlist(id)) }, button("Shuffle") { app.music.play(songs.shuffled(), of = app.library.playlist(id)) }, save, folder)

    init { page.add(title); page.add(all); page.add(saved); page.add(edit); page.add(empty); page.add(list) }

    override fun refresh() {
        val playlist = if (id > 0) app.library.playlist(id) ?: return else null
        title.text = playlist?.name ?: if (id == LIKED) "Liked songs" else "Downloads"
        songs = when (id) {
            LIKED -> app.library.liked()
            DOWNLOADS -> app.library.songs(app.library.downloads().keys.reversed())
            else -> app.library.songs(playlist!!.songs)
        }
        empty.isVisible = songs.isEmpty()
        empty.text = when (id) {
            LIKED -> "Songs you like with the heart are here."
            DOWNLOADS -> "Songs you download are here, and in ${app.downloads.folder.path}."
            else -> "Empty. Add songs with the three dots next to them. When you play the playlist, the DJ goes on adding more like them."
        }
        all.isVisible = songs.isNotEmpty() || app.library.isDownloaded(id)
        save.isVisible = id != DOWNLOADS
        save.isSelected = app.library.isDownloaded(id)
        saved.isVisible = save.isSelected
        val there = app.library.downloads().let { have -> songs.count { it.id in have } }
        saved.text = if (there == songs.size) "All songs are downloaded. New ones will be too." else "$there of ${songs.size} songs downloaded"
        folder.isVisible = id == DOWNLOADS
        edit.isVisible = playlist != null
        list.show(songs.mapIndexed { i, s ->
            Line(s, if (playlist != null) "Remove from this playlist" to { app.library.remove(id, s.id) } else null,
                if (playlist != null && s.id in playlist.byDj) "${s.artist} · Added by the DJ" else null) { app.music.play(songs, i, playlist) }
        })
    }
}

// -- what comes next
class UpNext(private val app: App) : Screen(6) {
    private val none = note("The DJ is choosing…")
    private val list = SongList(app)
    private val tell = TellTheDj(app)
    init { page.add(label("Up next", "h1")); page.add(tell); page.add(none); page.add(list) }
    override fun refresh() {
        tell.refresh()
        val music = app.music
        val next = if (music.quiz) emptyList() else music.queue.drop(music.index + 1)
        none.isVisible = next.isEmpty()
        none.text = if (music.song != null || music.choosing) "The DJ is choosing…" else "Nothing is playing."
        list.show(next.mapIndexed { i, s ->
            val at = music.index + 1 + i
            Line(s, "Remove from the queue" to { music.removeAt(at) }, music.whys[s.id]?.let { "${s.artist} · $it" }) { music.jump(at) }
        })
    }
}

// -- songs they love
/** Searching for songs they love, without waiting until the DJ finds them. A click on a song is its heart. */
class LovedSongs(private val app: App, next: Component? = null) : Column(10) {
    private val worker = Worker(app)
    private var found = listOf<Song>()
    private var added = listOf<Song>()
    private val wait = busy("Searching…").apply { isVisible = false }
    private val mine = JPanel(Wrap()).apply { isOpaque = false }
    private var shown = listOf<Song>()
    private val list = SongList(app)
    val field = searchField("Type a song", typed = { words ->
        if (words.length < 2) { worker.stop(); wait.isVisible = false; found = emptyList(); refresh() }
        else {
            wait.isVisible = true
            // (after they stop typing)
            worker.run({ app.source.search(words) }, { wait.isVisible = false }, 700) { wait.isVisible = false; found = it.filter(Song::pickable).take(8); refresh() }
        }
    }) { }

    init { add(note("Which songs do you love? The DJ looks for more like them.")); add(field); add(mine); next?.let(::add); add(wait); add(list); refresh() }

    fun stop() = worker.stop()
    fun refresh() {
        val now = added.filter { app.library.isLiked(it.id) }
        if (now != shown) {
            shown = now
            mine.removeAll()
            for (s in now) mine.add(button(s.title, icon = Icons.close.icon(14)) { app.like(s) }.apply { name = "Remove ${s.title}"; putClientProperty("html.disable", true) })
        }
        mine.isVisible = now.isNotEmpty()
        list.show(found.map { s -> Line(s) { if (!app.library.isLiked(s.id)) added = (added + s).distinctBy { it.id }; app.like(s) } })
        revalidate()
        repaint()
    }
}

class LovedScreen(app: App) : Screen(10) {
    private val songs = LovedSongs(app)
    init { page.add(label("Songs you love", "h1")); page.add(songs) }
    override fun refresh() = songs.refresh()
    override fun left() = songs.stop()
    override fun shown() { SwingUtilities.invokeLater { songs.field.requestFocusInWindow() } }
}

// -- Find my taste
/** First the creators, the songs and the kinds of music they like, and what they never want to hear (all can be skipped), then songs to rate, then the DJ plays. */
class QuizScreen(private val app: App, private val window: Window) : Screen(10) {
    private val body = Column(10)
    private val worker = Worker(app)
    private var quiz: Quiz? = null
    private var song: Song? = null
    private var chosen = app.library.creators()
    private var over = false
    private var songs: LovedSongs? = null

    init {
        page.add(label("Find my taste", "h1"))
        page.add(body)
        creators()
    }

    override fun refresh() { songs?.refresh() }
    override fun left() { over = true; songs?.stop(); app.music.endQuiz(); worker.stop() }

    private fun fill(vararg parts: Component) {
        body.removeAll()
        parts.forEach(body::add)
        page.revalidate()
        page.repaint()
    }

    private fun creators() {
        val found = JPanel(Wrap()).apply { isOpaque = false }
        val mine = JPanel(Wrap()).apply { isOpaque = false }
        val like = note("You like:")
        val wait = busy("Searching…").apply { isVisible = false }
        lateinit var field: JTextField
        val next = button("Next", true) { liked(chosen) }
        fun draw(names: List<String>) {
            found.removeAll()
            for (n in names) if (n !in chosen) found.add(button(n, icon = Icons.add.icon(14)) { chosen = (chosen + n).distinct(); field.text = "" })
            mine.removeAll()
            for (n in chosen) mine.add(button(n, icon = Icons.close.icon(14)) { chosen = chosen - n; draw(names) }.apply { name = "Remove $n" })
            like.isVisible = chosen.isNotEmpty()
            next.isVisible = chosen.isNotEmpty()
            page.revalidate()
            page.repaint()
        }
        var suggestions = listOf<String>()
        field = searchField("Type a name", typed = { words ->
            if (words.length < 2) { worker.stop(); wait.isVisible = false; suggestions = emptyList(); draw(suggestions) }
            else {
                wait.isVisible = true
                // (after they stop typing)
                worker.run({ app.source.creators(words) }, { wait.isVisible = false }, 500) { wait.isVisible = false; suggestions = it; draw(it) }
            }
        }) { words -> if (words.isNotEmpty()) { chosen = (chosen + (suggestions.firstOrNull() ?: words)).distinct(); field.text = "" } }
        fill(note("Which artists or creators do you like?"), field, wait, found, like, mine, row(next, button("Skip this question") { liked(emptyList()) }))
        draw(suggestions)
        SwingUtilities.invokeLater { field.requestFocusInWindow() }
    }

    private fun liked(creators: List<String>) {
        worker.stop()
        app.library.chooseCreators(creators)
        val loved = LovedSongs(app, row(button("Next", true) { songs?.stop(); songs = null; liked() }))
        songs = loved
        fill(loved)
        SwingUtilities.invokeLater { loved.field.requestFocusInWindow() }
    }
    private fun liked() {
        kinds("What kinds of music do you like?", app.library.kinds()) { app.library.chooseKinds(it); hated() }
    }
    private fun hated() = kinds("What do you never want to hear?", app.library.never().map(Genres::typed), keep = true) { app.library.chooseNever(it); begin() }

    private fun kinds(question: String, now: List<String>, /** Skipping changes nothing. */ keep: Boolean = false, done: (List<String>) -> Unit) {
        var picked = now
        val all = JPanel(Wrap()).apply { isOpaque = false }
        lateinit var field: JTextField
        fun add(words: String) { if (words.isNotBlank()) picked = (picked + Genres.typed(words)).distinct() }
        // (what's still in the field counts too)
        val next = button("Next", true) { add(field.text); done(picked) }
        fun draw() {
            all.removeAll()
            for (n in picked) if (Genres[n] == null) all.add(button(n, icon = Icons.close.icon(14)) { picked = picked - n; draw() }.apply { name = "Remove $n" })
            for (g in Genres.ALL.sortedBy { it.label }) all.add(button(g.title, g.name in picked) { picked = if (g.name in picked) picked - g.name else picked + g.name; draw() })
            next.isVisible = picked.isNotEmpty() || field.text.isNotBlank()
            page.revalidate()
            page.repaint()
        }
        field = searchField("Type something else", typed = { next.isVisible = picked.isNotEmpty() || it.isNotBlank() }) { words -> add(words); field.text = ""; draw() }
        fill(note(question), all, field, row(next, button("Skip this question") { done(if (keep && picked.isNotEmpty()) now else emptyList()) }))
        draw()
    }

    private fun begin() {
        val q = Quiz(app.library, app.source, app.ear)
        quiz = q
        ask(q)
    }

    private fun progress(q: Quiz) = Column(6).apply {
        if (!q.enough) add(JProgressBar(0, Quiz.ENOUGH).apply { value = q.rated; preferredSize = Dimension(100, 6) })
        add(note(q.progress))
    }
    private fun early(q: Quiz) = button("Start the DJ now", true) { app.music.startDj(); window.show(UpNext(app)) }.apply { isVisible = q.enough }

    private fun ask(q: Quiz) {
        song = null
        fill(progress(q), busy("Looking for the next song…"), row(early(q)))
        worker.run(q::next, { if (!over) fill(progress(q), note("No song arrived."), row(button("Try again", true) { ask(q) }, early(q))) }) { s ->
            if (over) return@run
            song = s
            app.music.preview(s)
            fun rate(rating: Int?) {
                if (song != s) return
                song = null
                // (on the app's own scope: leaving the screen doesn't lose the answer)
                app.scope.launch(Dispatchers.IO) {
                    q.rate(s, rating)
                    app.scope.launch { if (!over) { ask(q) } }
                    if (rating != null) try { q.hear(s) } catch (e: Exception) { App.log("Couldn't listen to ${s.id}", e) }
                }
            }
            val numbers = JPanel(java.awt.GridLayout(1, 10, 8, 0)).apply {
                isOpaque = false
                for (n in 1..10) add(button("$n") { rate(n) }.apply { putClientProperty("FlatLaf.style", "margin: 8,2,8,2") })
            }
            fill(progress(q),
                JPanel(BorderLayout(18, 0)).apply {
                    isOpaque = false
                    add(Cover(160).apply { this.song = s }, BorderLayout.WEST)
                    add(Column(4, Insets(30, 0, 0, 0)).apply { add(label(s.title, "h2")); add(label(s.artist, colour = Theme.muted)) }, BorderLayout.CENTER)
                },
                note("How much do you like it?", Theme.text), numbers, row(button("I can't say") { rate(null) }, early(q)))
        }
    }
}
