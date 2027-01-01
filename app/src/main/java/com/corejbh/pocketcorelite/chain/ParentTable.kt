package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.SipHash
import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.MutableByteSink
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.util.zip.CRC32

/**
 * Where a transaction stands inside its block.
 *
 * The archive names a parent by height, index and output. Core's undo data gives
 * the height of every coin a block spends, its amount and its script, but not the
 * index. This table has it, for every transaction that still has an unspent
 * output: a few bytes each, because Core keeps the rest already.
 *
 * Entries lie by height. In each block a transaction is known by the first bytes
 * of a keyed hash of its txid, as many as it takes to tell it from the others that
 * are left there. That is enough, because only parents that exist are looked up.
 * The key is random, so nobody can make two txids that are taken for each other.
 *
 * Every frame first goes to a log, which is on the disk before the frame is in the
 * catalog; [open] drops what the catalog does not confirm. Now and then the log is
 * worked into the files, one file of [SPAN] blocks at a time. Each file says up to
 * which height it knows, so it does not matter where that is interrupted.
 */
class ParentTable(private val directory: File) : Closeable {
    /** A block's transactions: txids in order, and how many spendable outputs each has. */
    class Added(val txids: List<ByteArray>, val outputs: IntArray)

    /** A block that is in no file yet, sorted by [prints]. */
    private class Fresh(val prints: LongArray, val indexes: IntArray, val left: IntArray) {
        fun find(print: Long): Int {
            var low = 0
            var high = prints.size - 1
            while (low <= high) {
                val middle = (low + high) ushr 1
                val order = java.lang.Long.compareUnsigned(prints[middle], print)
                if (order == 0) return indexes[middle]
                if (order < 0) low = middle + 1 else high = middle - 1
            }
            return -1
        }
    }

    private class Shard(val number: Int) {
        var file: ByteBuffer? = null
        var bytes = 0L
        /** The last height whose frame is worked into the file. */
        var through = -1L
        /** Spent outputs not worked in: height in the shard and index, packed. */
        var spent = IntArray(0)
        var spentCount = 0

        fun spend(slot: Int) {
            if (spentCount == spent.size) spent = spent.copyOf(maxOf(64, spentCount * 2))
            spent[spentCount++] = slot
        }
    }

    private val shards = ArrayList<Shard>()
    private val fresh = HashMap<Long, Fresh>()
    private val logFile = File(directory, "parents.log")
    private val log: RandomAccessFile
    private val k0: Long
    private val k1: Long
    private var freshEntries = 0
    private var spentPending = 0

    /** The last height the table knows, -1 when empty. */
    var through = -1L
        private set

