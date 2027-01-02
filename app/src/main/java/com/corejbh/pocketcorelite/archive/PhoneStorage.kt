package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.MutableByteSink
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.util.zip.CRC32

/** How the phone's share is kept. The defaults are meant for a budget of about 10 GB. */
data class PhonePlan(
    /** Recent blocks kept in Bitcoin's own format, for reorganizations and for peers. */
    val recentBlocks: Int = 1008,
    /**
     * A frame closes at this many bytes of blocks, or at [LeanFrame.MAX_BLOCKS]
     * blocks. Larger frames are a little smaller in total and slower to look into.
     */
    val frameBytes: Int = 6_000_000,
    /** Coins are written to disk after this many blocks. */
    val blocksPerFlush: Int = 144,
    val packBytes: Int = 64 shl 20,
    /** Room for remembering which addresses and keys the archive already holds. */
    val knownItemBytes: Long = 768L shl 20,
    /** Leave out files and text embedded in witness data. Then the blocks do not get their original bytes back. */
    val dropEmbeddedData: Boolean = false,
    /** Everything on the phone together stays below this. */
    val limitBytes: Long = 10_000_000_000,
    /** When room runs short, blocks are archived earlier, but these newest ones stay as they came. */
    val leastRecentBlocks: Int = 288,
    /** The archive files of this many newest blocks also stay on the phone, to be read without a connection. */
    val copiedBlocks: Int = 0,
    /** Kept free below the limit for what comes in before room is made again. */
    val spareBytes: Long = 100_000_000
)

/** Bytes on the phone, part by part. */
data class PhoneUse(
    val headers: Long,
    val coins: Long,
    val recent: Long,
    val knownItems: Long,
    /** The catalog and the archive files that are not in the chosen place yet. */
    val archive: Long,
    /** Archive files that are in the chosen place and are kept here as well. */
    val copies: Long
) {
    val total: Long get() = headers + coins + recent + knownItems + archive + copies
}

/** How the phone's share stands after [PhoneStorage.makeRoom]. */
data class PhoneState(
    val use: PhoneUse,
    val limitBytes: Long,
    /** False when another block would not fit. The node then waits; nothing is deleted to make it fit. */
    val accepting: Boolean,
    /** The first height whose block can be read without the chosen place. */
    val readableFrom: Long,
    /** Why archive files could not leave the phone, if they could not. */
    val problem: PlaceProblem?,
    val message: String?
)

/** A block was refused because the phone's share is used up. */
class PhoneFullException(message: String) : IOException(message)

/**
 * Everything a node keeps, split between the phone and an [ObjectStore].
 *
 * The caller validates blocks; this class stores them. New blocks arrive in
 * Bitcoin's wire format and stay in it while they are recent. When a block is
 * [PhonePlan.recentBlocks] deep it is encoded into the archive, decoded again and
 * compared, and only then removed. A reorganization is therefore handled with
 * plain blocks and never reaches the archive.
 */
class PhoneStorage(private val directory: File, store: ObjectStore, plan: PhonePlan = PhonePlan()) : Closeable {
    var plan = plan
        private set

    private val recentDirectory = File(directory, "recent")
    private val headersFile = File(directory, "headers.dat")
    private val coins = CoinTable(File(directory, "coins"))
    val archive = CloudArchive(File(directory, "archive"), store, plan.packBytes)
    // Kept with the catalog, because its numbers mean nothing without this very archive.
    private val known = KnownItems(File(directory, "archive/items.known"), plan.knownItemBytes)

    /** Height of the newest block, -1 when there is none. */
    var tip: Long = -1
        private set
    private var firstRecent = 0L
    private val recentSizes = HashMap<Long, Long>()
    private var recentBytes = 0L

    init {
        require(recentDirectory.isDirectory || recentDirectory.mkdirs()) { "cannot create $recentDirectory" }
        val heights = recentDirectory.list().orEmpty().filter { it.endsWith(".blk") }.map { it.removeSuffix(".blk").toLong() }.sorted()
        firstRecent = archive.nextHeight
        heights.filter { it < firstRecent }.forEach(::forget)
        tip = coins.height
        // Blocks after the last coin flush are applied again from their stored form.
        for (height in heights) if (height == tip + 1) apply(height, readRecent(height))
        heights.filter { it > tip }.forEach(::forget)
        for (height in firstRecent..tip) measure(height)
    }

