package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.ChainView
import com.corejbh.pocketcorelite.archive.CloudArchive
import com.corejbh.pocketcorelite.archive.EmbeddedData
import com.corejbh.pocketcorelite.archive.KnownItems
import com.corejbh.pocketcorelite.archive.LeanBlock
import com.corejbh.pocketcorelite.archive.LeanFrame
import com.corejbh.pocketcorelite.archive.NearData
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** What the archiver asks of the Bitcoin Core next to it. Hashes are in the order of their bytes, not as they are printed. */
interface CoreLink {
    /** Height of the newest block that Core has validated and connected. */
    fun tip(): Long
    /** True while Core is still far behind the network. */
    fun isCatchingUp(): Boolean
    fun hashAt(height: Long): ByteArray
    /** Lets Core delete files that hold nothing above [height]. It does so itself only when asked, because it runs with `prune=1`. */
    fun prune(height: Long)
    /** Makes Core write its coins to the disk, and returns true when it has. False when it cannot be asked just now. */
    fun writeCoins(): Boolean
    /** Stops or resumes talking to peers, and with it the arrival of new blocks. */
    fun setNetwork(active: Boolean)
    /** Lets Core work for this part of the time only, from 0 to 1. */
    fun setShare(share: Double)
    /** Bytes of everything Core keeps, apart from its block files. */
    fun otherBytes(): Long
}

data class ArchiverPlan(
    val recentBlocks: Int = 1008,
    /** Never fewer than this stay as they came. Core needs them for a reorganization, and deletes no later ones itself. */
    val leastRecentBlocks: Int = 288,
    /** This many of the newest blocks can be read without the place: the older ones of them as copies of its packs. */
    val copiedBlocks: Int = 0,
    val limitBytes: Long = 10_000_000_000,
    /** Room for what Core writes before it deletes, and for blocks that are already on their way. */
    val spareBytes: Long = 500_000_000,
    /** Packs that may wait for the place before the archiver stops making more. */
    val mostWaitingBytes: Long = 640L shl 20,
    /**
     * Blocks as they came, before archiving is given time to catch up. Core itself may hold
     * 1300 of them that nobody can take away: the last 288, and up to 1024 that came early.
     */
    val mostRawBytes: Long = 4_000_000_000,
    val frameBytes: Int = 6_000_000,
    val knownItemBytes: Long = 768L shl 20,
    /** Leave out files and text embedded in witness data. Such blocks cannot be given to other nodes. */
    val dropEmbeddedData: Boolean = false,
    /** Frames that are checked at the same time. */
    val workers: Int = 2,
    /**
     * Core deletes and writes its coins after this many archived bytes. What it deletes reaches
     * to where its coins were the time before, so about two such steps of blocks are always
     * here, in Bitcoin's own format, which is two and a half times as large.
     */
    val pruneStepBytes: Long = 384L shl 20,
    val pruneAfter: Long = 100_000
)

/** Why no new blocks are asked for. */
enum class Hold {
    NONE,
    /** Archiving or uploading is behind. Goes away by itself. */
    BEHIND,
    /** The place cannot take packs now. */
    PLACE,
    /** Everything that can leave the phone has left it, and the limit is still reached. */
    LIMIT,
    /** Blocks are missing in the place, and the owner has not said yet what to do about it. */
    GAPS
}

data class ArchiverState(
    val tip: Long = -1,
    /** First height that is not archived yet; also the number of archived blocks. */
    val archived: Long = 0,
    /** Blocks that are in the chosen place and were read back from there. */
    val stored: Long = 0,
    val storedBytes: Long = 0,
    val originalBytes: Long = 0,
    val archivedBytes: Long = 0,
    val waitingBytes: Long = 0,
    val phoneBytes: Long = 0,
    /** The part of the archive that stays on the phone. */
    val flowBytes: Long = 0,
    /** Of so many blocks that part is not here, so that they cannot be read. */
    val withoutFlow: Long = 0,
    val coreBytes: Long = 0,
    val limitBytes: Long = 0,
    /** Blocks that left the phone and are not in the place. */
    val gaps: CloudArchive.Gaps? = null,
    val hold: Hold = Hold.NONE,
    val problem: PlaceProblem? = null,
    val message: String? = null
)

