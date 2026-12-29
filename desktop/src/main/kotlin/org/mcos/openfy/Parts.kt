// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import com.formdev.flatlaf.FlatClientProperties
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.LayoutManager
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.text.DefaultCaret

/** Everything below each other, as wide as there is room. */
class Stack(private val gap: Int = 0) : LayoutManager {
    override fun addLayoutComponent(name: String?, c: Component?) {}
    override fun removeLayoutComponent(c: Component?) {}
    /** Gives back the whole height. */
    private fun walk(p: Container, width: Int, place: Boolean): Int {
        val i = p.insets
        val w = maxOf(0, width - i.left - i.right)
        var y = i.top
        for (c in p.components) if (c.isVisible) {
            if (c is JTextArea || c is JPanel) c.setSize(w, maxOf(1, c.height))  // (their height depends on their width)
            val h = c.preferredSize.height
            if (place) c.setBounds(i.left, y, w, h)
            y += h + gap
        }
        return y - (if (p.components.any { it.isVisible }) gap else 0) + i.bottom
    }
    override fun preferredLayoutSize(p: Container): Dimension {
        val wide = p.components.filter { it.isVisible }.maxOfOrNull { it.minimumSize.width } ?: 0
        return Dimension(wide + p.insets.left + p.insets.right, walk(p, if (p.width > 0) p.width else 600, false))
    }
    override fun minimumLayoutSize(p: Container): Dimension = preferredLayoutSize(p)
    override fun layoutContainer(p: Container) { walk(p, p.width, true) }
}

/** Buttons that go on in the next line when there's no room. */
class Wrap(gap: Int = 8) : FlowLayout(LEFT, gap, gap) {
    override fun preferredLayoutSize(p: Container): Dimension {
        val width = if (p.width > 0) p.width else 600
        var x = hgap
        var y = vgap
        var line = 0
        for (c in p.components) if (c.isVisible) {
            val d = c.preferredSize
            if (x > hgap && x + d.width + hgap > width) { x = hgap; y += line + vgap; line = 0 }
            x += d.width + hgap
            line = maxOf(line, d.height)
        }
        return Dimension(0, if (line == 0) 0 else y + line + vgap)
    }
    override fun minimumLayoutSize(p: Container) = Dimension(0, preferredLayoutSize(p).height)
}

open class Column(gap: Int = 0, pad: Insets = Insets(0, 0, 0, 0)) : JPanel(Stack(gap)) {
    init { isOpaque = false; border = BorderFactory.createEmptyBorder(pad.top, pad.left, pad.bottom, pad.right) }
}

/** A page that scrolls up and down. */
class Page(gap: Int = 0) : Column(gap, Insets(20, 28, 28, 28)), Scrollable {
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: Rectangle?, o: Int, d: Int) = 24
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = r.height - 40
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    fun scrolling() = JScrollPane(this, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
        border = null
        isOpaque = false
        viewport.isOpaque = false
    }
}

/** A box with round corners. */
open class Box(var fill: () -> Color? = { Theme.card }, private val arc: Int = 16, layout: LayoutManager = Stack(6), pad: Int = 18) : JPanel(layout) {
    init { isOpaque = false; border = BorderFactory.createEmptyBorder(pad, pad, pad, pad) }
    override fun paintComponent(g: Graphics) {
        val d = g.create() as Graphics2D
        d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fill()?.let { d.color = it; minOf(arc, height).let { a -> d.fillRoundRect(0, 0, width, height, a, a) } }
        d.dispose()
    }
}

/** (a song called "<html>…" is only text) */
fun label(text: String = "", style: String? = null, colour: Color? = null) = JLabel().apply {
    putClientProperty("html.disable", true)
    this.text = text
    if (style != null) putClientProperty(FlatClientProperties.STYLE_CLASS, style)
    if (colour != null) foreground = colour
}
fun heading(text: String) = label(text, "h2").apply { border = BorderFactory.createEmptyBorder(14, 0, 8, 0) }