    private fun blockFile(height: Long) = File(recentDirectory, "$height.blk")
    private fun undoFile(height: Long) = File(recentDirectory, "$height.undo")

    private fun measure(height: Long) {
        val size = blockFile(height).length() + undoFile(height).length()
        recentBytes += size - (recentSizes.put(height, size) ?: 0)
    }

    private fun forget(height: Long) {
        recentBytes -= recentSizes.remove(height) ?: 0
        blockFile(height).delete()
        undoFile(height).delete()
    }

    fun coin(txid: ByteArray, vout: Int): Coin? = coins.get(txid, vout)

    // --------------------------------------------------------------- the chain

    /**
     * Stores a validated block on top of the chain. Throws [PhoneFullException]
     * and changes nothing when it would not fit; [makeRoom] may help.
     */
    fun connect(block: Block) {
        val height = tip + 1
        if (isFull()) throw PhoneFullException("This phone's share for the chain is used up")
        if (height > 0) require(block.header.prevHash.contentEquals(headerHash(tip))) { "block does not follow the tip" }
        writeSafely(blockFile(height), block.serialize())
        apply(height, block)
        if (height - coins.height >= plan.blocksPerFlush) coins.flush(height)
    }

    private fun apply(height: Long, block: Block) {
        val undo = MutableByteSink(4096)
        block.transactions.forEachIndexed { index, tx ->
            val txid = tx.txid()
            if (index > 0) for (input in tx.inputs) {
                val coin = coins.spend(input.prevTxid, input.prevVout)
                    ?: throw IllegalStateException("block $height spends a coin that does not exist")
                writeCoin(undo, coin)
            }
            tx.outputs.forEachIndexed { vout, output ->
                if (height > 0 && canBeSpent(output)) coins.add(txid, vout, Coin(TxRef(height, index), index == 0, output))
            }
        }
        writeSafely(undoFile(height), undo.toByteArray())
        measure(height)
        RandomAccessFile(headersFile, "rw").use {
            it.seek(height * 80)
            it.write(block.header.serialize())
        }
        tip = height
    }

    /** Takes the newest block off again and returns it. Works for every block still kept raw. */
    fun disconnect(): Block {
        check(tip >= firstRecent && tip >= 0) { "block $tip is already archived" }
        val block = readRecent(tip)
        val spent = readUndo(tip)
        for (index in block.transactions.indices.reversed()) {
            val tx = block.transactions[index]
            val txid = tx.txid()
            tx.outputs.forEachIndexed { vout, output -> if (tip > 0 && canBeSpent(output)) coins.spend(txid, vout) }
            if (index > 0) tx.inputs.forEachIndexed { i, input -> coins.add(input.prevTxid, input.prevVout, spent[index][i]) }
        }
        // The table on disk may already hold this block, so the removal has to be on disk before the block goes.
        coins.flush(tip - 1)
        forget(tip)
        tip--
        RandomAccessFile(headersFile, "rw").use { it.setLength((tip + 1) * 80) }
        return block
    }

    /** Coins nobody can ever spend are not worth a place in the table. The genesis coin is one more. */
    private fun canBeSpent(output: TxOutput) =
        output.scriptPubKey.size <= 10_000 && (output.scriptPubKey.isEmpty() || output.scriptPubKey[0].toInt() != 0x6a)

    fun headerHash(height: Long): ByteArray = RandomAccessFile(headersFile, "r").use {
        it.seek(height * 80)
        com.corejbh.pocketcorelite.core.Hashes.doubleSha256(ByteArray(80).also(it::readFully))
    }

    fun recentBlock(height: Long): Block? = if (height in firstRecent..tip) readRecent(height) else null

    private fun readRecent(height: Long): Block = Block.parse(blockFile(height).readBytes())

    // -------------------------------------------------------------- archiving

    /**
     * Moves blocks that are no longer recent into the archive, a frame at a time,
     * and returns how many moved. Call [CloudArchive.upload] afterwards when there
     * is a connection.
     */
    fun archiveOldBlocks(maximumFrames: Int = Int.MAX_VALUE): Int = archive(maximumFrames, plan.recentBlocks)

