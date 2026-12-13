package com.corejbh.pocketcorelite.core

/**
 * Pruned and re-encoded archive are the same node with a different past.
 *
 * Both validate every block; the difference is what stays on disk afterwards.
 * A pruned node keeps the compact chainstate and a window of recent blocks, and
 * serves `NODE_NETWORK_LIMITED`. A re-encoded archive keeps every block,
 * re-encoded, and serves `NODE_NETWORK`.
 *
 * Moving between them does not stop the node:
 *
 *  - Pruned to archive fetches only the blocks that were pruned, re-encodes them
 *    into 16-block frames, and verifies each one against its hash while the node
 *    keeps serving from the tip. The mode flips when the last frame is in; until
 *    then the node is still a limited-serving node, and the progress is honest
 *    about how much of the past is there.
 *  - Archive to pruned deletes the past frames below the prune window. That is a
 *    sweep, not a revalidation, and it finishes at once.
 *
 * A frame that fails verification is queued again rather than counted: the
 * archive does not switch modes with a hole in it. Nothing here touches disk;
 * the controller asks for a [FrameJob] and reports what happened to it.
 */
enum class StorageMode { PRUNED, REENCODED_ARCHIVE }

enum class TransitionPhase { IDLE, BACKFILLING, SWEEPING }

/** A contiguous range of heights that one frame will hold. */
data class FrameJob(val firstHeight: Long, val lastHeight: Long) {
    val blockCount: Int get() = (lastHeight - firstHeight + 1).toInt().coerceAtLeast(0)
}

class ModeTransitionManager(
    val blocksPerFrame: Int = FrameFormat.BLOCKS_PER_FRAME,
    val pruneWindowBlocks: Long = 288
) {
    init {
        require(blocksPerFrame > 0) { "frame size must be positive" }
        require(pruneWindowBlocks >= 0) { "prune window must not be negative" }
    }

    var mode: StorageMode = StorageMode.PRUNED
        private set

    var phase: TransitionPhase = TransitionPhase.IDLE
        private set

    var paused: Boolean = false
        private set

    var lastError: String? = null
        private set

    private var queue = ArrayDeque<FrameJob>()
    private var retryQueue = ArrayDeque<FrameJob>()
    private val plannedJobs = LinkedHashSet<FrameJob>()
    private val completedJobs = LinkedHashSet<FrameJob>()
    private var totalFrames = 0
    private var failedAttempts = 0

    /** How much of the missing past is archived, 0..1. */
    val progress: Double
        get() = if (totalFrames == 0) 0.0 else completedJobs.size.toDouble() / totalFrames

    val progressPercent: Int get() = (progress * 100.0).toInt()

    val plannedFrames: Int get() = totalFrames
    val completedFrameCount: Int get() = completedJobs.size
    val remainingFrames: Int get() = queue.size + retryQueue.size
    val failureCount: Int get() = failedAttempts

    /** The node keeps running through both transitions. */
    val nodeServing: Boolean get() = true

    /** What the node advertises to peers right now. */
    val serviceFlag: String
        get() = when {
            mode == StorageMode.REENCODED_ARCHIVE && phase == TransitionPhase.IDLE -> "NODE_NETWORK"
            else -> "NODE_NETWORK_LIMITED"
        }

    /**
     * Plans the backfill of everything below [tip] that the pruned node does not
     * have. [fromHeight] is the first height to fetch: the oldest block the node
     * kept, so the frames tile `fromHeight..tip` without a gap.
     */
    fun beginArchiveBackfill(fromHeight: Long, tip: Long): List<FrameJob> {
        check(phase == TransitionPhase.IDLE) { "a transition is already running" }
        if (mode == StorageMode.REENCODED_ARCHIVE) return emptyList()
        require(fromHeight >= 0) { "height must not be negative" }
        if (tip < fromHeight) return emptyList()
        val jobs = ArrayList<FrameJob>()
        var start = fromHeight
        while (start <= tip) {
            val end = minOf(start + blocksPerFrame - 1, tip)
            jobs.add(FrameJob(start, end))
            start = end + 1
        }
        queue = ArrayDeque(jobs)
        retryQueue = ArrayDeque()
        plannedJobs.clear()
        plannedJobs.addAll(jobs)
        completedJobs.clear()
        totalFrames = jobs.size
        failedAttempts = 0
        lastError = null
        phase = TransitionPhase.BACKFILLING
        return jobs
    }

    /** The next frame to fetch, or null when the plan is done or paused. */
    fun nextJob(): FrameJob? {
        if (phase != TransitionPhase.BACKFILLING || paused) return null
        if (retryQueue.isNotEmpty()) return retryQueue.removeFirst()
        if (queue.isNotEmpty()) return queue.removeFirst()
        return null
    }

    /** A frame that was re-encoded, verified and written. */
    fun onFrameCompleted(job: FrameJob) {
        check(phase == TransitionPhase.BACKFILLING) { "no backfill is running" }
        require(job in plannedJobs) { "unknown frame job: $job" }
        if (!completedJobs.add(job)) return
        lastError = null
        if (completedJobs.size >= totalFrames) {
            phase = TransitionPhase.IDLE
            mode = StorageMode.REENCODED_ARCHIVE
        }
    }

    /** A frame that failed hash verification or could not be fetched; it is retried. */
    fun onFrameFailed(job: FrameJob, reason: String) {
        check(phase == TransitionPhase.BACKFILLING) { "no backfill is running" }
        require(job in plannedJobs) { "unknown frame job: $job" }
        if (job in completedJobs) return
        failedAttempts++
        lastError = reason
        retryQueue.addLast(job)
    }

    fun pause() {
        paused = true
    }

    fun resume() {
        paused = false
    }

    /** Abandons a backfill; nothing already archived is deleted. */
    fun cancelBackfill() {
        if (phase != TransitionPhase.BACKFILLING) return
        queue.clear()
        retryQueue.clear()
        phase = TransitionPhase.IDLE
        lastError = null
    }

    /**
     * Starts the archive-to-pruned sweep and returns the frame ranges to delete:
     * every frame that ends below `tip - pruneWindowBlocks`.
     */
    fun beginPrune(tip: Long, frames: List<LongRange>): List<LongRange> {
        check(phase == TransitionPhase.IDLE) { "a transition is already running" }
        check(mode == StorageMode.REENCODED_ARCHIVE) { "only an archive can be pruned" }
        val keepFrom = (tip - pruneWindowBlocks).coerceAtLeast(0)
        val doomed = frames.filter { it.last < keepFrom }
        if (frames.isEmpty() || doomed.isEmpty()) {
            mode = StorageMode.PRUNED
            totalFrames = 0
            plannedJobs.clear()
            completedJobs.clear()
            return emptyList()
        }
        phase = TransitionPhase.SWEEPING
        return doomed
    }

    /** Called when every planned frame is gone; the node is pruned again. */
    fun onPruneCompleted() {
        check(phase == TransitionPhase.SWEEPING) { "no sweep is running" }
        phase = TransitionPhase.IDLE
        mode = StorageMode.PRUNED
        totalFrames = 0
        plannedJobs.clear()
        completedJobs.clear()
    }

    fun reset() {
        mode = StorageMode.PRUNED
        phase = TransitionPhase.IDLE
        queue = ArrayDeque()
        retryQueue = ArrayDeque()
        plannedJobs.clear()
        completedJobs.clear()
        totalFrames = 0
        failedAttempts = 0
        lastError = null
        paused = false
    }
}