/**
 * Takes validated blocks from Bitcoin Core, writes them into the archive, brings
 * the archive to the chosen place and lets Core delete what has arrived there.
 *
 * The rule it follows: a block leaves the phone in Bitcoin's own format only after
 * its pack was read back from the place, unchanged. Until then Core keeps it,
 * because Core runs with `prune=1` and deletes nothing by itself. Before a frame
 * counts, it was decoded again and compared with the blocks it was made from.
 *
 * It can be killed at any moment. The catalog of [CloudArchive] says how far it is.
 * What is written before the catalog is dropped or repeated when it starts again,
 * and the blocks for that are still there.
 *
 * [work] and [send] are meant for two threads, so that a slow connection does not
 * stop the encoding. Everything else may be called from anywhere.
 */
class ChainArchiver(
    private val directory: File,
    /** The only one for its folder: whatever else moves or reads the archive has to use this object too. */
    val archive: CloudArchive,
    private val blocks: CoreBlockFiles,
    private val core: CoreLink,
    plan: ArchiverPlan = ArchiverPlan(),
    /** Names and sizes of the files in the place. Asked once, before the first pack is sent. */
    private val inPlace: (() -> Map<String, Long>)? = null,
    /** The owner knows that blocks are missing and wants to go on without them. */
    private val goesOnWithGaps: () -> Boolean = { false },
    /** The share of its full speed that the archiver may work at now, from 0 to 1. Asked before every frame. */
    private val pace: () -> Double = { 1.0 },
    /** The place has so much room that a copy of what stays on the phone may lie there as well. */
    private val copiesFlow: () -> Boolean = { true }
) : Closeable {
    @Volatile
    var plan = plan
        private set

    private val known = KnownItems(File(directory, "archive/items.known"), plan.knownItemBytes)
    private val parents = ParentTable(File(directory, "parents"))
    private val marks = File(directory, "archiver.properties")
    private val pool = Executors.newFixedThreadPool(plan.workers + 1) { Thread(it, "archiver").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }

    /** Core's coins on the disk are at least this far. Blocks above it are needed again if Core is killed. */
    private var coinsWritten = 0L
    /** Archived bytes since Core last deleted something. */
    private var sincePruned = 0L

    /** First height whose pack stays here as a copy. None while Core is catching up. */
    @Volatile
    private var copyFrom = Long.MAX_VALUE

    @Volatile
    private var sendProblem: IOException? = null
    @Volatile
    private var gaps: CloudArchive.Gaps? = null
    private var looked = false
    private var lookedAt = 0L
    private var askForFlowAt = System.nanoTime()
    private val waitsForOwner: Boolean get() = gaps != null && !goesOnWithGaps()
    private var networkHeld = false
    /** How large the blocks are that were archived last. */
    private var blockBytes = 0.0
    /** What Core was last asked to delete. */
    private var askedToDelete = 0L

    /** Nothing else can make room, so the pack that is being filled has to leave as it is. */
    @Volatile
    var wantsAll = false
        private set

    @Volatile
    var state = ArchiverState()
        private set

    init {
        val confirmed = archive.nextHeight - 1
        val reached = parents.open(confirmed)
        check(reached == confirmed) { "The list of older transactions ends at block $reached, but the archive at $confirmed" }
        if (marks.isFile) Properties().also { p -> marks.inputStream().use(p::load) }.let { coinsWritten = it.getProperty("coins", "0").toLong() }
        // What an earlier run archived and did not get deleted is looked at once.
        sincePruned = plan.pruneStepBytes
    }

    /** Takes effect with the next round of [work]. */
    fun change(next: ArchiverPlan) {
        require(next.copy(limitBytes = plan.limitBytes, recentBlocks = plan.recentBlocks, copiedBlocks = plan.copiedBlocks) == plan) { "only the limit and what is kept here can change" }
        plan = next
    }

    // --------------------------------------------------------------- archiving

    /** Everything about the blocks of a frame that can be read without knowing older frames. */
    private class Loaded(val heights: LongRange, val blocks: List<Block>, val sizes: List<Int>, val txids: List<List<ByteArray>>, val spent: List<List<List<SpentCoin>>>)

    private class Encoded(val loaded: Loaded, val frame: ByteArray, val lean: List<LeanBlock>, val view: View)

    /** Frames that are encoded but not in the catalog yet, newest last. Later frames already refer to them. */
    private val ahead = ArrayDeque<Pair<Encoded, Future<*>>>()
    private val aheadParents = HashMap<BlockId, TxRef>()
    private val aheadItems = HashMap<Item, Long>()
    private var aheadShort = 0L
    private var aheadLong = 0L

    private class Item(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Item && other.bytes.contentEquals(bytes)
    }

    /**
     * One round: archives what is old enough, keeps the phone below its limit and
     * tells Core what may go. Returns true when there is more to do right away.
     */
    fun work(keepGoing: () -> Boolean = { true }): Boolean {
        blocks.refresh()
        val tip = core.tip()
        // Core started over from the first block, so the coins it once wrote are gone.
        if (coinsWritten > tip) {
            mark(0)
            askedToDelete = 0
        }
        // To add to an archive that has to be made again would be work for nothing. Core keeps what it has.
        if (waitsForOwner) {
            core.setNetwork(false)
            networkHeld = true
            use().let { (theirs, ours) -> publish(tip, theirs, ours, Hold.GAPS) }
            return false
        }
        val catchingUp = core.isCatchingUp()
        val use = use()
        val tight = use.first + use.second + plan.spareBytes > plan.limitBytes || directory.usableSpace < plan.spareBytes
        // While catching up there is no recent history to keep, only blocks that Core may still need.
        val keep = if (catchingUp || tight) plan.leastRecentBlocks else plan.recentBlocks
        copyFrom = if (catchingUp || plan.copiedBlocks == 0) Long.MAX_VALUE else tip - plan.copiedBlocks + 1
        archive.dropCopiesBelow(copyFrom)
        // Copies are the first thing that goes when there is no room.
        while (tight && use().let { it.first + it.second } + plan.spareBytes > plan.limitBytes && archive.dropOldestCopy()) continue
        val waiting = archive.waitingBytes
        var moved = 0
        if (waiting < plan.mostWaitingBytes) {
            val before = archive.originalBytes
            moved = archiveUpTo(tip - keep, keepGoing)
            if (moved > 0) blockBytes = (archive.originalBytes - before).toDouble() / moved
            lookAgain(moved, tip - keep)
        }
        // Core writes its coins once an hour at most. Android can end it at any moment, and it would
        // then validate everything since a second time.
        if (tip > coinsWritten && System.nanoTime() - coinsWrittenAt > COINS_NANOS && core.writeCoins()) {
            mark(tip)
            coinsWrittenAt = System.nanoTime()
        }
        prune(tip, keep, tight)
        regulate(tip, tip - keep, tight, moved > 0)
        return moved > 0
    }

    /**
     * A Core that was killed early starts again at the first block and writes over its
     * files. What was learned from them before is wrong then, and the search can have
     * gone past the place where new blocks arrive. Blocks that Core has validated and
     * that are still not found are the sign of it.
     */
    private fun lookAgain(moved: Int, oldest: Long) {
        if (moved > 0) {
            missed = 0
            patience = 3
        } else if (oldest - archive.nextHeight + 1 >= LeanFrame.MAX_BLOCKS && ++missed >= patience) {
            blocks.forget()
            missed = 0
            patience = minOf(patience * 2, 100)
        }
    }

    private var missed = 0
    private var patience = 3
    private var coinsWrittenAt = System.nanoTime()

    private fun archiveUpTo(oldest: Long, keepGoing: () -> Boolean): Int {
        var moved = 0
        var next = archive.nextHeight
        val loading = ArrayDeque<Future<Loaded?>>()
        aheadShort = archive.shortItems
        aheadLong = archive.longItems
        try {
            val started = System.nanoTime()
            var planned = next
            while (true) {
                val before = System.nanoTime()
                val share = pace()
                // Half of the speed is about what one core does alone, and one core costs less heat than several.
                val side = if (share > 0.5) plan.workers else 0
                while (loading.size <= side && share > 0 && keepGoing() && System.nanoTime() - started < ROUND_NANOS) {
                    val heights = nextFrame(planned, oldest) ?: break
                    planned = heights.last + 1
                    loading.add(pool.submit(Callable { load(heights) }))
                }
                val loaded = loading.poll()?.let { get(it) } ?: break
                check(loaded.heights.first == next)
                val encoded = encode(loaded)
                ahead.add(Pair(encoded, pool.submit { verify(encoded) }))
                next = loaded.heights.last + 1
                while (ahead.size > side) moved += commit()
                rest(System.nanoTime() - before, if (side > 0) share else share * 2, keepGoing)
            }
            while (ahead.isNotEmpty()) moved += commit()
        } finally {
            loading.forEach { runCatching { it.get() } }
            ahead.forEach { (_, check) -> runCatching { check.get() } }
            ahead.clear()
            aheadParents.clear()
            aheadItems.clear()
        }
        if (moved > 0) parents.tidy()
        return moved
    }

    /** After [busy] nanoseconds of work, as much rest as makes the work [share] of the whole. */
    private fun rest(busy: Long, share: Double, keepGoing: () -> Boolean) {
        if (share >= 1) return
        val end = System.nanoTime() + minOf(MOST_REST_NANOS, (busy * (1 / share - 1)).toLong())
        while (System.nanoTime() < end && keepGoing()) Thread.sleep(minOf(200L, (end - System.nanoTime()) / 1_000_000 + 1).coerceAtLeast(1))
    }

    private fun <T> get(future: Future<T>): T = try {
        future.get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    }

    /** The next blocks that fill a frame, or null while too few are old enough or have arrived. */
    private fun nextFrame(first: Long, oldest: Long): LongRange? {
        var bytes = 0L
        for (height in first..oldest) {
            bytes += blocks.sizeOf(core.hashAt(height)) ?: return null
            if (bytes >= plan.frameBytes || height - first + 1 == LeanFrame.MAX_BLOCKS.toLong()) return first..height
        }
        return null
    }

    private fun load(heights: LongRange): Loaded? {
        val list = ArrayList<Block>()
        val sizes = ArrayList<Int>()
        val txids = ArrayList<List<ByteArray>>()
        val spent = ArrayList<List<List<SpentCoin>>>()
        for (height in heights) {
            val hash = core.hashAt(height)
            val bytes = blocks.block(hash) ?: return null
            val block = Block.parse(bytes)
            val undo = if (height == 0L) emptyList() else blocks.spent(hash, block.header.prevHash, height, block.transactions.size - 1) ?: return null
            val ids = block.transactions.map { it.txid() }
            if (!merkleRoot(ids).contentEquals(block.header.merkleRoot)) throw IOException("block $height in Core's files does not match its header")
            if (undo.size != block.transactions.size - 1 || undo.indices.any { undo[it].size != block.transactions[it + 1].inputs.size }) {
                throw IOException("the undo data of block $height does not fit the block")
            }
            list.add(block)
            sizes.add(bytes.size)
            txids.add(ids)
            spent.add(undo)
        }
        return Loaded(heights, list, sizes, txids, spent)
    }

    private fun encode(loaded: Loaded): Encoded {
        val first = loaded.heights.first
        loaded.txids.forEachIndexed { b, ids -> ids.forEachIndexed { index, txid -> aheadParents[BlockId(txid)] = TxRef(first + b, index) } }
        val view = View(loaded)
        val lean = loaded.blocks.map { if (plan.dropEmbeddedData) EmbeddedData.strip(it) else LeanBlock(it, emptyList()) }
        val frame = LeanFrame.encode(first, lean, view, aheadShort, aheadLong)
        LeanFrame.newItems(frame, 20).forEach { aheadItems[Item(it)] = aheadShort++ }
        LeanFrame.newItems(frame, 32).forEach { aheadItems[Item(it)] = aheadLong++ }
        return Encoded(loaded, frame, lean, view)
    }

    /** Rebuilds the blocks from the frame and compares them with what Core gave. Of the left-out keys some are found again, see [com.corejbh.pocketcorelite.archive.StoredTransaction.restore]. */
    private fun verify(encoded: Encoded) {
        LeanFrame.decode(encoded.frame, encoded.view::item).forEachIndexed { index, stored ->
            val lean = encoded.lean[index]
            check(stored.transactions.size == lean.block.transactions.size) { "block ${stored.height} did not survive encoding; it stays as it is" }
            val rebuilt = Block(stored.header, stored.transactions.mapIndexed { i, tx -> tx.restore(encoded.view, lean.block.transactions[i]) })
            check(rebuilt.serialize().contentEquals(lean.block.serialize()) && stored.cuts == lean.cuts) {
                "block ${stored.height} did not survive encoding; it stays as it is"
            }
        }
    }

    /** Waits for the oldest frame's check and makes the frame count. */
    private fun commit(): Int {
        val (encoded, check) = ahead.first
        get(check)
        val loaded = encoded.loaded
        val first = loaded.heights.first
        val outside = ArrayList<Pair<Long, Int>>()
        val left = loaded.blocks.map { block -> IntArray(block.transactions.size) { tx -> block.transactions[tx].outputs.count(::canBeSpent) } }
        if (first == 0L) left[0][0] = 0
        loaded.blocks.forEachIndexed { b, block ->
            block.transactions.forEachIndexed { index, tx ->
                if (index > 0) for (input in tx.inputs) {
                    val ref = encoded.view.find(input.prevTxid)!!
                    if (ref.height >= first) left[(ref.height - first).toInt()][ref.txIndex]-- else outside.add(Pair(ref.height, ref.txIndex))
                }
            }
        }
        // The table first: what the catalog does not confirm is dropped when it is opened again.
        parents.add(first, loaded.txids.mapIndexed { b, ids -> ParentTable.Added(ids, left[b]) }, outside)
        val short = archive.shortItems
        val long = archive.longItems
        val bytes = loaded.sizes.sumOf { it.toLong() }
        val near = if (copyFrom == Long.MAX_VALUE) null else NearData.encode(loaded.blocks, encoded.view, encoded.view.used.map { Pair(it.key.bytes, it.value) })
        archive.append(encoded.frame, first, loaded.blocks.size, bytes, near)
        LeanFrame.newItems(encoded.frame, 20).forEachIndexed { i, item -> remember(item, short + i) }
        LeanFrame.newItems(encoded.frame, 32).forEachIndexed { i, item -> remember(item, long + i) }
        encoded.view.used.forEach { (item, number) -> known.put(item.bytes, number) }
        loaded.txids.forEach { ids -> ids.forEach { aheadParents.remove(BlockId(it)) } }
        ahead.removeFirst()
        sincePruned += bytes
        publish()
        return loaded.blocks.size
    }

    private fun remember(item: ByteArray, number: Long) {
        known.put(item, number)
        val key = Item(item)
        if (aheadItems[key] == number) aheadItems.remove(key)
    }

    private fun canBeSpent(output: TxOutput) =
        output.scriptPubKey.size <= 10_000 && (output.scriptPubKey.isEmpty() || output.scriptPubKey[0].toInt() != 0x6a)

    private fun merkleRoot(ids: List<ByteArray>): ByteArray {
        var level = ids
        while (level.size > 1) level = List((level.size + 1) / 2) {
            com.corejbh.pocketcorelite.core.Hashes.doubleSha256(level[2 * it] + level[minOf(2 * it + 1, level.size - 1)])
        }
        return level[0]
    }

    /** What encoding a frame needs to know about older ones. */
    private inner class View(loaded: Loaded) : ChainView {
        private val refs = HashMap<BlockId, TxRef>()
        private val txids = HashMap<TxRef, ByteArray>()
        private val outputs = HashMap<Pair<TxRef, Int>, TxOutput>()
        val used = HashMap<Item, Long>()
        private val byNumber = HashMap<Pair<Long, Int>, ByteArray>()

        init {
            val first = loaded.heights.first
            loaded.blocks.forEachIndexed { b, block ->
                block.transactions.forEachIndexed { index, tx ->
                    if (index > 0) tx.inputs.forEachIndexed { i, input ->
                        val coin = loaded.spent[b][index - 1][i]
                        val id = BlockId(input.prevTxid)
                        val ref = refs.getOrPut(id) {
                            val near = aheadParents[id]
                            if (near != null && near.height == coin.height) near else {
                                val at = parents.find(coin.height, input.prevTxid)
                                check(at >= 0) { "a parent at block ${coin.height} is missing from the list" }
                                TxRef(coin.height, at)
                            }
                        }
                        check(ref.height == coin.height) { "a parent is not where Core says it is" }
                        txids[ref] = input.prevTxid
                        outputs[Pair(ref, input.prevVout)] = coin.output
                    }
                    val txid = loaded.txids[b][index]
                    val ref = TxRef(first + b, index)
                    refs[BlockId(txid)] = ref
                    txids[ref] = txid
                }
            }
        }

        override fun find(txid: ByteArray) = refs[BlockId(txid)]
        override fun txid(ref: TxRef) = txids[ref] ?: throw ArchiveFormatException("unknown parent $ref")
        override fun output(ref: TxRef, vout: Int) = outputs[Pair(ref, vout)]

        override fun itemNumber(item: ByteArray): Long {
            val key = Item(item)
            val number = aheadItems[key] ?: known.get(item)
            if (number >= 0) {
                used[key] = number
                byNumber[Pair(number, item.size)] = item
            }
            return number
        }

        override fun item(number: Long, size: Int) = byNumber[Pair(number, size)] ?: throw ArchiveFormatException("item $number was not asked for")
    }

    // ---------------------------------------------------------------- deleting

    /** Lets Core delete files whose blocks are all in the place. */
    private fun prune(tip: Long, keep: Int, tight: Boolean) {
        val stored = archive.storedHeight
        // Core deletes nothing before this height (nPruneAfterHeight). Until then all blocks together are 120 MB.
        if (tip <= plan.pruneAfter) return
        // While no blocks arrive nothing is archived, so that step is never reached. Then every pack that has arrived counts.
        val due = sincePruned >= (if (tight || blocks.bytesOnDisk() > plan.mostRawBytes * 3 / 4) plan.pruneStepBytes / 4 else plan.pruneStepBytes) ||
            (networkHeld && minOf(stored - 1, tip - keep) > askedToDelete)
        if (stored <= 0 || !due) return
        // The archiver waits for what follows, so a slow Core would only make it slower as well.
        core.setShare(1.0)
        // Core deletes files before it writes the coins that were changed since. If it is killed in
        // between, it needs the blocks above the coins it has. So nothing above them is given up.
        val done = coinsWritten > 0 && delete(minOf(stored - 1, coinsWritten, tip - keep))
        // After a restart the coins can be just behind the oldest file. Without this nothing would
        // be deleted from then on, because Core writes them in time only when it deletes something.
        if (!done && coinsWritten < minOf(stored - 1, tip - keep)) {
            if (!core.writeCoins()) return
            mark(tip)
            if (delete(minOf(stored - 1, tip - keep))) return deleted(tip)
        }
        // When nothing was old enough, ask again after some more blocks, not in every round.
        if (done) deleted(tip) else sincePruned = maxOf(0, sincePruned - plan.pruneStepBytes / 8)
    }

    private fun delete(height: Long): Boolean {
        if (height <= 0) return false
        val before = blocks.fileNumbers()
        core.prune(height)
        askedToDelete = height
        return !blocks.fileNumbers().containsAll(before)
    }

    /** Having deleted something, Core has written its coins. */
    private fun deleted(tip: Long) {
        mark(tip)
        sincePruned = 0
        blocks.refresh()
    }

    private fun mark(height: Long) {
        coinsWritten = height
        val temporary = File(marks.path + ".tmp")
        FileOutputStream(temporary).use {
            Properties().apply { setProperty("coins", height.toString()) }.store(it, null)
            it.fd.sync()
        }
        check(temporary.renameTo(marks)) { "cannot write $marks" }
    }

    // ------------------------------------------------------------------- limit

    /** Bytes that are Core's and bytes that are ours. */
    private fun use(): Pair<Long, Long> = Pair(
        blocks.bytesOnDisk() + core.otherBytes(),
        archive.localBytes + known.bytesOnDisk + parents.bytesOnDisk
    )

    /**
     * Archiving a block is more work than validating it, so Core would always run ahead until
     * it has to be stopped. It gets less time the further ahead it is, and finds the speed at
     * which both go on together. To stop it would drop its peers every time.
     *
     * What counts is what waits for the archiver or for the place. Blocks that only Core still
     * needs are on the disk as well, and being slow would not make them fewer.
     */
    private fun shareForCore(oldest: Long): Double {
        val ahead = (oldest + 1 - archive.nextHeight) * blockBytes / (plan.mostRawBytes * AHEAD)
        val waiting = archive.waitingBytes.toDouble() / plan.mostWaitingBytes
        return 1 - (1 - LEAST_CORE_SHARE) * ((maxOf(ahead, waiting) - SLOW_FROM) / (1 - SLOW_FROM)).coerceIn(0.0, 1.0)
    }

    /**
     * Stops the arrival of blocks when they come faster than they can leave even so, and resumes it.
     *
     * While it is stopped nothing new happens by itself. So it may only stay stopped as long
     * as something can still leave the phone. When nothing can, waiting does not help: the
     * blocks go on, or the limit is really reached and the owner is told.
     */
    private fun regulate(tip: Long, oldest: Long, tight: Boolean, archiving: Boolean) {
        val (theirs, ours) = use()
        val raw = blocks.bytesOnDisk()
        val problem = sendProblem
        val full = archive.fullPackWaits
        val leaving = archiving || full
        val behind = raw > plan.mostRawBytes || archive.waitingBytes >= plan.mostWaitingBytes
        // Once stopped, wait until there is some room, so that it does not go on and off.
        val roomy = theirs + ours + 2 * plan.spareBytes <= plan.limitBytes && raw < plan.mostRawBytes * 7 / 8
        val hold = when {
            tight && problem != null && archive.waitingBytes > 0 -> Hold.PLACE
            tight && (leaving || archive.waitingBytes > 0) -> Hold.BEHIND
            tight -> Hold.LIMIT
            !leaving || !(behind || (networkHeld && !roomy)) -> Hold.NONE
            problem == null -> Hold.BEHIND
            // The place refuses. As long as there is room, new blocks may use it.
            behind -> Hold.PLACE
            else -> Hold.NONE
        }
        wantsAll = tight && !leaving
        core.setNetwork(hold == Hold.NONE)
        networkHeld = hold != Hold.NONE
        core.setShare(if (leaving && !networkHeld) shareForCore(oldest) else 1.0)
        publish(tip, theirs, ours, hold)
    }

    private fun publish(tip: Long = state.tip, theirs: Long = state.coreBytes, ours: Long = state.phoneBytes - state.coreBytes, hold: Hold = state.hold) {
        val problem = sendProblem
        state = ArchiverState(
            tip = tip, archived = archive.nextHeight, stored = archive.storedHeight, storedBytes = archive.storedBytes,
            originalBytes = archive.originalBytes, archivedBytes = archive.archivedBytes, waitingBytes = archive.waitingBytes,
            phoneBytes = theirs + ours, flowBytes = archive.flowBytes, withoutFlow = archive.blocksWithoutFlow, coreBytes = theirs, limitBytes = plan.limitBytes, gaps = gaps, hold = hold,
            problem = problem?.let { (it as? PlaceException)?.problem ?: PlaceProblem.OFFLINE },
            message = problem?.message
        )
    }

    // ----------------------------------------------------------------- sending

    /** Brings full packs to the place. Returns false when the place did not take them; the packs wait here then. */
    fun send(all: Boolean = false): Boolean = try {
        // Once, and again while something is missing, because a folder can come back out of the trash.
        if (inPlace != null && (!looked || (waitsForOwner && System.nanoTime() - lookedAt > LOOK_NANOS))) {
            gaps = if (archive.uploadedPackCount == 0) null else archive.gaps(inPlace.invoke())
            looked = true
            lookedAt = System.nanoTime()
        }
        if (!waitsForOwner) {
            archive.upload(all = all, chunk = CHUNK, keepFrom = copyFrom)
            sendProblem = null
            // Behind the packs and never instead of them: blocks wait for packs, and for nothing else.
            if (archive.flowCopies < archive.uploadedPackCount && copiesFlow()) archive.copyFlow(COPIES_AT_ONCE)
            // After this phone took the archive of another one over.
            if (archive.blocksWithoutFlow > 0 && System.nanoTime() > askForFlowAt) {
                askForFlowAt = System.nanoTime() + (if (archive.bringFlow { archive.fullPackWaits.not() }) 0 else ASK_AGAIN_NANOS)
            }
        }
        sendProblem = null
        publish()
        true
    } catch (error: IOException) {
        sendProblem = error
        publish()
        false
    }

    override fun close() {
        pool.shutdown()
        pool.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES)
        core.setShare(1.0)
        parents.close()
        known.close()
    }

    private companion object {
        const val MOST_REST_NANOS = 60_000_000_000L
        const val LOOK_NANOS = 60_000_000_000L
        const val ASK_AGAIN_NANOS = 30 * 60_000_000_000L
        /** So few copies that the next pack does not wait long. */
        const val COPIES_AT_ONCE = 8
        const val COINS_NANOS = 10 * 60_000_000_000L
        /** This part of [ArchiverPlan.mostRawBytes] may wait for the archiver. The rest is for what Core keeps for itself. */
        const val AHEAD = 0.3
        const val SLOW_FROM = 1 / 3.0
        const val LEAST_CORE_SHARE = 0.05
        /** After this long a round ends, so that the limit is looked at in between. */
        const val ROUND_NANOS = 20_000_000_000L
        /** A request to a drive costs about a second, whatever its size. */
        const val CHUNK = 16 shl 20
    }
}