    private fun archive(maximumFrames: Int, recentBlocks: Int): Int {
        var moved = 0
        var frames = 0
        while (frames < maximumFrames) {
            val heights = nextFrame(recentBlocks) ?: break
            // The archive must never be ahead of the coins, or a restart could not catch up.
            if (coins.height < heights.last) coins.flush(tip)
            val blocks = heights.map(::readRecent)
            val view = RecentView(heights.first, blocks, heights.map(::readUndo))
            val lean = blocks.map { if (plan.dropEmbeddedData) EmbeddedData.strip(it) else LeanBlock(it, emptyList()) }
            val frame = LeanFrame.encode(heights.first, lean, view, archive.shortItems, archive.longItems)
            verify(frame, lean, view)
            val short = archive.shortItems
            val long = archive.longItems
            val near = if (plan.copiedBlocks == 0) null else NearData.encode(blocks, view, view.used.map { Pair(it.key.bytes, it.value) })
            archive.append(frame, heights.first, blocks.size, blocks.sumOf { it.serialize().size.toLong() }, near)
            LeanFrame.newItems(frame, 20).forEachIndexed { i, item -> known.put(item, short + i) }
            LeanFrame.newItems(frame, 32).forEachIndexed { i, item -> known.put(item, long + i) }
            view.used.forEach { (item, number) -> known.put(item.bytes, number) }
            firstRecent = heights.last + 1
            heights.forEach(::forget)
            moved += blocks.size
            frames++
        }
        return moved
    }

    /** The next blocks that fill a frame, or null while too few are old enough. */
    private fun nextFrame(recentBlocks: Int): LongRange? {
        val oldest = tip - recentBlocks
        var bytes = 0L
        for (height in firstRecent..oldest) {
            bytes += blockFile(height).length()
            if (bytes >= plan.frameBytes || height - firstRecent + 1 == LeanFrame.MAX_BLOCKS.toLong()) return firstRecent..height
        }
        return null
    }

    /** Rebuilds the blocks from the frame, keys included, before the originals are given up. */
    private fun verify(frame: ByteArray, lean: List<LeanBlock>, view: RecentView) {
        LeanFrame.decode(frame, view::item).forEachIndexed { index, stored ->
            val rebuilt = Block(stored.header, stored.transactions.map { it.restore(view) })
            val same = rebuilt.serialize().contentEquals(lean[index].block.serialize()) && stored.cuts == lean[index].cuts
            check(same && lean[index].matchesHeader()) { "block ${stored.height} did not survive encoding; it stays as it is" }
        }
    }

    private class Bytes(val bytes: ByteArray) {
        override fun hashCode() = bytes.contentHashCode()
        override fun equals(other: Any?) = other is Bytes && other.bytes.contentEquals(bytes)
    }

    /** What encoding a few blocks needs to know, all of it from the blocks and their undo data. */
    private inner class RecentView(first: Long, blocks: List<Block>, undo: List<List<List<Coin>>>) : ChainView {
        private val refs = HashMap<Bytes, TxRef>()
        private val txids = HashMap<TxRef, ByteArray>()
        private val outputs = HashMap<Pair<TxRef, Int>, TxOutput>()
        val used = HashMap<Bytes, Long>()
        private val byNumber = HashMap<Pair<Long, Int>, ByteArray>()

        init {
            blocks.forEachIndexed { b, block ->
                block.transactions.forEachIndexed { index, tx ->
                    if (index > 0) tx.inputs.forEachIndexed { i, input ->
                        val coin = undo[b][index][i]
                        note(input.prevTxid, coin.ref)
                        outputs[Pair(coin.ref, input.prevVout)] = coin.output
                    }
                    note(tx.txid(), TxRef(first + b, index))
                }
            }
        }

        private fun note(txid: ByteArray, ref: TxRef) {
            refs[Bytes(txid)] = ref
            txids[ref] = txid
        }

        override fun find(txid: ByteArray) = refs[Bytes(txid)]
        override fun txid(ref: TxRef) = txids[ref] ?: throw ArchiveFormatException("unknown parent $ref")
        override fun output(ref: TxRef, vout: Int) = outputs[Pair(ref, vout)]

        override fun itemNumber(item: ByteArray): Long {
            val number = known.get(item)
            if (number >= 0) {
                used[Bytes(item)] = number
                byNumber[Pair(number, item.size)] = item
            }
            return number
        }

        override fun item(number: Long, size: Int) = byNumber[Pair(number, size)] ?: archive.item(number, size)
    }