/** Text that goes on in the next line. */
fun note(text: String, colour: Color = Theme.muted) = JTextArea(text).apply {
    isEditable = false; isFocusable = false; lineWrap = true; wrapStyleWord = true; isOpaque = false
    foreground = colour
    font = javax.swing.UIManager.getFont("Label.font")
    border = BorderFactory.createEmptyBorder(4, 0, 4, 0)
    // (clicks go to what's behind it)
    highlighter = null
    // (otherwise every new text scrolls the page to it: a playlist jumped back up all the time while it was being downloaded)
    (caret as DefaultCaret).updatePolicy = DefaultCaret.NEVER_UPDATE
}

fun button(text: String, main: Boolean = false, icon: Icon? = null, what: () -> Unit) = JButton(text, icon).apply {
    name = text
    putClientProperty(FlatClientProperties.STYLE, "margin: 6,16,6,16" + if (main) "; background: #%06x; foreground: #%06x; hoverBackground: lighten(#%06x,5%%); borderWidth: 0; font: bold".format(
        Theme.accent.rgb and 0xffffff, Theme.onAccent.rgb and 0xffffff, Theme.accent.rgb and 0xffffff) else "")
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener { what() }
}

/** Something to switch on and off. [what] gets what the person wants; whoever made it sets [isSelected]. */
class Switch(text: String, what: (Boolean) -> Unit) : javax.swing.JToggleButton(text) {
    init {
        name = text
        icon = object : Icon {
            override fun getIconWidth() = 34
            override fun getIconHeight() = 18
            override fun paintIcon(c: Component, g: java.awt.Graphics, x: Int, y: Int) {
                val g2 = g.create() as java.awt.Graphics2D
                g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = if (isSelected) Theme.accent else Theme.muted
                if (isSelected) g2.fillRoundRect(x, y, 34, 18, 18, 18) else g2.drawRoundRect(x, y, 33, 17, 18, 18)
                if (isSelected) g2.color = Theme.onAccent
                g2.fillOval(if (isSelected) x + 19 else x + 4, y + 3, 12, 12)
                g2.dispose()
            }
        }
        iconTextGap = 10
        putClientProperty(FlatClientProperties.STYLE, "margin: 6,14,6,16; selectedBackground: \$Button.background; selectedForeground: \$Button.foreground")
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { val on = isSelected; isSelected = !on; what(on) }
    }
}

/** A round button with only an icon; [tip] says what it does (also to screen readers). */
class IconButton(glyph: Glyph, tip: String, private val size: Int = 20, what: () -> Unit) : JButton() {
    private var glyph: Glyph? = null
    var colour: () -> Color = { Theme.text }
    init {
        set(glyph, tip)
        putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON)
        putClientProperty(FlatClientProperties.STYLE, "arc: 999; margin: 6,6,6,6")
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { what() }
    }
    fun set(glyph: Glyph, tip: String) {
        if (this.glyph !== glyph) { this.glyph = glyph; icon = glyph.icon(size) { colour() } }
        if (toolTipText != tip) { toolTipText = tip; name = tip; getAccessibleContext().accessibleName = tip }
    }
}

fun row(vararg parts: Component, gap: Int = 8) = JPanel(FlowLayout(FlowLayout.LEFT, gap, 0)).apply {
    isOpaque = false
    // (no gap before the first one)
    border = BorderFactory.createEmptyBorder(4, -gap, 4, 0)
    parts.forEach(::add)
}

/** "Looking for…", with something moving. */
fun busy(text: String) = JPanel(FlowLayout(FlowLayout.LEFT, 12, 8)).apply {
    isOpaque = false
    add(JProgressBar().apply { isIndeterminate = true; preferredSize = Dimension(80, 4) })
    add(label(text, colour = Theme.muted))
}

