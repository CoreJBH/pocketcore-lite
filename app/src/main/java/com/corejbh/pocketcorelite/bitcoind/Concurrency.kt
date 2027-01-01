package com.corejbh.pocketcorelite.bitcoind

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets one [NodeController.refresh] pass run at a time.
 *
 * A refresh is asked for from three places that do not wait for each other: the
 * poll loop (every 0.9-2.2 s), [NodeController.refreshOnceNow] after a peer or
 * snapshot action, and a second action while the first one's answer is still on
 * its way. Two passes in flight read the same `startedAt` and the same state and
 * then write it back in whatever order their RPC replies arrive, so the older
 * reply can land after the newer one: the status line walks backwards, the
 * header-sync window is read twice from the same throttle slot, and a stop that
 * happened between the two is described by a reply about the daemon before it.
 * The pass that is already running is the fresher one - it is asking the same
 * node a moment later - so an overlapping request is dropped rather than
 * queued: a queued pass would only ask again what the running one is about to
 * answer.
 *
 * [run] releases the gate in a `finally`, so a pass that throws (or is
 * cancelled after the body started) cannot leave refreshes blocked for the rest
 * of the process's life.
 */
internal class RefreshGate {

    private val running = AtomicBoolean(false)

    /** True while a pass holds the gate. */
    val inFlight: Boolean get() = running.get()

    /** Runs [block] unless a pass is already running; null in that case. */
    inline fun <T> run(block: () -> T): T? {
        if (!tryBegin()) return null
        try {
            return block()
        } finally {
            end()
        }
    }

    /** Takes the gate, or reports that a pass already holds it. */
    fun tryBegin(): Boolean = running.compareAndSet(false, true)

    /** Gives the gate back. */
    fun end() {
        running.set(false)
    }
}
