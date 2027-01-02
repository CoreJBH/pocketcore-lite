package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.BlockOutline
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
    /** Hashes of blocks that may still be replaced by others, so nothing is remembered. */
    fun newestHashes(heights: LongRange): List<ByteArray>
    /** Lets Core delete files that hold nothing above [height]. It does so itself only when asked, because it runs with `prune=1`. */
    fun prune(height: Long)
    /** Makes Core write its coins to the disk, and returns true when it has. False when it cannot be asked just now. */
    fun writeCoins(): Boolean
    /** Stops or resumes talking to peers, and with it the arrival of new blocks. */
    fun setNetwork(active: Boolean)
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
    val dropEmbeddedData: Boolean = true,
    /** Frames that are checked at the same time. */
    val workers: Int = 2,
    /** Core deletes and writes its coins after this many archived bytes. */
    val pruneStepBytes: Long = 768L shl 20,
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
    LIMIT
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
    val coreBytes: Long = 0,
    val limitBytes: Long = 0,
    /** Archived blocks that can be looked at without the place, and what that takes on the phone. */
    val outlined: Long = 0,
    val outlineBytes: Long = 0,
    /** Outlines of older blocks are missing, and the phone's limit leaves no room for them. */
    val outlinesNeedRoom: Boolean = false,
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
    /** The registered wallet's transactions, which stay here whole. */
    private val own: OwnTransactions? = null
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
    private var networkHeld = false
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

    private class Encoded(val loaded: Loaded, val frame: ByteArray, val lean: List<LeanBlock>, val view: View) {
        /** Made from the frame as it was decoded again, so it says what the frame says. */
        @Volatile
        lateinit var outline: ByteArray
    }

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
        own?.begin(archive.nextHeight)
        val tip = core.tip()
        // Core started over from the first block, so the coins it once wrote are gone.
        if (coinsWritten > tip) {
            mark(0)
            askedToDelete = 0
        }
        val catchingUp = core.isCatchingUp()
        fun isTight() = use().let { it.first + it.second } + plan.spareBytes > plan.limitBytes || directory.usableSpace < plan.spareBytes
        // Outlines can be had again, so the oldest of them go before anything waits for room.
        if (!catchingUp) outlinesDropped = false
        while (isTight() && archive.dropOldestOutlines()) outlinesDropped = true
        val tight = isTight()
        // While catching up there is no recent history to keep, only blocks that Core may still need.
        val keep = if (catchingUp || tight) plan.leastRecentBlocks else plan.recentBlocks
        copyFrom = if (catchingUp || plan.copiedBlocks == 0) Long.MAX_VALUE else tip - plan.copiedBlocks + 1
        archive.dropCopiesBelow(copyFrom)
        // Copies are the next thing that goes when there is no room.
        while (tight && use().let { it.first + it.second } + plan.spareBytes > plan.limitBytes && archive.dropOldestCopy()) continue
        val waiting = archive.waitingBytes
        var moved = 0
        if (waiting < plan.mostWaitingBytes) {
            moved = archiveUpTo(tip - keep, keepGoing)
            lookAgain(moved, tip - keep)
        }
        // Only this thread may ask the table of parents. It knows every transaction that still has a coin.
        if (own != null && toFetch.isEmpty()) own.missing().forEach { coin ->
            val index = parents.find(coin.height, coin.txid)
            toFetch.add(Pair(coin, if (index < 0) null else TxRef(coin.height, index)))
        }
        // Core writes its coins once an hour at most. Android can end it at any moment, and it would
        // then validate everything since a second time.
        if (tip > coinsWritten && System.nanoTime() - coinsWrittenAt > COINS_NANOS && core.writeCoins()) {
            mark(tip)
            coinsWrittenAt = System.nanoTime()
        }
        prune(tip, keep, tight)
        if (!catchingUp) lookAtNewest(tip)
        regulate(tip, tight, moved > 0)
        return moved > 0
    }

    /** The registered wallet's part of the blocks that are not archived yet. Those that are replaced are taken back. */
    private fun lookAtNewest(tip: Long) {
        if (own == null || own.isEmpty()) return
        while (true) {
            val (height, hash) = own.newest() ?: break
            if (height <= tip && core.newestHashes(height..height)[0].contentEquals(hash)) break
            own.dropNewest()
        }
        val first = maxOf(archive.nextHeight, (own.newest()?.first ?: -1) + 1)
        val heights = first..minOf(tip, first + NEWEST_AT_ONCE - 1)
        if (!heights.isEmpty()) {
            for ((height, hash) in heights.zip(core.newestHashes(heights))) {
                val bytes = blocks.block(hash) ?: break
                val block = Block.parse(bytes)
                val spent = if (height == 0L) emptyList() else blocks.spent(hash, block.header.prevHash, height, block.transactions.size - 1) ?: break
                // Where a coin was made is not looked up for these. That comes when the block is archived.
                own.look(height, block.header.time.toLong() and 0xffffffffL, block.transactions, block.transactions.map { it.txid() }, spent, { null }, hash)
            }
        }
        own.keep()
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
                while (loading.size <= plan.workers && keepGoing() && System.nanoTime() - started < ROUND_NANOS) {
                    val heights = nextFrame(planned, oldest) ?: break
                    planned = heights.last + 1
                    loading.add(pool.submit(Callable { load(heights) }))
                }
                val loaded = loading.poll()?.let { get(it) } ?: break
                check(loaded.heights.first == next)
                val encoded = encode(loaded)
                ahead.add(Pair(encoded, pool.submit { verify(encoded) }))
                next = loaded.heights.last + 1
                while (ahead.size > plan.workers) moved += commit()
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

    /** Rebuilds the blocks from the frame, keys included, and compares them with what Core gave. */
    private fun verify(encoded: Encoded) {
        val decoded = LeanFrame.decode(encoded.frame, encoded.view::item)
        decoded.forEachIndexed { index, stored ->
            val rebuilt = Block(stored.header, stored.transactions.map { it.restore(encoded.view) })
            val lean = encoded.lean[index]
            check(rebuilt.serialize().contentEquals(lean.block.serialize()) && stored.cuts == lean.cuts) {
                "block ${stored.height} did not survive encoding; it stays as it is"
            }
        }
        val outline = decoded.map(BlockOutline::of)
        encoded.outline = BlockOutline.encode(outline)
        check(BlockOutline.decode(encoded.outline, outline[0].height, outline.size) == outline) { "the outline of block ${outline[0].height} did not survive encoding" }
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
        if (own != null && !own.isEmpty()) {
            loaded.blocks.forEachIndexed { b, block ->
                own.look(first + b, block.header.time.toLong() and 0xffffffffL, block.transactions, loaded.txids[b], loaded.spent[b], encoded.view::find)
            }
            own.keep()
        }
        // The table first: what the catalog does not confirm is dropped when it is opened again.
        parents.add(first, loaded.txids.mapIndexed { b, ids -> ParentTable.Added(ids, left[b]) }, outside)
        val short = archive.shortItems
        val long = archive.longItems
        val bytes = loaded.sizes.sumOf { it.toLong() }
        val near = if (copyFrom == Long.MAX_VALUE) null else NearData.encode(loaded.blocks, encoded.view, encoded.view.used.map { Pair(it.key.bytes, it.value) })
        archive.append(encoded.frame, first, loaded.blocks.size, bytes, near, encoded.outline)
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
        val due = sincePruned >= (if (tight) plan.pruneStepBytes / 4 else plan.pruneStepBytes) ||
            (networkHeld && minOf(stored - 1, tip - keep) > askedToDelete)
        if (stored <= 0 || !due) return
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
     * Stops the arrival of blocks when they come faster than they can leave, and resumes it.
     *
     * While it is stopped nothing new happens by itself. So it may only stay stopped as long
     * as something can still leave the phone. When nothing can, waiting does not help: the
     * blocks go on, or the limit is really reached and the owner is told.
     */
    private fun regulate(tip: Long, tight: Boolean, archiving: Boolean) {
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
        publish(tip, theirs, ours, hold)
    }

    private fun publish(tip: Long = state.tip, theirs: Long = state.coreBytes, ours: Long = state.phoneBytes - state.coreBytes, hold: Hold = state.hold) {
        val problem = sendProblem
        state = ArchiverState(
            tip = tip, archived = archive.nextHeight, stored = archive.storedHeight, storedBytes = archive.storedBytes,
            outlined = archive.outlinedBlocks, outlineBytes = archive.outlineBytes, outlinesNeedRoom = outlinesNeedRoom,
            originalBytes = archive.originalBytes, archivedBytes = archive.archivedBytes, waitingBytes = archive.waitingBytes,
            phoneBytes = theirs + ours, coreBytes = theirs, limitBytes = plan.limitBytes, hold = hold,
            problem = problem?.let { (it as? PlaceException)?.problem ?: PlaceProblem.OFFLINE },
            message = problem?.message
        )
    }

    // ---------------------------------------------------------------- outlines

    @Volatile
    private var outlinesNeedRoom = false

    /** Some had to go. While Core catches up, when the use goes up and down by gigabytes, they are not fetched again. */
    @Volatile
    private var outlinesDropped = false

    /** Places in the archive of what [OwnTransactions.missing] asks for. */
    private val toFetch = java.util.concurrent.ConcurrentLinkedQueue<Pair<OwnCoin, TxRef?>>()

    /**
     * Gets one pack's outlines that are not on this phone: of what an older version
     * archived, or another phone. Meant for a thread of its own. Returns false when
     * there is nothing more to do for now; fails when the place cannot be reached, or
     * when a pack is damaged there, and then goes on with the next one.
     */
    fun catchUp(keepGoing: () -> Boolean = { true }): Boolean {
        val coin = toFetch.peek()
        if (coin != null) {
            own!!.fetched(coin.first, coin.second?.let { unlessDamaged { fetchOwn(coin.first, it) } })
            toFetch.poll()
            return true
        }
        val pack = archive.packsWithoutOutlines().firstOrNull { it !in damaged }
        // The last one seen may not have been published yet, so some room is left.
        val needed = archive.packSize(pack ?: return false) / OUTLINE_SHARE + 2 * plan.spareBytes
        outlinesNeedRoom = outlinesDropped || state.phoneBytes + needed > plan.limitBytes || directory.usableSpace < needed
        if (outlinesNeedRoom) return false
        val filled = try {
            archive.fillOutlines(pack, keepGoing)
        } catch (failure: Exception) {
            // What is wrong with one pack is looked at once in every run, and does not keep the others waiting.
            if (!isPlaceAway(failure)) damaged.add(pack)
            throw failure
        }
        publish()
        return filled
    }

    private val damaged = HashSet<Int>()

    /** True when nothing can be read just now, and false when it is about this one file. */
    private fun isPlaceAway(failure: Exception) = failure is IOException &&
        (failure as? PlaceException)?.problem.let { it != PlaceProblem.DAMAGED && it != PlaceProblem.INCOMPLETE }

    private fun <T> unlessDamaged(block: () -> T): T? = try {
        block()
    } catch (_: ArchiveFormatException) {
        null
    } catch (_: IllegalStateException) {
        // It did not survive its own check. The others may.
        null
    }

    private fun fetchOwn(coin: OwnCoin, place: TxRef): OwnTransaction {
        val stored = archive.transaction(place.height, place.txIndex)
        val coins = archive.spentCoins(stored)
        return OwnTransaction(
            place, coin.txid, 0, stored.version, stored.lockTime, 0, 0,
            stored.inputs.mapIndexed { i, input -> OwnInput(input.parent, null, input.vout, coins[i]) }, stored.outputs
        )
    }

    // ----------------------------------------------------------------- sending

    /** Brings full packs to the place. Returns false when the place did not take them; the packs wait here then. */
    fun send(all: Boolean = false): Boolean = try {
        archive.upload(all = all, chunk = CHUNK, keepFrom = copyFrom)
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
        parents.close()
        known.close()
    }

    private companion object {
        /** After this long a round ends, so that the limit is looked at in between. */
        /** An outline takes less than a twelfth of its frame. */
        const val OUTLINE_SHARE = 12
        const val NEWEST_AT_ONCE = 24L
        const val COINS_NANOS = 10 * 60_000_000_000L
        const val ROUND_NANOS = 20_000_000_000L
        /** A request to a drive costs about a second, whatever its size. */
        const val CHUNK = 16 shl 20
    }
}
