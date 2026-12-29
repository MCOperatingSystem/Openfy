// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.io.File

/** Where things belong on this computer. */
object Computer {
    enum class Kind { LINUX, WINDOWS, MAC }
    val kind = System.getProperty("os.name").lowercase().let { if ("windows" in it) Kind.WINDOWS else if ("mac" in it) Kind.MAC else Kind.LINUX }
    private val home = File(System.getProperty("user.home"))
    private fun folder(variable: String, usual: String) = System.getenv(variable)?.takeIf { it.isNotBlank() }?.let(::File) ?: File(home, usual)

    /** What this computer is called, for the phone to show. */
    val name: String by lazy {
        fun ask(vararg command: String) = ProcessBuilder(*command).start().inputStream.bufferedReader().use { it.readText() }
        try {
            when (kind) {
                Kind.LINUX -> File("/etc/hostname").takeIf { it.exists() }?.readText() ?: ask("hostname")
                Kind.WINDOWS -> System.getenv("COMPUTERNAME") ?: ask("hostname")
                Kind.MAC -> ask("scutil", "--get", "ComputerName")
            }.trim().ifEmpty { "your computer" }
        } catch (e: Exception) { "your computer" }
    }

    /** The library and the settings. */
    val data: File = when (kind) {
        Kind.LINUX -> File(folder("XDG_DATA_HOME", ".local/share"), "openfy")
        Kind.WINDOWS -> File(folder("LOCALAPPDATA", "AppData/Local"), "MC OS/data/openfy")
        Kind.MAC -> File(home, "Library/Application Support/Openfy")
    }
    /** Songs that were played (they can be deleted any time). */
    val cache: File = when (kind) {
        Kind.LINUX -> File(folder("XDG_CACHE_HOME", ".cache"), "openfy")
        Kind.WINDOWS -> File(folder("LOCALAPPDATA", "AppData/Local"), "MC OS/cache/openfy")
        Kind.MAC -> File(home, "Library/Caches/Openfy")
    }
    /** The person's own Music folder (it can have another name or place). */
    val music: File by lazy {
        val found = try {
            when (kind) {
                Kind.LINUX -> File(folder("XDG_CONFIG_HOME", ".config"), "user-dirs.dirs").takeIf { it.exists() }?.readLines()
                    ?.firstOrNull { it.startsWith("XDG_MUSIC_DIR=") }?.substringAfter('=')?.trim('"')?.replace("\$HOME", home.path)
                Kind.WINDOWS -> ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders", "/v", "My Music").start()
                    .inputStream.readAllBytes().decodeToString(java.nio.charset.Charset.defaultCharset()).substringAfter("REG_SZ", "").trim().lines().first()
                Kind.MAC -> null
            }
        } catch (e: Exception) { null }
        // (XDG_MUSIC_DIR is the home folder itself when there is no Music folder)
        found?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it != home } ?: File(home, "Music")
    }

    private fun ByteArray.decodeToString(set: java.nio.charset.Charset) = String(this, set)
}