    // ------------------------------------------------------------------- limit

    /** True when the next blocks, or rewriting a part of the coin table, could go over the limit. */
    private fun isFull(): Boolean {
        // One of the table's parts is written anew before the old one is deleted.
        val needed = coins.largestRewrite + plan.spareBytes
        return use().total + needed > plan.limitBytes || directory.usableSpace < needed
    }

    /**
     * Keeps the phone's share below [PhonePlan.limitBytes]. To be called after
     * blocks were connected, and again when the chosen place is reachable.
     *
     * In this order, and only as far as needed: blocks that are no longer recent
     * are archived, full archive files are uploaded, the oldest copies of files
     * that are safely uploaded are deleted, and recent blocks are archived early,
     * down to [PhonePlan.leastRecentBlocks]. What exists only here is never
     * deleted. When all that is not enough, [PhoneState.accepting] is false.
     */
    fun makeRoom(upload: Boolean = true): PhoneState {
        archiveOldBlocks()
        var trouble: IOException? = null
        fun send() {
            if (!upload || trouble != null) return
            try {
                archive.upload(keepFrom = tip - plan.copiedBlocks + 1)
            } catch (error: IOException) {
                trouble = error
            }
        }
        send()
        archive.dropCopiesBelow(tip - plan.copiedBlocks + 1)
        while (isFull()) {
            if (archive.dropOldestCopy()) continue
            if (archive(1, minOf(plan.recentBlocks, plan.leastRecentBlocks)) == 0) break
            send()
        }
        val full = isFull()
        return PhoneState(
            use(), plan.limitBytes, !full, minOf(firstRecent, archive.readableFrom),
            trouble?.let { (it as? PlaceException)?.problem ?: PlaceProblem.OFFLINE },
            when {
                full && trouble != null -> "No new blocks are taken: ${archive.waitingBytes / 1_000_000} MB wait to be moved off this phone. ${trouble!!.message}"
                full -> "No new blocks are taken: the limit for this phone is too small"
                else -> trouble?.message
            }
        )
    }

    /** Uses other limits from now on. What they ask for is done by the next [makeRoom]. */
    fun change(next: PhonePlan) {
        require(next.copy(
            limitBytes = plan.limitBytes, recentBlocks = plan.recentBlocks, leastRecentBlocks = plan.leastRecentBlocks,
            copiedBlocks = plan.copiedBlocks, spareBytes = plan.spareBytes
        ) == plan) { "only limits can change while the storage is open" }
        plan = next
    }

    // ------------------------------------------------------------------- files

    private fun writeSafely(file: File, bytes: ByteArray) {
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use {
            it.write(bytes)
            it.fd.sync()
        }
        check(temporary.renameTo(file)) { "cannot write $file" }
    }

    private fun writeCoin(out: MutableByteSink, coin: Coin) {
        out.writeCompactSize(coin.ref.height)
        out.writeCompactSize(coin.ref.txIndex * 2L + (if (coin.coinbase) 1 else 0))
        out.writeCompactSize(coin.output.value)
        out.writeCompactSize(coin.output.scriptPubKey.size.toLong())
        out.write(coin.output.scriptPubKey)
    }

    /** The coins a block spent, by transaction and input. */
    private fun readUndo(height: Long): List<List<Coin>> {
        val cursor = ByteCursor(undoFile(height).readBytes())
        return readRecent(height).transactions.mapIndexed { index, tx ->
            if (index == 0) emptyList() else tx.inputs.map {
                val made = cursor.readCompactSize()
                val place = cursor.readCompactSize()
                val value = cursor.readCompactSize()
                val script = cursor.readBytes(cursor.readCount())
                Coin(TxRef(made, (place / 2).toInt()), place % 2 == 1L, TxOutput(value, script))
            }
        }
    }

    fun use() = PhoneUse(
        headers = headersFile.length(),
        coins = coins.bytesOnDisk,
        recent = recentBytes,
        knownItems = known.bytesOnDisk,
        archive = archive.localBytes - archive.copyBytes,
        copies = archive.copyBytes
    )

    /** Writes the coins, so that opening again starts at the tip. */
    fun flush() = coins.flush(tip)

    override fun close() {
        flush()
        coins.close()
        known.close()
    }
}

