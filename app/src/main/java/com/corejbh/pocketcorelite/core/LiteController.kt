package com.corejbh.pocketcorelite.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One of the blocks the prototype archive is built from. */
data class SampleBlock(
    val height: Long,
    val label: String,
    val rawBytes: Int,
    val sha256Hex: String,
    val verified: Boolean = false
)

data class VerificationRun(val checked: Int, val matched: Int, val failedHeight: Long?)

data class LiteUiState(
    val ready: Boolean = false,
    val mode: StorageMode = StorageMode.PRUNED,
    val phase: TransitionPhase = TransitionPhase.IDLE,
    val progressPercent: Int = 0,
    val plannedFrames: Int = 0,
    val completedFrames: Int = 0,
    val failureCount: Int = 0,
    val lastError: String? = null,
    val serviceFlag: String = "NODE_NETWORK_LIMITED",
    val stats: StoreStats? = null,
    val blocks: List<SampleBlock> = emptyList(),
    val verification: VerificationRun? = null,
    val busy: Boolean = false,
    val message: String? = null
) {
    val backfillRunning: Boolean get() = phase == TransitionPhase.BACKFILLING
}

/**
 * The screen's view of the engine.
 *
 * There is no node in this build, so the engine runs on a sample: four real
 * blocks (mainnet 0, 170, 100000 and one witness transaction) loaded from
 * assets, stored at sample positions 0..3. Every figure the screens show comes
 * from that archive - its bytes, its frame, its compression ratio - not from a
 * number typed into the UI. The transition is the real [ModeTransitionManager]:
 * it plans the frame, the store encodes it, and the mode only flips to
 * re-encoded after the rebuilt blocks match their SHA-256.
 */
