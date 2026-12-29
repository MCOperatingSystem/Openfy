// SPDX-License-Identifier: GPL-3.0-or-later
import org.mcos.openfy.Library
import org.mcos.openfy.Meeting
import org.mcos.openfy.Song
import org.mcos.openfy.SyncComputer
import java.io.File

/** A computer for the phone's test (tests/e2e.py), with a playlist of its own, that says yes to every number: java -jar computer.jar FOLDER */
fun main(args: Array<String>) {
    val folder = File(args[0])
    val library = Library(File(folder, "library.json"))
    library.newPlaylist("From the computer", listOf(Song("computer001", "Computer song", "Computer artist", 100, "")))
    // (adb forwards this port to the phone)
    val sync = SyncComputer(library, File(folder, "sync.json"), "Test computer", places = { listOf("127.0.0.1") }, every = 1000)
    sync.log = { what, e -> println("$what ${e ?: ""}") }
    sync.changed = {
        when (val now = sync.meeting) {
            is Meeting.Compare -> if (!now.said) { println("NUMBER ${now.number}"); sync.compared(true) }
            is Meeting.Done -> println("CONNECTED ${now.name}")
            else -> {}
        }
        System.out.flush()
    }
    sync.startMeeting()
    Thread.currentThread().join()
}