/**
 * Remembers the numbers of items the archive holds, in a file of fixed size.
 *
 * It is a cache: forgetting an item means the archive stores it a second time.
 * When a bucket is full the item that was used longest ago makes room. Entries
 * hold a 64-bit keyed hash, so a wrong answer is about as likely as guessing the key.
 *
 * A wrong number would put a wrong address into the archive, so every bucket has a
 * checksum. One that was only half written when the power went counts as empty.
 */
internal class KnownItems(file: File, bytes: Long) : Closeable {
    private val source = RandomAccessFile(file, "rw")
    private val buckets: Long
    private val maps: List<ByteBuffer>
    private val k0: Long
    private val k1: Long

    init {
        val wanted = maxOf(1, bytes / BUCKET)
        if (source.length() < HEADER + BUCKET) {
            val random = SecureRandom()
            source.setLength(HEADER + wanted * BUCKET)
            source.seek(0)
            source.writeLong(wanted)
            source.writeLong(random.nextLong())
            source.writeLong(random.nextLong())
        }
        source.seek(0)
        buckets = source.readLong()
        k0 = source.readLong()
        k1 = source.readLong()
        maps = (0..(buckets - 1) / PER_MAP).map { part ->
            val count = minOf(PER_MAP, buckets - part * PER_MAP)
            source.channel.map(FileChannel.MapMode.READ_WRITE, HEADER + part * PER_MAP * BUCKET, count * BUCKET)
        }
    }

    val bytesOnDisk: Long get() = HEADER + buckets * BUCKET

    private inline fun <T> bucket(item: ByteArray, body: (ByteBuffer, Int, Long) -> T): T {
        val hash = SipHash.hash(k0, k1, item)
        val bucket = java.lang.Long.remainderUnsigned(SipHash.hash(k1, k0, item), buckets)
        // Zero marks an empty place.
        return body(maps[(bucket / PER_MAP).toInt()], ((bucket % PER_MAP) * BUCKET).toInt(), if (hash == 0L) 1 else hash)
    }

    fun get(item: ByteArray): Long = bucket(item) { map, at, hash ->
        for (slot in 0 until SLOTS) if (map.getLong(at + slot * ENTRY) == hash) {
            return@bucket if (isGood(map, at)) number(map, at + slot * ENTRY) else -1L
        }
        -1L
    }

    /** Remembers the item as the most recently used one. */
    fun put(item: ByteArray, number: Long) = bucket(item) { map, at, hash ->
        // Worked out here and then written at once, so that the file never shows a step in between.
        val row = ByteArray(SUM)
        read(map, at, row)
        if (map.getLong(at) == 0L || sum(row) != map.getInt(at + SUM)) row.fill(0)
        val bucket = ByteBuffer.wrap(row)
        var end = SLOTS - 1
        for (slot in 0 until SLOTS) {
            val found = bucket.getLong(slot * ENTRY)
            if (found == hash || found == 0L) {
                end = slot
                break
            }
        }
        System.arraycopy(row, 0, row, ENTRY, end * ENTRY)
        bucket.putLong(0, hash)
        bucket.putInt(8, number.toInt())
        bucket.put(12, (number ushr 32).toByte())
        map.position(at)
        map.put(row)
        map.putInt(at + SUM, sum(row))
        Unit
    }

    private fun sum(row: ByteArray) = CRC32().also { it.update(row) }.value.toInt()

    private fun isGood(map: ByteBuffer, at: Int): Boolean {
        if (map.getLong(at) == 0L) return false
        val row = ByteArray(SUM)
        read(map, at, row)
        return sum(row) == map.getInt(at + SUM)
    }

    private fun read(map: ByteBuffer, at: Int, row: ByteArray) {
        map.position(at)
        map.get(row)
    }

    private fun number(map: ByteBuffer, at: Int): Long =
        (map.getInt(at + 8).toLong() and 0xffffffffL) or ((map.get(at + 12).toLong() and 0xff) shl 32)

    override fun close() = source.close()

    private companion object {
        const val SLOTS = 9
        const val ENTRY = 13
        /** Where the checksum stands. */
        const val SUM = SLOTS * ENTRY
        /** A power of two, so that a bucket is always inside one page of the disk. */
        const val BUCKET = 128L
        const val HEADER = 4096L
        const val PER_MAP = 1L shl 23
    }
}
