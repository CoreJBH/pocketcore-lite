package com.corejbh.pocketcorelite.bitcoind

import kotlin.concurrent.thread

/**
 * Lets Bitcoin Core work for a part of every quarter of a second only.
 *
 * Core has no setting for that, and the one thing an app can ask of it, switching the
 * network off, drops its peers. So it is halted for the rest of it with SIGSTOP and
 * goes on with SIGCONT. To its peers, and to the app that asks
 * it something, that is an answer that takes a moment longer. It keeps what it was doing, and nothing in its files can be left half done that
 * would not also be after an ordinary pause of the scheduler.
 *
 * A Core that is halted must never be left alone: every way out of [run] ends with SIGCONT,
 * and so does everything that ends Core ([BitcoindNode.resume]).
 */
class CorePace(
    /** Process id of a Core that is up, or null. Nothing else is ever halted. */
    private val core: () -> Int?,
    /** The share of the time it may run. */
    private val share: () -> Double,
    private val halt: (Int) -> Boolean,
    private val resume: (Int) -> Unit,
    private val sleep: (Long) -> Unit = Thread::sleep
) {
    /** The thread that is meant to work. An older one that still sleeps sees that it is not meant. */
    @Volatile
    private var current: Any? = null
    private val halting = Any()

    @Synchronized
    fun start() {
        if (current != null) return
        val mine = Any()
        current = mine
        thread(name = "core-pace", isDaemon = true) { while (current === mine) turn() }
    }

    /** When this returns, Core runs and stays running. */
    @Synchronized
    fun stop() {
        current = null
        // A halt that is under way ends within a second.
        synchronized(halting) {}
    }

    /** As [start], without the thread. */
    internal fun hold() {
        current = Any()
    }

    internal fun turn() {
        val rest = ((1 - share().coerceIn(LEAST, 1.0)) * PERIOD_MS).toLong()
        val pid = if (rest < SHORTEST_MS) null else core()
        if (pid == null) return sleep(PERIOD_MS)
        synchronized(halting) {
            if (current != null && halt(pid)) try {
                sleep(rest)
            } finally {
                resume(pid)
            }
        }
        sleep(PERIOD_MS - rest)
    }

    private companion object {
        const val PERIOD_MS = 250L
        /** Also while everything else rests: Core has to answer, and its peers would leave. */
        const val LEAST = 0.05
        const val SHORTEST_MS = 5L
    }
}