    val bytesOnDisk: Long get() = shards.sumOf { it.bytes } + log.length()
    val entries: Long get() = shards.sumOf { s -> s.file?.let { b -> (0 until SPAN).sumOf { count(b, it).toLong() } } ?: 0L } + freshEntries

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        directory.listFiles { file -> file.name.endsWith(".tmp") }?.forEach { it.delete() }
        val files = directory.listFiles { file -> file.name.matches(NAME) }.orEmpty().associateBy { it.name.substring(8, 13).toInt() }
        for (number in 0..(files.keys.maxOrNull() ?: -1)) shard(number).also { s -> files[number]?.let { load(s, it) } }
        log = RandomAccessFile(logFile, "rw")
        val key = File(directory, "parents.key")
        if (!key.isFile) {
            check(shards.isEmpty() && log.length() == 0L) { "the key of the parent table is missing" }
            val temporary = File(directory, "parents.key.tmp")
            FileOutputStream(temporary).use {
                it.write(ByteArray(16).also(SecureRandom()::nextBytes))
                it.fd.sync()
            }
            check(temporary.renameTo(key)) { "cannot write $key" }
        }
        val bytes = ByteBuffer.wrap(key.readBytes())
        k0 = bytes.long
        k1 = bytes.long
    }

    private fun print(txid: ByteArray): Long = SipHash.hash(k0, k1, txid)

    private fun shard(number: Int): Shard {
        while (shards.size <= number) shards.add(Shard(shards.size))
        return shards[number]
    }

    private fun file(number: Int) = File(directory, "parents-%05d".format(number))

    private fun load(shard: Shard, file: File) {
        RandomAccessFile(file, "r").use { source ->
            val map = source.channel.map(FileChannel.MapMode.READ_ONLY, 0, source.length())
            if (map.capacity() < HEADER || map.getInt(0) != MAGIC) throw ArchiveFormatException("${file.name} is damaged")
            shard.file = map
            shard.bytes = source.length()
            shard.through = map.getLong(4)
        }
    }

    /**
     * Reads the log up to [confirmed], the last height in the catalog, and cuts off
     * the rest. Returns the last height the table knows then. It is never below
     * [confirmed], unless the table was lost.
     */
    fun open(confirmed: Long): Long {
        check(through == -1L && fresh.isEmpty())
        through = shards.maxOfOrNull { it.through } ?: -1
        check(through <= confirmed) { "the parent table is ahead of the archive" }
        var at = 0L
        val length = log.length()
        while (at + 8 <= length) {
            log.seek(at)
            val size = log.readInt()
            val sum = log.readInt()
            if (size <= 0 || at + 8 + size > length) break
            val bytes = ByteArray(size).also(log::readFully)
            if (crc(bytes) != sum) break
            val record = Record.parse(bytes)
            if (record.last > confirmed) break
            apply(record)
            at += 8 + size
        }
        if (at < length) log.setLength(at)
        return through
    }

    /** Index of the transaction in the block at [height], or -1. */
    fun find(height: Long, txid: ByteArray): Int {
        fresh[height]?.let { return it.find(print(txid)) }
        val map = shards.getOrNull((height / SPAN).toInt())?.file ?: return -1
        val slot = (height % SPAN).toInt()
        val count = count(map, slot)
        if (count == 0) return -1
        val width = width(map, slot)
        val start = start(map, slot)
        val wanted = print(txid) ushr (64 - 8 * width)
        var low = 0
        var high = count - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val here = printAt(map, start, width, middle)
            val order = java.lang.Long.compareUnsigned(here, wanted)
            if (order == 0) return indexAt(map, start + count * width, middle)
            if (order < 0) low = middle + 1 else high = middle - 1
        }
        return -1
    }

    /**
     * Adds the blocks of one frame, which follow [through], and takes off what they
     * spent in older ones: pairs of height and index, one for each output. On the
     * disk when this returns. [tidy] has to wait until the catalog has the frame.
     */
    fun add(first: Long, blocks: List<Added>, spent: List<Pair<Long, Int>>) {
        require(first == through + 1) { "expected height ${through + 1}, got $first" }
        val record = Record(first, blocks.map { block ->
            val kept = block.outputs.indices.filter { block.outputs[it] > 0 }
            Triple(LongArray(kept.size) { print(block.txids[kept[it]]) }, kept.toIntArray(), IntArray(kept.size) { block.outputs[kept[it]] })
        }, spent)
        val bytes = record.serialize()
        log.seek(log.length())
        log.write(ByteBuffer.allocate(8 + bytes.size).putInt(bytes.size).putInt(crc(bytes)).put(bytes).array())
        log.fd.sync()
        apply(record)
    }

    private fun apply(record: Record) {
        record.blocks.forEachIndexed { at, (prints, indexes, left) ->
            val height = record.first + at
            if (height <= shard((height / SPAN).toInt()).through) return@forEachIndexed
            val order = prints.indices.sortedWith { a, b -> java.lang.Long.compareUnsigned(prints[a], prints[b]) }
            for (i in 1 until order.size) check(prints[order[i]] != prints[order[i - 1]]) { "two transactions of block $height look the same" }
            fresh[height] = Fresh(
                LongArray(order.size) { prints[order[it]] }, IntArray(order.size) { indexes[order[it]] }, IntArray(order.size) { left[order[it]] }
            )
            freshEntries += order.size
        }
        for ((height, index) in record.spent) {
            val shard = shard((height / SPAN).toInt())
            if (record.last <= shard.through) continue
            val block = fresh[height]
            if (block != null) {
                val at = block.indexes.indexOf(index)
                if (at >= 0) block.left[at]--
            } else {
                shard.spend((height % SPAN).toInt() shl INDEX_BITS or index)
                spentPending++
            }
        }
        through = maxOf(through, record.last)
    }

    /** Keeps the log and the memory small. Only to be called while the catalog is as far as this table. */
    fun tidy() {
        if (spentPending >= MOST_SPENT || log.length() >= MOST_LOG) return flush()
        // New blocks are worked in on their own, because that touches the last files only.
        if (freshEntries >= MOST_FRESH) fresh.keys.map { (it / SPAN).toInt() }.distinct().sorted().forEach { rewrite(shard(it)) }
    }

    /** Works everything into the files and empties the log. */
    fun flush() {
        for (shard in shards) if (shard.spentCount > 0 || fresh.keys.any { (it / SPAN).toInt() == shard.number }) rewrite(shard)
        log.setLength(0)
        log.fd.sync()
    }

    private fun rewrite(shard: Shard) {
        val spent = shard.spent.copyOf(shard.spentCount).also { it.sort() }
        val old = shard.file
        val body = MutableByteSink(maxOf(1 shl 12, old?.capacity() ?: 0))
        val table = ByteBuffer.allocate(SPAN * 8)
        var from = 0
        for (slot in 0 until SPAN) {
            val height = shard.number.toLong() * SPAN + slot
            var to = from
            while (to < spent.size && spent[to] ushr INDEX_BITS == slot) to++
            val new = fresh[height]
            val prints: LongArray
            val indexes: IntArray
            val left: IntArray
            var wide = 8
            if (new != null) {
                prints = new.prints
                indexes = new.indexes
                left = new.left
            } else if (old != null && count(old, slot) > 0) {
                val count = count(old, slot)
                wide = width(old, slot)
                val start = start(old, slot)
                prints = LongArray(count) { printAt(old, start, wide, it) shl (64 - 8 * wide) }
                indexes = IntArray(count) { indexAt(old, start + count * wide, it) }
                left = leftAt(old, start + count * (wide + 3), count)
            } else {
                from = to
                continue
            }
            if (to > from) {
                val at = HashMap<Int, Int>(indexes.size * 2)
                indexes.forEachIndexed { i, index -> at[index] = i }
                for (i in from until to) at[spent[i] and INDEX_MASK]?.let { left[it]-- }
            }
            from = to
            val kept = indexes.indices.filter { left[it] > 0 }
            if (kept.isEmpty()) continue
            val width = widthFor(prints, kept, wide)
            table.putInt(slot * 8, body.size)
            table.putInt(slot * 8 + 4, kept.size shl 4 or width)
            for (i in kept) for (b in 0 until width) body.writeByte((prints[i] ushr (56 - 8 * b)).toInt())
            for (i in kept) for (b in 2 downTo 0) body.writeByte(indexes[i] ushr (8 * b))
            for (i in kept) body.writeByte(minOf(left[i], 255))
            for (i in kept) if (left[i] >= 255) body.writeIntLe(left[i])
        }
        val target = file(shard.number)
        val temporary = File(target.path + ".tmp")
        FileOutputStream(temporary).use {
            it.write(ByteBuffer.allocate(HEADER - SPAN * 8).putInt(MAGIC).putLong(through).putInt(0).array())
            it.write(table.array())
            it.write(body.toByteArray())
            it.fd.sync()
        }
        check(temporary.renameTo(target)) { "cannot replace $target" }
        spentPending -= shard.spentCount
        shard.spent = IntArray(0)
        shard.spentCount = 0
        for (slot in 0 until SPAN) fresh.remove(shard.number.toLong() * SPAN + slot)?.let { freshEntries -= it.indexes.size }
        load(shard, target)
    }

    /** The fewest bytes that tell all of these apart. They are sorted, so neighbours are enough. */
    private fun widthFor(prints: LongArray, kept: List<Int>, most: Int): Int {
        for (width in 2 until most) {
            val shift = 64 - 8 * width
            if ((1 until kept.size).none { prints[kept[it]] ushr shift == prints[kept[it - 1]] ushr shift }) return width
        }
        return most
    }

    override fun close() = log.close()

    private class Record(val first: Long, val blocks: List<Triple<LongArray, IntArray, IntArray>>, val spent: List<Pair<Long, Int>>) {
        val last: Long get() = first + blocks.size - 1

        fun serialize(): ByteArray {
            val out = MutableByteSink(1 shl 16)
            out.writeCompactSize(first)
            out.writeCompactSize(blocks.size.toLong())
            for ((prints, indexes, left) in blocks) {
                out.writeCompactSize(prints.size.toLong())
                var last = -1
                for (i in prints.indices) {
                    out.writeLongLe(prints[i])
                    out.writeCompactSize((indexes[i] - last - 1).toLong())
                    out.writeCompactSize(left[i].toLong())
                    last = indexes[i]
                }
            }
            out.writeCompactSize(spent.size.toLong())
            for ((height, index) in spent) {
                out.writeCompactSize(height)
                out.writeCompactSize(index.toLong())
            }
            return out.toByteArray()
        }

        companion object {
            fun parse(bytes: ByteArray): Record {
                val cursor = ByteCursor(bytes)
                val first = cursor.readCompactSize()
                val blocks = List(cursor.readCount()) {
                    val count = cursor.readCount()
                    val prints = LongArray(count)
                    val indexes = IntArray(count)
                    val left = IntArray(count)
                    var last = -1
                    for (i in 0 until count) {
                        prints[i] = cursor.readLongLe()
                        indexes[i] = last + 1 + cursor.readCompactSize().toInt()
                        left[i] = cursor.readCompactSize().toInt()
                        last = indexes[i]
                    }
                    Triple(prints, indexes, left)
                }
                return Record(first, blocks, List(cursor.readCount()) { Pair(cursor.readCompactSize(), cursor.readCompactSize().toInt()) })
            }
        }
    }

    private companion object {
        const val SPAN = 1024
        const val MAGIC = 0x50415231
        const val HEADER = 16 + SPAN * 8
        /** A block of 4 MB cannot hold more transactions than this. */
        const val INDEX_BITS = 20
        const val INDEX_MASK = (1 shl INDEX_BITS) - 1
        const val MOST_SPENT = 6_000_000
        const val MOST_FRESH = 1_200_000
        const val MOST_LOG = 192L shl 20
        val NAME = Regex("parents-[0-9]{5}")

        fun count(map: ByteBuffer, slot: Int) = map.getInt(16 + slot * 8 + 4) ushr 4
        fun width(map: ByteBuffer, slot: Int) = map.getInt(16 + slot * 8 + 4) and 15
        fun start(map: ByteBuffer, slot: Int) = HEADER + map.getInt(16 + slot * 8)

        fun printAt(map: ByteBuffer, start: Int, width: Int, at: Int): Long {
            var value = 0L
            for (i in 0 until width) value = (value shl 8) or (map.get(start + at * width + i).toLong() and 0xff)
            return value
        }

        fun indexAt(map: ByteBuffer, start: Int, at: Int): Int = ((map.get(start + at * 3).toInt() and 0xff) shl 16) or
            ((map.get(start + at * 3 + 1).toInt() and 0xff) shl 8) or (map.get(start + at * 3 + 2).toInt() and 0xff)

        fun leftAt(map: ByteBuffer, start: Int, count: Int): IntArray {
            var more = start + count
            return IntArray(count) {
                val value = map.get(start + it).toInt() and 0xff
                if (value < 255) value else Integer.reverseBytes(map.getInt(more)).also { more += 4 }
            }
        }

        fun crc(bytes: ByteArray) = CRC32().also { it.update(bytes) }.value.toInt()
    }
}
