package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pruned / archive state machine.
 *
 * A pruned node that keeps blocks from height 64 to a tip of 100 plans the
 * frames that cover 64..100, counts a frame only after it is verified, retries a
 * frame that failed, and switches the mode only when the last one is in. The
 * node serves throughout; the service flag changes at the end.
 */
class ModeTransitionManagerTest {

    @Test
    fun `pruned to archive plans 16 block frames and flips only at the end`() {
        val manager = ModeTransitionManager()
        assertEquals(StorageMode.PRUNED, manager.mode)
        assertEquals("NODE_NETWORK_LIMITED", manager.serviceFlag)

        val jobs = manager.beginArchiveBackfill(fromHeight = 64, tip = 100)
        assertEquals(3, jobs.size)
        assertEquals(64L, jobs[0].firstHeight)
        assertEquals(79L, jobs[0].lastHeight)
        assertEquals(96L, jobs[2].firstHeight)
        assertEquals(100L, jobs[2].lastHeight)
        assertEquals(TransitionPhase.BACKFILLING, manager.phase)
        assertTrue(manager.nodeServing)

        manager.onFrameCompleted(jobs[0])
        assertEquals(33, manager.progressPercent)
        assertEquals(StorageMode.PRUNED, manager.mode)

        manager.onFrameCompleted(jobs[1])
        assertEquals(StorageMode.PRUNED, manager.mode)
        manager.onFrameCompleted(jobs[2])
        assertEquals(StorageMode.REENCODED_ARCHIVE, manager.mode)
        assertEquals(TransitionPhase.IDLE, manager.phase)
        assertEquals(100, manager.progressPercent)
        assertEquals("NODE_NETWORK", manager.serviceFlag)
        assertTrue(manager.nodeServing)
    }

    @Test
    fun `a failed frame is retried and does not advance the count`() {
        val manager = ModeTransitionManager()
        val jobs = manager.beginArchiveBackfill(0, 31)
        assertEquals(2, jobs.size)
        manager.nextJob()
        manager.onFrameFailed(jobs[0], "hash mismatch")
        assertEquals(0, manager.progressPercent)
        assertEquals(1, manager.failureCount)
        assertEquals("hash mismatch", manager.lastError)

        val retry = manager.nextJob()
        assertEquals(jobs[0], retry)
        manager.onFrameCompleted(retry!!)
        assertEquals(50, manager.progressPercent)
        assertEquals(StorageMode.PRUNED, manager.mode)

        manager.onFrameCompleted(jobs[1])
        assertEquals(StorageMode.REENCODED_ARCHIVE, manager.mode)
    }

    @Test
    fun `pause stops handing out frames until it is resumed`() {
        val manager = ModeTransitionManager()
        manager.beginArchiveBackfill(0, 15)
        manager.pause()
        assertNull(manager.nextJob())
        manager.resume()
        assertEquals(0L, manager.nextJob()!!.firstHeight)
    }

    @Test
    fun `cancelling a backfill leaves the node pruned with no frames counted`() {
        val manager = ModeTransitionManager()
        manager.beginArchiveBackfill(0, 47)
        manager.nextJob()
        manager.cancelBackfill()
        assertEquals(TransitionPhase.IDLE, manager.phase)
        assertEquals(StorageMode.PRUNED, manager.mode)
        assertNull(manager.nextJob())
    }

    @Test
    fun `archive to pruned sweeps only the frames below the prune window`() {
        val manager = ModeTransitionManager(pruneWindowBlocks = 288)
        manager.beginArchiveBackfill(0, 15)
        manager.nextJob()?.let { manager.onFrameCompleted(it) }
        assertEquals(StorageMode.REENCODED_ARCHIVE, manager.mode)

        val frames = listOf(0L..15L, 16L..31L, 288L..303L, 304L..319L)
        val doomed = manager.beginPrune(tip = 320, frames = frames)
        assertEquals(listOf(0L..15L, 16L..31L), doomed)
        assertEquals(TransitionPhase.SWEEPING, manager.phase)
        assertEquals("NODE_NETWORK_LIMITED", manager.serviceFlag)
        manager.onPruneCompleted()
        assertEquals(StorageMode.PRUNED, manager.mode)
        assertEquals(TransitionPhase.IDLE, manager.phase)
    }

    @Test
    fun `a prune that would delete nothing flips at once`() {
        val manager = ModeTransitionManager(pruneWindowBlocks = 288)
        manager.beginArchiveBackfill(0, 15)
        manager.nextJob()?.let { manager.onFrameCompleted(it) }
        val doomed = manager.beginPrune(tip = 20, frames = listOf(0L..15L))
        assertTrue(doomed.isEmpty())
        assertEquals(StorageMode.PRUNED, manager.mode)
    }

    @Test
    fun `illegal transitions are refused`() {
        val manager = ModeTransitionManager()
        var refused = false
        try {
            manager.onFrameCompleted(FrameJob(0, 15))
        } catch (error: IllegalStateException) {
            refused = true
        }
        assertTrue(refused)
        manager.beginArchiveBackfill(0, 15)
        refused = false
        try {
            manager.beginArchiveBackfill(16, 31)
        } catch (error: IllegalStateException) {
            refused = true
        }
        assertTrue(refused)
    }

    @Test
    fun `an archive needs no backfill`() {
        val manager = ModeTransitionManager()
        manager.beginArchiveBackfill(0, 15)
        manager.nextJob()?.let { manager.onFrameCompleted(it) }
        assertEquals(StorageMode.REENCODED_ARCHIVE, manager.mode)
        assertTrue(manager.beginArchiveBackfill(0, 15).isEmpty())
        assertFalse(manager.phase == TransitionPhase.BACKFILLING)
    }

    @Test
    fun `duplicate frame completion is ignored and does not flip mode early`() {
        val manager = ModeTransitionManager()
        val jobs = manager.beginArchiveBackfill(0, 31)
        assertEquals(2, jobs.size)

        manager.onFrameCompleted(jobs[0])
        manager.onFrameCompleted(jobs[0])
        assertEquals(1, manager.completedFrameCount)
        assertEquals(50, manager.progressPercent)
        assertEquals(StorageMode.PRUNED, manager.mode)
        assertEquals(TransitionPhase.BACKFILLING, manager.phase)

        var unknownRejected = false
        try {
            manager.onFrameCompleted(FrameJob(999, 1014))
        } catch (error: IllegalArgumentException) {
            unknownRejected = true
        }
        assertTrue(unknownRejected)

        manager.onFrameCompleted(jobs[1])
        assertEquals(2, manager.completedFrameCount)
        assertEquals(100, manager.progressPercent)
        assertEquals(StorageMode.REENCODED_ARCHIVE, manager.mode)
        assertEquals(TransitionPhase.IDLE, manager.phase)
    }
}