fun minutes(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/** Makes something act like a button: by mouse, by keyboard and for screen readers. */
fun JComponent.pressable(says: String, hover: (Boolean) -> Unit = {}, menu: ((Component, Int, Int) -> Unit)? = null, what: () -> Unit) {
    isFocusable = true
    name = says
    getAccessibleContext().accessibleName = says
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addKeyListener(object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) { if (e.keyCode == KeyEvent.VK_ENTER || e.keyCode == KeyEvent.VK_SPACE) { e.consume(); what() } }
    })
    addFocusListener(object : FocusAdapter() {
        override fun focusGained(e: FocusEvent) {
            if (e.cause.name.startsWith("TRAVERSAL")) hover(true)
            (parent as? JComponent)?.scrollRectToVisible(bounds) }
        override fun focusLost(e: FocusEvent) = hover(false)
    })
    addMouseListener(object : MouseAdapter() {
        private fun popup(e: MouseEvent) = (e.isPopupTrigger && menu != null).also { if (it) menu!!(e.component, e.x, e.y) }
        override fun mousePressed(e: MouseEvent) { popup(e) }
        override fun mouseReleased(e: MouseEvent) { if (!popup(e) && SwingUtilities.isLeftMouseButton(e) && contains(e.point)) what() }
        override fun mouseEntered(e: MouseEvent) = hover(true)
        override fun mouseExited(e: MouseEvent) { if (!contains(e.point)) hover(false) }
    })
}

/** The covers of songs, got from the internet once. */
object Covers {
    private const val MOST = 400
    private val threads = Executors.newFixedThreadPool(4) { Thread(it, "covers").apply { isDaemon = true } }
    private val have = object : LinkedHashMap<String, BufferedImage?>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, BufferedImage?>) = size > MOST
    }
    private val asked = HashMap<String, MutableList<() -> Unit>>()

    fun read(url: URL): ByteArray {
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        try {
            if (c.responseCode != 200) throw IOException("No cover (${c.responseCode})")
            return c.inputStream.use { it.readAllBytes() }
        } finally { c.disconnect() }
    }

    /** The cover if it's there; otherwise [then] is called when it is. (on the window's thread) */
    fun get(address: String, then: () -> Unit): BufferedImage? {
        if (address in have) return have[address]
        asked[address]?.let { it += then; return null }
        asked[address] = mutableListOf(then)
        threads.execute {
            val image = try { ImageIO.read(ByteArrayInputStream(read(URI(address).toURL()))) } catch (e: Exception) { null }
            SwingUtilities.invokeLater {
                if (image != null) have[address] = image
                asked.remove(address)?.forEach { it() }
            }
        }
        return null
    }
}

class Cover(private val size: Int) : JComponent() {
    private var asked: String? = null
    private var image: BufferedImage? = null
    var song: Song? = null
        set(v) {
            field = v
            if (v?.cover == asked) return
            asked = v?.cover
            image = null
            if (v != null) load(v.cover)
            repaint()
        }
    init { preferredSize = Dimension(size, size); minimumSize = preferredSize; maximumSize = preferredSize }

    private fun load(address: String) { image = Covers.get(address) { if (asked == address) { image = Covers.get(address) {}; repaint() } } }

    override fun paintComponent(g: Graphics) {
        // (drawn as a picture first: a clip would have rough edges)
        val zoom = (g as Graphics2D).transform.scaleX.coerceIn(1.0, 4.0)
        val px = (size * zoom).toInt()
        val out = BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB)
        val d = out.createGraphics()
        d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        d.color = Theme.raised
        val round = px * (if (size > 100) 0.12 else 0.3)
        d.fill(RoundRectangle2D.Double(0.0, 0.0, px.toDouble(), px.toDouble(), round, round))
        val i = image
        if (i != null) {
            d.composite = AlphaComposite.SrcAtop
            val side = minOf(i.width, i.height)
            val x = (i.width - side) / 2
            val y = (i.height - side) / 2
            d.drawImage(i, 0, 0, px, px, x, y, x + side, y + side, null)
        } else {
            d.color = Theme.muted
            d.translate(px / 3.0, px / 3.0)
            d.scale(px / 72.0, px / 72.0)
            d.fill(Icons.musicNote.shape)
        }
        d.dispose()
        g.drawImage(out, 0, (height - size) / 2, size, size, null)
    }
}