object LiteController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LiteUiState())
    val state: StateFlow<LiteUiState> = _state.asStateFlow()

    private var attached = false
    private var store: ReencodedBlockStore? = null
    private var sampleBlocks: List<Pair<SampleBlock, ByteArray>> = emptyList()
    private val expected = HashMap<Long, ByteArray>()
    private val manager = ModeTransitionManager()

    fun attach(context: Context) {
        if (attached) return
        attached = true
        val appContext = context.applicationContext
        scope.launch { open(appContext) }
    }

    private suspend fun open(context: Context) = withContext(Dispatchers.IO) {
        val parsed = loadSample(context)
        sampleBlocks = parsed
        expected.clear()
        parsed.forEach { (block, bytes) -> expected[block.height] = Hashes.sha256(bytes) }
        val archive = try {
            ReencodedBlockStore.startOver(File(context.filesDir, "sample-archive"))
        } catch (error: Exception) {
            // A full disk, for one. The screens stay usable and say what happened.
            update(LiteUiState(lastError = "The sample archive could not be opened: ${error.message}"))
            return@withContext
        }
        store = archive
        update(
            LiteUiState(
                ready = true,
                mode = manager.mode,
                phase = manager.phase,
                serviceFlag = manager.serviceFlag,
                blocks = parsed.map { it.first },
                stats = archive.stats()
            )
        )
    }

    private fun loadSample(context: Context): List<Pair<SampleBlock, ByteArray>> {
        val entries = listOf(
            Triple("blocks/00-mainnet-0.hex", "Mainnet block 0", 0L),
            Triple("blocks/01-mainnet-170.hex", "Mainnet block 170", 1L),
            Triple("blocks/02-mainnet-100000.hex", "Mainnet block 100000", 2L),
            Triple("blocks/03-witness-sample.hex", "Witness transaction sample", 3L)
        )
        return entries.map { (asset, label, height) ->
            val hex = context.assets.open(asset).bufferedReader().use { it.readText() }.trim()
            val bytes = Hashes.fromHex(hex)
            val block = SampleBlock(
                height = height,
                label = label,
                rawBytes = bytes.size,
                sha256Hex = Hashes.hex(Hashes.sha256(bytes))
            )
            Pair(block, bytes)
        }
    }

    /** Re-encodes the sample into its frame, verifying every block on the way. */
    fun buildArchive() {
        val current = _state.value
        if (store == null || current.busy || current.mode == StorageMode.REENCODED_ARCHIVE) return
        update(current.copy(busy = true, message = null))
        scope.launch {
            val archive = store ?: return@launch
            if (sampleBlocks.isEmpty()) return@launch
            archive.reset()
            val lastHeight = sampleBlocks.last().first.height
            val jobs = manager.beginArchiveBackfill(0L, lastHeight)
            var failure: String? = null
            for (job in jobs) {
                try {
                    for (height in job.firstHeight..job.lastHeight) {
                        val entry = sampleBlocks.firstOrNull { it.first.height == height }
                            ?: throw FrameFormatException("sample block $height is missing")
                        archive.append(height, Block.parse(entry.second))
                    }
                    archive.flush()
                    for (height in job.firstHeight..job.lastHeight) {
                        val hash = expected[height] ?: continue
                        if (!archive.verify(height, hash)) {
                            throw FrameFormatException("block $height did not rebuild to its hash")
                        }
                    }
                    manager.onFrameCompleted(job)
                } catch (error: Exception) {
                    manager.onFrameFailed(job, error.message ?: "frame failed")
                    failure = error.message
                    archive.reset()
                    manager.cancelBackfill()
                    break
                }
            }
            publish(archive = archive, busy = false, message = failure?.let { "Frame failed: $it" })
        }
    }

    /** Archive to pruned: drops every frame below the tip and reports the room. */
    fun pruneArchive() {
        val current = _state.value
        if (current.busy || current.mode != StorageMode.REENCODED_ARCHIVE) return
        update(current.copy(busy = true, message = null))
        scope.launch {
            val archive = store ?: return@launch
            val tip = archive.nextHeight
            val before = archive.stats().storedBytes
            val doomed = manager.beginPrune(tip, archive.frameRanges())
            if (doomed.isNotEmpty()) {
                archive.pruneBelow(tip)
                manager.onPruneCompleted()
            }
            // The sample archive is one frame; a pruned node keeps the chainstate
            // and its recent window, neither of which this prototype builds. The
            // store starts clean so ARCHIVE can be built again from the sample.
            if (archive.frameCount() != 0) archive.pruneBelow(archive.nextHeight)
            archive.reset()
            val freed = before - archive.stats().storedBytes
            publish(
                archive = archive,
                busy = false,
                message = if (freed > 0) "Pruned the archive, freed ${formatBytes(freed)}" else "Nothing to prune"
            )
        }
    }

    fun verifyAll() {
        val archive = store ?: return
        scope.launch {
            var checked = 0
            var matched = 0
            var failed: Long? = null
            for ((block, _) in sampleBlocks) {
                if (!archive.contains(block.height)) continue
                checked++
                val hash = expected[block.height] ?: continue
                if (archive.verify(block.height, hash)) matched++ else failed = block.height
            }
            update(
                _state.value.copy(
                    verification = VerificationRun(checked, matched, failed),
                    stats = archive.stats()
                )
            )
        }
    }

    fun consumeMessage() {
        if (_state.value.message != null) update(_state.value.copy(message = null))
    }

    private fun publish(archive: ReencodedBlockStore, busy: Boolean, message: String?) {
        update(
            _state.value.copy(
                mode = manager.mode,
                phase = manager.phase,
                progressPercent = manager.progressPercent,
                plannedFrames = manager.plannedFrames,
                completedFrames = manager.completedFrameCount,
                failureCount = manager.failureCount,
                lastError = manager.lastError,
                serviceFlag = manager.serviceFlag,
                stats = archive.stats(),
                blocks = sampleBlocks.map { (block, _) ->
                    block.copy(verified = archive.contains(block.height))
                },
                verification = null,
                busy = busy,
                message = message
            )
        )
    }

    private fun update(next: LiteUiState) {
        _state.value = next
    }
}
