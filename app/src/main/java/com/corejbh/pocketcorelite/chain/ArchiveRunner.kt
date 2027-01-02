package com.corejbh.pocketcorelite.chain

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Keeps a [ChainArchiver] working for as long as Bitcoin Core runs: one thread
 * archives, another one brings the packs to the chosen place, and a third one gets
 * what should be on the phone and is only in the place.
 *
 * When something goes wrong, the archiver is closed and opened again from what is
 * on the disk. That is the same path as after the app was killed, so there is only
 * one way back, and it is taken every time the app starts.
 */
class ArchiveRunner(
    /** One that was told to stop and may still be sending. Two must never work on the same archive. */
    private val after: ArchiveRunner?,
    private val plan: () -> ArchiverPlan,
    private val open: (ArchiverPlan) -> ChainArchiver,
    private val publish: (ArchiverState) -> Unit,
    /** What stopped the archiver, or null when it goes on. */
    private val failed: (Exception?) -> Unit,
    /** Why something that should be on the phone could not be fetched. It is tried again. */
    private val missed: (Exception) -> Unit = {},
    private val restMillis: Long = 5_000
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var wanted = true

    private val worker = thread(name = "archive-work", isDaemon = true, start = false) { run() }

    fun start() = worker.start()

    /**
     * Ends after the frame that is being written. Returns false when that took
     * longer than [seconds]; nothing is lost then either, it is only repeated.
     */
    fun stop(seconds: Long): Boolean {
        lock.withLock {
            wanted = false
            changed.signalAll()
        }
        worker.join(TimeUnit.SECONDS.toMillis(seconds))
        return !worker.isAlive
    }

    private fun keepGoing() = lock.withLock { wanted }

    /** Returns false when it was woken because the runner ends. */
    private fun rest(millis: Long): Boolean = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(millis)
        while (wanted && left > 0) left = changed.awaitNanos(left)
        wanted
    }

    private fun run() {
        after?.worker?.join()
        var failures = 0
        while (keepGoing()) {
            val before = System.nanoTime()
            try {
                open(plan()).use(::drive)
            } catch (failure: Exception) {
                if (!keepGoing()) break
                // A long time without a failure: this is a new one.
                if (System.nanoTime() - before > TimeUnit.MINUTES.toNanos(10)) failures = 0
                failures++
                failed(failure)
                rest(minOf(MOST_REST, restMillis shl minOf(failures, 10)))
            }
        }
    }

    private fun drive(archiver: ChainArchiver) {
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val sender = thread(name = "archive-send", isDaemon = true) {
            var refusals = 0
            while (running.get() && keepGoing()) {
                refusals = if (archiver.send(archiver.wantsAll)) 0 else refusals + 1
                publish(archiver.state)
                if (!rest(if (refusals == 0) restMillis else minOf(MOST_REST, restMillis shl minOf(refusals, 10)))) break
            }
        }
        // On its own, so that neither new blocks nor their way to the place wait for it.
        val reader = thread(name = "archive-catch-up", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            var failures = 0
            while (running.get() && keepGoing()) {
                val more = try {
                    archiver.catchUp { running.get() && keepGoing() }.also { failures = 0 }
                } catch (failure: Exception) {
                    missed(failure)
                    // The place is out of reach, which the sender reports, or what it holds is damaged.
                    failures++
                    false
                }
                publish(archiver.state)
                if (!more && !rest(minOf(MOST_REST, restMillis shl minOf(failures + 1, 10)))) break
            }
        }
        try {
            while (keepGoing()) {
                plan().let { archiver.change(archiver.plan.copy(limitBytes = it.limitBytes, recentBlocks = it.recentBlocks, copiedBlocks = it.copiedBlocks)) }
                val more = archiver.work(::keepGoing)
                failed(null)
                publish(archiver.state)
                if (!more) rest(restMillis)
            }
        } finally {
            running.set(false)
            // A request that is under way ends by itself. The next archiver must not send beside it.
            sender.join()
            reader.join()
        }
    }

    private companion object {
        const val MOST_REST = 300_000L
    }
}
