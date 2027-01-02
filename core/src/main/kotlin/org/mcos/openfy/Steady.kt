// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Gets an answer from somebody who sometimes doesn't give one: asks again when it failed, and asks a
 * second time at the same time when the first answer takes longer than [slow] milliseconds (whichever
 * comes first counts). At most [tries] times. What is [hopeless] isn't asked again.
 */
fun <T : Any> steadily(tries: Int = 4, slow: Long = 5000, pause: Long = 400, hopeless: (Throwable) -> Boolean = { false }, ask: () -> T): T {
    val answers = ExecutorCompletionService<T>(askers)
    val asked = ArrayList<Future<T>>()
    var open = 0
    fun once() { asked += answers.submit(ask); open++ }
    try {
        once()
        var failed = 0
        while (true) {
            val done = if (open < 2 && asked.size < tries) answers.poll(slow, TimeUnit.MILLISECONDS) else answers.take()
            if (done == null) { once(); continue }
            open--
            try {
                return done.get()
            } catch (e: ExecutionException) {
                val why = e.cause ?: e
                if (hopeless(why) || asked.size >= tries && open == 0) throw why
                if (asked.size < tries && open == 0) {
                    Thread.sleep(pause shl failed++)
                    once()
                }
            }
        }
    } finally {
        asked.forEach { it.cancel(true) }
    }
}

private val askers = Executors.newCachedThreadPool { Thread(it, "asker").apply { isDaemon = true } }

/** Any [Source], asked [steadily]. */
class Steady(private val source: Source, private val slow: Long = 6000) : Source {
    private fun <T : Any> ask(what: () -> T): T = steadily(slow = slow, hopeless = ::hopeless, ask = what)
    override fun hopeless(e: Throwable) = source.hopeless(e)
    override fun search(words: String) = ask { source.search(words) }
    override fun creators(words: String) = ask { source.creators(words) }
    override fun byCreator(name: String) = ask { source.byCreator(name) }
    override fun similar(song: Song) = ask { source.similar(song) }
    override fun genre(genre: Genre) = ask { source.genre(genre) }
    // (only a check: nobody should wait long for it)
    override fun versions(title: String) = steadily(tries = 2, slow = 2500, hopeless = ::hopeless) { source.versions(title) }
    override fun audio(id: String) = ask { source.audio(id) }
}
