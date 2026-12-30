// SPDX-License-Identifier: GPL-3.0-or-later
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Uses the real, installed app like a person, with the pretend YouTube: added to it with
 * JAVA_TOOL_OPTIONS (see tests/desktop.py), so nothing of this is in the app itself.
 */
public class Tour {
    static File out;
    static long started = System.currentTimeMillis();

    public static void premain(String args) {
        String[] parts = args.split("\\|");
        out = new File(parts[0]);
        Thread t = new Thread(() -> {
            String result;
            try {
                if (parts[1].equals("first")) first(); else again();
                result = "ok";
            } catch (Throwable e) {
                java.io.StringWriter w = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(w));
                result = w.toString();
                try { picture("failed-" + parts[1]); } catch (Throwable e2) { result += e2; }
            }
            say(result);
            try { Files.writeString(new File(out, parts[1] + ".txt").toPath(), result); } catch (Exception e) { e.printStackTrace(); }
            // (closed like a person does it)
            SwingUtilities.invokeLater(() -> { for (Window w : Window.getWindows()) if (w instanceof javax.swing.JFrame) w.dispatchEvent(new java.awt.event.WindowEvent(w, java.awt.event.WindowEvent.WINDOW_CLOSING)); });
            sleep(15000);
            Runtime.getRuntime().halt(3);
        }, "tour");
        t.setDaemon(true);
        t.start();
    }

    static void first() throws Exception {
        until("the window", 90, () -> has("Start the DJ"));
        sleep(500);
        picture("1-home");

        press("Search", 10);
        type("Songs or artists", "Reggae song 1");
        until("songs", 30, () -> rows().size() >= 5);
        sleep(1500);
        picture("2-search");
        press("Play Reggae song 1", 10);
        until("music", 60, () -> has("Pause") && position() > 20);
        until("the DJ's songs", 120, () -> enabled("Skip"));
        press("Like", 10);
        until("the heart", 10, () -> has("Unlike"));
        // rated while it plays, and again from the list
        press("Rate from 1 to 10", 10);
        press("9", 10);
        until("the rating", 10, () -> has("Your rating: 9 of 10"));
        press("More for Reggae song 1", 10);
        press("Your rating: 9 of 10\u2026", 10);
        until("the numbers", 10, () -> has("8"));
        sleep(300);
        picture("2-rate-again");
        press("8", 10);
        until("the new rating", 10, () -> has("Your rating: 8 of 10"));
        press("Up next", 10);
        until("the DJ's next song, and only that one", 120, () -> rows().size() == 1);
        sleep(1500);
        picture("3-up-next");

        // jumping, pausing
        JSlider place = (JSlider) find("Position");
        ui(() -> { mouse(place, MouseEvent.MOUSE_PRESSED, place.getWidth() / 2); mouse(place, MouseEvent.MOUSE_RELEASED, place.getWidth() / 2); return null; });
        until("the middle of the song", 30, () -> position() > 480 && position() < 600 && has("Pause"));
        press("Pause", 10);
        sleep(600);
        int before = position();
        sleep(2500);
        check(position() <= before + 5, "it went on while paused: " + before + " " + position());
        press("Play", 10);
        until("going on", 20, () -> position() > before + 20);

        // the MP3 and a playlist
        press("Download as MP3", 10);
        until("the MP3", 90, () -> has("Saved as an MP3"));
        press("Add to playlist", 10);
        press("New playlist\u2026", 10);
        until("the question", 10, () -> has("Name"));
        ui(() -> { ((JTextField) find("Name")).setText("Road trip"); return null; });
        press("Save", 10);
        press("Road trip", 10);
        until("the song in it", 10, () -> rows().contains("Play Reggae song 1"));
        picture("4-playlist");
        press("Download playlist", 10);
        until("it's a downloaded playlist", 30, () -> shows("All songs are downloaded"));
        // a playlist of one song goes on by itself: the DJ adds songs to it
        press("Play all", 10);
        until("the DJ's songs in it", 120, () -> rows().size() >= 2 && shows("Added by the DJ"));
        String wrong = ((JLabel) texts(rowsOf().get(1)).get(0)).getText();
        press("Skip", 60);
        until("the DJ's song", 60, () -> playing().equals(wrong) && has("Pause"));
        press("Skip", 60);
        until("the skipped song gone from it", 60, () -> !rows().contains("Play " + wrong) && rows().contains("Play Reggae song 1") && rows().size() >= 2);
        sleep(1000);
        picture("4-never-ending");
        press("Search", 10);
        press("Play Reggae song 1", 10);
        until("the song again", 60, () -> playing().equals("Reggae song 1") && has("Pause") && position() > 10);
        press("Downloads", 10);
        // (the playlist was left, so what the DJ added to it stays and is downloaded)
        until("the playlist's MP3s", 90, () -> rows().contains("Play Reggae song 1") && rows().size() >= 2);
        press("Road trip", 10);
        until("all of it", 60, () -> shows("All songs are downloaded"));
        picture("4-downloaded");
        int saved = rows().size();
        String out = ((JLabel) texts(rowsOf().get(1)).get(0)).getText();
        press("More for " + out, 10);
        press("Remove from this playlist", 10);
        press("Downloads", 10);
        until("the MP3 of a song taken out is deleted", 30, () -> rows().size() == saved - 1 && !rows().contains("Play " + out));
        press("Road trip", 10);
        press("Download playlist", 10);
        press("Delete them", 10);
        press("Downloads", 10);
        until("only the person's own download is left", 30, () -> rows().size() == 1 && rows().contains("Play Reggae song 1"));

        // skipping: the DJ learns
        for (int i = 0; i < 3; i++) {
            String was = playing();
            press("Skip", 60);
            until("the next song", 90, () -> !playing().equals(was) && has("Pause") && position() > 10);
        }
        press("Home", 10);
        until("what it learned", 30, () -> shows("Learned from"));

        // the end of a song leads to the next one
        String was = playing();
        ui(() -> { int x = place.getWidth() - 14; mouse(place, MouseEvent.MOUSE_PRESSED, x); mouse(place, MouseEvent.MOUSE_RELEASED, x); return null; });
        until("the song after the end", 60, () -> !playing().equals(was) && has("Pause"));

        // find my taste
        press("Find my taste", 10);
        type("Type a name", "Jazz");
        press("Jazz artist 1", 30);
        press("Next", 10);
        until("the songs they love", 10, () -> shows("Which songs do you love"));
        type("Type a song", "Trance song 7");
        press("Play Trance song 7", 30);
        until("the song they love", 10, () -> has("Remove Trance song 7"));
        picture("5-songs");
        press("Next", 10);
        press("Film music", 10);
        press("Game music", 10);
        type("Type something else", "Sea shanties");
        picture("5-kinds");
        press("Next", 10);
        until("what they hate", 10, () -> shows("never want to hear"));
        press("Hip hop, rap", 10);
        picture("5-never");
        press("Next", 10);
        for (int i = 0; i < 12; i++) {
            until("a song to rate", 60, () -> has("7"));
            check(!shows("Hip hop song"), "It asks about rap");
            if (i == 0) { until("its sound", 30, () -> has("Pause") && position() > 300); sleep(1000); picture("5-rate"); }
            press(i == 2 ? "I can't say" : shows("Jazz") ? "10" : "3", 10);
            sleep(400);
        }
        picture("5-rate-more");
        press("Start the DJ now", 60);
        until("the DJ's music", 120, () -> has("Pause") && position() > 10 && rows().size() == 1);

        // telling the DJ what to play
        String tell = "Tell the DJ: more jazz, never rap, happy songs";
        type(tell, "more reggae, less jazz");
        until("the wishes", 10, () -> has("Forget more reggae") && has("Forget less jazz"));
        until("a song they wished for", 120, () -> rows().size() == 1 && rows().get(0).contains("Reggae") && shows("You wished: more reggae"));
        check(has("Forget never hip hop"), "It forgot what they hate");
        type(tell, "play reggae song 7");
        until("the song they asked for", 60, () -> rows().size() == 1 && rows().get(0).contains("Reggae song 7") && shows("You asked for Reggae song 7"));
        press("Forget more Reggae song 7", 10);
        type(tell, "more reggae");
        until("the wish again", 10, () -> has("Forget more reggae"));
        type(tell, "I hate country");
        until("it stays", 10, () -> has("Forget never country") && rows().stream().noneMatch(r -> r.contains("Country")));
        type(tell, "something, please");
        until("what it can do", 10, () -> shows("Tell the DJ what you want"));
        type(tell, "no more reggae");
        until("the other wish", 10, () -> has("Forget less reggae") && !has("Forget more reggae"));
        until("another song", 120, () -> rows().size() == 1 && !rows().get(0).contains("Reggae"));
        sleep(1000);
        picture("6-wishes");
        press("Forget less jazz", 10);
        press("Forget never country", 10);
        until("country may play again", 10, () -> !has("Forget never country"));
        until("one wish", 10, () -> !has("Forget less jazz") && has("Forget less reggae"));
        // each song makes them count less, until they're forgotten
        for (int i = 0; i < 2; i++) {
            String was2 = playing();
            press("Skip", 90);
            until("the next song", 90, () -> !playing().equals(was2) && has("Pause") && position() > 10);
        }
        press("Home", 10);
        until("the wish at home too", 10, () -> has("Forget less reggae"));
        press("Make a playlist of 25 songs", 30);
        until("the playlist", 200, () -> has("Play all") && rows().size() >= 20 && has("Made for you"));
        sleep(1500);
        picture("6-made-for-you");
        // the wheel goes down to the last song, and it stays there whatever happens meanwhile
        JScrollBar bar = ui(() -> ((JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, rowsOf().get(0))).getVerticalScrollBar());
        wheel(bar, 200);
        int bottom = ui(() -> bar.getMaximum() - bar.getVisibleAmount());
        say("scrolled to " + ui(bar::getValue) + " of " + bottom);
        check(bottom > 300 && ui(bar::getValue) == bottom, "The wheel doesn't scroll to the end");
        press("Download playlist", 10);
        for (int i = 0; i < 20; i++) { sleep(200); int at = ui(bar::getValue); check(at == bottom, "It jumped to " + at + " while downloading"); }
        wheel(bar, 200);
        check(ui(() -> { Component last = rowsOf().get(rowsOf().size() - 1); return ((javax.swing.JComponent) last).getVisibleRect().height == last.getHeight(); }), "The last song can't be seen");
        picture("6-scrolled");
        press("Download playlist", 10);
        press("Delete them", 10);
        until("no download any more", 30, () -> !shows("songs downloaded"));
        long jazz = rows().stream().filter(r -> r.contains("Jazz")).count();
        say(jazz + " of " + rows().size() + " are jazz");
        press("Home", 10);
        sleep(1500);
        picture("7-home");

        // another mood: a DJ of its own, that knows nothing
        press("Create a new mood", 10);
        until("the question", 10, () -> has("Name"));
        ui(() -> { ((JTextField) find("Name")).setText("Party"); return null; });
        press("Save", 10);
        until("the new DJ", 10, () -> shows("Your DJ for Party") && shows("knows nothing about you yet"));
        String old = playing();
        sleep(1000);
        picture("7-moods");
        press("Skip", 90);
        until("the new DJ's song", 60, () -> !playing().equals(old) && has("Pause") && position() > 10);
        check(shows("knows nothing about you yet"), "a skip of the old mood's song counted for the new one");
        press("Skip", 90);
        until("it learns", 30, () -> shows("Learned from 1 song"));
        press("Mood Main", 10);
        until("the first DJ still knows everything", 10, () -> shows("Your DJ for Main") && shows("Learned from") && !shows("Learned from 1 song"));

        // a phone (Openfy's own code for phones, with a library of its own)
        File folder = Files.createTempDirectory("phone").toFile();
        org.mcos.openfy.Library theirs = new org.mcos.openfy.Library(new File(folder, "library.json"), System::currentTimeMillis);
        org.mcos.openfy.Song song = new org.mcos.openfy.Song("fromphone01", "Phone song", "Phone artist", 100, "", null);
        theirs.newPlaylist("From the phone", List.of(song), false);
        org.mcos.openfy.SyncPhone phone = new org.mcos.openfy.SyncPhone(theirs, new File(folder, "sync.json"), "Test phone", 47823);
        press("Sync with phone", 10);
        until("looking for it", 10, () -> shows("Looking for your phone"));
        sleep(500);
        picture("9-sync-looking");
        phone.startMeeting();
        until("the number", 20, () -> phone.getMeeting() instanceof org.mcos.openfy.Meeting.Compare && has("The number"));
        String number = ((org.mcos.openfy.Meeting.Compare) phone.getMeeting()).getNumber();
        check(((JLabel) find("The number")).getText().replace(" ", "").equals(number), "Another number than " + number);
        sleep(300);
        picture("9-sync-number");
        press("Yes, it's the same", 10);
        until("waiting for the phone", 10, () -> shows("Now press Yes on Test phone too"));
        phone.compared(true);
        until("both the same", 30, () -> shows("In sync") && has("From the phone") && theirs.playlists().stream().anyMatch(l -> l.getName().equals("Road trip")));
        check(theirs.moods().size() == 2 && theirs.liked().size() == 2, "Moods or hearts are missing");
        press("From the phone", 10);
        press("More for Phone song", 10);
        press("Rate from 1 to 10\u2026", 10);
        press("10", 10);
        until("the rating on the phone", 30, () -> Integer.valueOf(10).equals(theirs.rating("fromphone01", 0)));
        press("Sync with phone", 10);
        sleep(300);
        picture("9-sync");
    }

    /** Started again, without the internet: everything is still there, and the MP3 plays. */
    static void again() throws Exception {
        until("the playlists", 60, () -> has("Road trip") && has("Made for you"));
        press("Liked songs", 10);
        until("the liked song", 10, () -> rows().contains("Play Reggae song 1"));
        press("Downloads", 10);
        press("Play all", 10);
        until("the MP3", 30, () -> has("Pause") && position() > 30);
        picture("8-offline");
        press("Road trip", 10);
        press("More for Reggae song 1", 10);
        press("Delete the MP3", 10);
        press("Downloads", 10);
        until("no downloads", 10, () -> rows().isEmpty());
    }

    // -- finding things
    static <T> T ui(Callable<T> what) throws Exception {
        FutureTask<T> task = new FutureTask<>(what);
        SwingUtilities.invokeLater(task);
        return task.get();
    }
    static void walk(Component c, List<Component> all) {
        if (!c.isShowing()) return;
        all.add(c);
        if (c instanceof Container) for (Component d : ((Container) c).getComponents()) walk(d, all);
    }
    /** What's on the screen, the newest window first. */
    static List<Component> all() {
        List<Component> all = new ArrayList<>();
        Window[] windows = Window.getWindows();
        for (int i = windows.length - 1; i >= 0; i--) walk(windows[i], all);
        return all;
    }
    static Component find(String name) {
        for (Component c : all()) if (name.equals(c.getName()) || c instanceof AbstractButton && name.equals(((AbstractButton) c).getText())) return c;
        return null;
    }
    static boolean has(String name) { return find(name) != null; }
    static boolean enabled(String name) { Component c = find(name); return c != null && c.isEnabled(); }
    static boolean shows(String text) {
        for (Component c : all()) {
            String t = c instanceof JLabel ? ((JLabel) c).getText() : c instanceof JTextArea ? ((JTextArea) c).getText() : null;
            if (t != null && t.contains(text)) return true;
        }
        return false;
    }
    static List<String> rows() {
        List<String> out = new ArrayList<>();
        for (Component c : all()) if (c.getClass().getSimpleName().equals("SongRow")) out.add(c.getName());
        return out;
    }
    static List<Component> rowsOf() {
        List<Component> out = new ArrayList<>();
        for (Component c : all()) if (c.getClass().getSimpleName().equals("SongRow")) out.add(c);
        return out;
    }
    static void wheel(JScrollBar bar, int times) throws Exception {
        for (int i = 0; i < times; i++) ui(() -> {
            Component pane = bar.getParent();
            Window w = SwingUtilities.getWindowAncestor(pane);
            Point at = SwingUtilities.convertPoint(pane, pane.getWidth() / 2, pane.getHeight() / 2, w);
            w.dispatchEvent(new MouseWheelEvent(w, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, at.x, at.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1));
            return null;
        });
    }
    static List<Component> texts(Component in) {
        List<Component> out = new ArrayList<>();
        walk(in, out);
        out.removeIf(c -> !(c instanceof JLabel));
        return out;
    }
    static Component bar() { for (Component c : all()) if (c.getClass().getSimpleName().equals("PlayerBar")) return c; return null; }
    static String playing() {
        List<Component> parts = new ArrayList<>();
        walk(bar(), parts);
        for (Component c : parts) if (c instanceof JLabel) return ((JLabel) c).getText();
        return "";
    }
    /** 0 to 1000. */
    static int position() { return ((JSlider) find("Position")).getValue(); }

    static void until(String what, int seconds, Callable<Boolean> there) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (!ui(there)) {
            if (System.currentTimeMillis() > end) throw new Exception("Waited " + seconds + " seconds for " + what);
            sleep(50);
        }
        say(what);
    }
    static void press(String name, int seconds) throws Exception {
        until("[" + name + "]", seconds, () -> enabled(name));
        // (not waited for: a dialog only comes back when it's closed)
        SwingUtilities.invokeLater(() -> {
            Component c = find(name);
            if (c instanceof AbstractButton) ((AbstractButton) c).doClick(20);
            else { mouse(c, MouseEvent.MOUSE_PRESSED, 20); mouse(c, MouseEvent.MOUSE_RELEASED, 20); }
        });
        sleep(200);
    }
    static void mouse(Component c, int what, int x) {
        c.dispatchEvent(new MouseEvent(c, what, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK, x, c.getHeight() / 2, 1, false, MouseEvent.BUTTON1));
    }
    static void type(String field, String words) throws Exception {
        until("[" + field + "]", 10, () -> has(field));
        ui(() -> { JTextField f = (JTextField) find(field); f.setText(words); if (field.startsWith("Songs") || field.startsWith("Tell")) f.postActionEvent(); return null; });
    }
    static void check(boolean right, String otherwise) throws Exception { if (!right) throw new Exception(otherwise); }
    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { } }
    static void say(String what) { System.out.println(String.format("%6.1f ", (System.currentTimeMillis() - started) / 1000.0) + what); }

    static void picture(String name) throws Exception {
        BufferedImage image = ui(() -> {
            Window main = null;
            for (Window w : Window.getWindows()) if (w.isShowing() && w instanceof javax.swing.JFrame) main = w;
            BufferedImage i = new BufferedImage(main.getWidth() * 2, main.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = i.createGraphics();
            g.scale(2, 2);
            main.printAll(g);
            for (Window w : Window.getWindows()) if (w.isShowing() && (w instanceof java.awt.Dialog || w.getClass().getName().contains("HeavyWeight"))) { g.translate(w.getX() - main.getX(), w.getY() - main.getY()); w.printAll(g); }
            g.dispose();
            return i;
        });
        ImageIO.write(image, "png", new File(out, name + ".png"));
    }
}
