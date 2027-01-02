package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.SecureRandom

/** An unspent output, with the place its transaction has in the chain. */
data class Coin(val ref: TxRef, val coinbase: Boolean, val output: TxOutput)

/**
 * The unspent outputs, on disk, small enough for a phone.
 *
 * A coin is found by a 64-bit keyed hash of its txid instead of the txid. The key
 * is random and never leaves the device, so nobody can prepare a txid that
 * collides with somebody's coin. Two real coins that collide anyway (expected
 * about 0.001 times in the whole set) stop the table with an error rather than
 * being mixed up; building it again draws a new key.
 * The coin also keeps its place in the chain, which is what lets the archive
 * write a reference where the block has a txid.
 *
 * On disk the set is split by key into [SHARDS] parts, each a few sorted,
 * immutable runs. Changes collect in memory; [flush] writes them as new runs, and
 * a part whose newer runs grow too large is merged. Merging one part at a time
 * keeps the extra room it needs small. A flush is atomic: the manifest names the
 * runs that count, and it is replaced last.
 */
class CoinTable(private val directory: File) : Closeable {
    private class Key(val hash: Long, val vout: Int) : Comparable<Key> {
        override fun hashCode() = (hash xor (hash ushr 32)).toInt() * 31 + vout
        override fun equals(other: Any?) = other is Key && other.hash == hash && other.vout == vout
        override fun compareTo(other: Key): Int {
            val order = java.lang.Long.compareUnsigned(hash, other.hash)
            return if (order != 0) order else Integer.compareUnsigned(vout, other.vout)
        }
    }

    private class Entry(val key: Key, val coin: Coin?)

    private val manifest = File(directory, "coins.manifest")
    private val pending = HashMap<Key, Coin?>()
    private val shards = List(SHARDS) { ArrayList<Run>() }
    private var nextRun = 0
    private val k0: Long
    private val k1: Long

    /** The height the table on disk stands at, -1 for an empty one. */
    var height: Long = -1
        private set
    var count: Long = 0
        private set
    private var liveCount: Long = 0

    val pendingChanges: Int get() = pending.size
    /** The most that merging one part needs on top of [bytesOnDisk]. */
    val largestRewrite: Long get() = shards.maxOf { runs -> runs.sumOf { it.file.length() } }

    val bytesOnDisk: Long get() = shards.sumOf { runs -> runs.sumOf { it.file.length() } } + manifest.length()

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        if (manifest.isFile) {
            DataInputStream(manifest.inputStream().buffered()).use { input ->
                if (input.readInt() != MANIFEST_MAGIC) throw ArchiveFormatException("not a coin table")
                k0 = input.readLong()
                k1 = input.readLong()
                height = input.readLong()
                count = input.readLong()
                nextRun = input.readInt()
                for (runs in shards) repeat(input.readInt()) { runs.add(Run(runFile(input.readInt()))) }
            }
            liveCount = count
        } else {
            val random = SecureRandom()
            k0 = random.nextLong()
            k1 = random.nextLong()
        }
        val live = shards.flatten().map { it.file.name }.toSet()
        directory.listFiles { file -> file.name.endsWith(".run") && file.name !in live }?.forEach { it.delete() }
    }

    private fun runFile(number: Int) = File(directory, "coins.$number.run")

    private fun shardOf(hash: Long) = (hash ushr (64 - SHARD_BITS)).toInt()

    private fun key(txid: ByteArray, vout: Int) = Key(SipHash.hash(k0, k1, txid), vout)

    fun get(txid: ByteArray, vout: Int): Coin? = lookup(key(txid, vout))

    private fun lookup(key: Key): Coin? {
        if (pending.containsKey(key)) return pending[key]
        val runs = shards[shardOf(key.hash)]
        for (index in runs.indices.reversed()) {
            val entry = runs[index].find(key)
            if (entry != null) return entry.coin
        }
        return null
    }

    fun add(txid: ByteArray, vout: Int, coin: Coin) {
        val key = key(txid, vout)
        // Two early coinbases exist twice; the later one replaces the earlier, as in Core.
        // Any other repeat is a key collision, and merging runs finds it.
        val replaces = coin.coinbase && lookup(key) != null
        check(coin.coinbase || pending[key] == null) { COLLISION }
        pending[key] = coin
        if (!replaces) count++
    }

    /** Takes the coin out and returns it, or returns null when there is none to spend. */
    fun spend(txid: ByteArray, vout: Int): Coin? {
        val key = key(txid, vout)
        val coin = lookup(key) ?: return null
        pending[key] = null
        count--
        return coin
    }

    /** Makes every change so far durable and records that the table now stands at [tip]. */
    fun flush(tip: Long) {
        val changes = pending.entries.map { Entry(it.key, it.value) }.groupBy { shardOf(it.key.hash) }
        for ((shard, entries) in changes) {
            val kept = if (shards[shard].isEmpty()) entries.filter { it.coin != null } else entries
            if (kept.isNotEmpty()) shards[shard].add(write(kept.sortedBy { it.key }.iterator()))
        }
        height = tip
        liveCount = count
        commit()
        pending.clear()
        for (runs in shards) {
            // Newer runs together stay below a fixed share of the run under them.
            var from = runs.size - 1
            var newer = if (from >= 0) runs[from].file.length() else 0
            while (from > 0 && runs[from - 1].file.length() < MERGE_RATIO * newer) newer += runs[--from].file.length()
            if (from < runs.size - 1) merge(runs, from)
        }
    }

    /** Merges every part into one run, the smallest form. */
    fun compact(tip: Long) {
        flush(tip)
        for (runs in shards) if (runs.size > 1) merge(runs, 0)
    }

    private fun merge(runs: ArrayList<Run>, from: Int) {
        val sources = runs.subList(from, runs.size).toList()
        val result = write(MergedEntries(sources.map { it.entries() }, dropSpent = from == 0))
        while (runs.size > from) runs.removeAt(runs.size - 1)
        runs.add(result)
        commit()
        sources.forEach {
            it.close()
            it.file.delete()
        }
    }

    private fun commit() {
        val temporary = File(directory, "coins.manifest.tmp")
        FileOutputStream(temporary).use { file ->
            val out = DataOutputStream(BufferedOutputStream(file))
            out.writeInt(MANIFEST_MAGIC)
            out.writeLong(k0)
            out.writeLong(k1)
            out.writeLong(height)
            out.writeLong(liveCount)
            out.writeInt(nextRun)
            for (runs in shards) {
                out.writeInt(runs.size)
                runs.forEach { out.writeInt(it.number) }
            }
            out.flush()
            file.fd.sync()
        }
        check(temporary.renameTo(manifest)) { "cannot replace the coin manifest" }
    }

    /** Forgets every change since the last [flush]. */
    fun rollback() {
        pending.clear()
        count = liveCount
    }

    private fun write(entries: Iterator<Entry>): Run {
        val file = runFile(nextRun++)
        val index = ArrayList<Long>()
        val starts = ArrayList<Long>()
        FileOutputStream(file).use { stream ->
            val out = DataOutputStream(BufferedOutputStream(stream, 1 shl 16))
            var position = 0L
            val group = ArrayList<Entry>(GROUP)
            fun close() {
                if (group.isEmpty()) return
                index.add(group[0].key.hash)
                starts.add(position)
                val bytes = CoinGroup.encode(group.map { CoinGroup.Row(it.key.hash, it.key.vout, it.coin) })
                out.write(bytes)
                position += bytes.size
                group.clear()
            }
            for (entry in entries) {
                // Outputs of one transaction stay together, so a lookup reads one group.
                if (group.size >= GROUP && group.last().key.hash != entry.key.hash) close()
                group.add(entry)
            }
            close()
            for (i in index.indices) {
                out.writeLong(index[i])
                out.writeInt((starts.getOrElse(i + 1) { position } - starts[i]).toInt())
            }
            out.writeLong(position)
            out.writeInt(index.size)
            out.writeInt(RUN_MAGIC)
            out.flush()
            stream.fd.sync()
        }
        return Run(file)
    }

    private class Run(val file: File) : Closeable {
        val number = file.name.split('.')[1].toInt()
        private val source = RandomAccessFile(file, "r")
        private val first: LongArray
        private val start: LongArray

        init {
            val length = source.length()
            source.seek(length - 16)
            val end = source.readLong()
            val groups = source.readInt()
            if (source.readInt() != RUN_MAGIC || end + groups * 12L + 16 != length) {
                throw ArchiveFormatException("coin run ${file.name} is damaged")
            }
            val table = ByteArray(groups * 12)
            source.seek(end)
            source.readFully(table)
            val input = DataInputStream(table.inputStream())
            first = LongArray(groups)
            start = LongArray(groups + 1)
            for (i in 0 until groups) {
                first[i] = input.readLong()
                start[i + 1] = start[i] + input.readInt()
            }
        }

        fun find(key: Key): Entry? {
            var low = 0
            var high = first.size - 1
            while (low <= high) {
                val middle = (low + high) ushr 1
                if (java.lang.Long.compareUnsigned(first[middle], key.hash) <= 0) low = middle + 1 else high = middle - 1
            }
            if (high < 0) return null
            return CoinGroup.find(read(high), key.hash, key.vout)?.let { Entry(key, it.coin) }
        }

        @Synchronized
        private fun read(group: Int): ByteArray {
            val bytes = ByteArray((start[group + 1] - start[group]).toInt())
            source.seek(start[group])
            source.readFully(bytes)
            return bytes
        }

        fun entries(): Iterator<Entry> = iterator {
            for (group in first.indices) {
                for (row in CoinGroup.decode(read(group))) yield(Entry(Key(row.hash, row.vout), row.coin))
            }
        }

        override fun close() = source.close()
    }

    /** Newest value for each key, across runs ordered oldest to newest. */
    private class MergedEntries(sources: List<Iterator<Entry>>, private val dropSpent: Boolean) : Iterator<Entry> {
        private val iterators = sources
        private val heads = Array(sources.size) { sources[it].takeIf { s -> s.hasNext() }?.next() }
        private var upcoming: Entry? = advance()

        private fun advance(): Entry? {
            while (true) {
                var best: Entry? = null
                for (head in heads) if (head != null && (best == null || head.key <= best.key)) best = head
                if (best == null) return null
                for (i in heads.indices) {
                    val head = heads[i]
                    if (head?.key != best.key) continue
                    if (head !== best && head.coin != null && best.coin != null) check(best.coin.coinbase || same(head.coin, best.coin)) { COLLISION }
                    heads[i] = if (iterators[i].hasNext()) iterators[i].next() else null
                }
                if (best.coin != null || !dropSpent) return best
            }
        }

        /** A coin that a reorganization removed and brought back. */
        private fun same(a: Coin, b: Coin) =
            a.output.value == b.output.value && a.output.scriptPubKey.contentEquals(b.output.scriptPubKey)

        override fun hasNext() = upcoming != null
        override fun next(): Entry = upcoming!!.also { upcoming = advance() }
    }

    override fun close() = shards.forEach { runs -> runs.forEach { it.close() } }

    companion object {
        private const val COLLISION = "two coins share a key; the table has to be built again"
        private const val GROUP = 64
        private const val SHARD_BITS = 4
        private const val SHARDS = 1 shl SHARD_BITS
        private const val MERGE_RATIO = 6
        private const val MANIFEST_MAGIC = 0x504c434d
        private const val RUN_MAGIC = 0x504c4352
    }
}

/** The bit layout of a group of coins sorted by key. */
internal object CoinGroup {
    class Row(val hash: Long, val vout: Int, val coin: Coin?)

    fun encode(rows: List<Row>): ByteArray {
        val out = BitWriter()
        out.number(rows.size.toLong())
        // The spacing of keys sets how many of their low bits are worth storing plainly.
        val span = rows.last().hash - rows.first().hash
        val average = java.lang.Long.divideUnsigned(span, rows.size.toLong())
        val plain = maxOf(0, 63 - java.lang.Long.numberOfLeadingZeros(average or 1))
        out.bits(plain.toLong(), 6)
        out.bits(rows[0].hash, 64)
        val lowHeight = rows.minOf { it.coin?.ref?.height ?: Long.MAX_VALUE }
        val highHeight = rows.maxOf { it.coin?.ref?.height ?: 0 }
        val heightBits = if (lowHeight > highHeight) 0 else 64 - java.lang.Long.numberOfLeadingZeros(highHeight - lowHeight)
        out.bits(heightBits.toLong(), 6)
        out.number(if (lowHeight > highHeight) 0 else lowHeight)
        rows.forEachIndexed { index, row ->
            val sameTx = index > 0 && rows[index - 1].hash == row.hash
            if (index > 0) {
                out.bits(if (sameTx) 1 else 0, 1)
                if (!sameTx) {
                    val gap = row.hash - rows[index - 1].hash
                    out.unary((gap ushr plain).toInt())
                    out.bits(gap, plain)
                }
            }
            out.number(if (sameTx) (row.vout - rows[index - 1].vout - 1).toLong() and MASK else row.vout.toLong() and MASK)
            val coin = row.coin
            out.bits(if (coin == null) 0 else 1, 1)
            if (coin == null) return@forEachIndexed
            val before = if (sameTx) rows[index - 1].coin else null
            if (before == null) {
                out.bits(coin.ref.height - lowHeight, heightBits)
                out.bits(if (coin.coinbase) 1 else 0, 1)
                if (!coin.coinbase) out.number(coin.ref.txIndex.toLong())
            }
            amount(out, coin.output.value)
            script(out, coin.output.scriptPubKey)
        }
        return out.finish()
    }

    fun decode(bytes: ByteArray): List<Row> = ArrayList<Row>().also { rows -> walk(bytes) { rows.add(it); true } }

    fun find(bytes: ByteArray, hash: Long, vout: Int): Row? {
        var found: Row? = null
        walk(bytes) { row ->
            if (row.hash == hash && row.vout == vout) found = row
            found == null && java.lang.Long.compareUnsigned(row.hash, hash) <= 0
        }
        return found
    }

    private inline fun walk(bytes: ByteArray, visit: (Row) -> Boolean) {
        val input = BitReader(bytes)
        val count = input.number().toInt()
        val plain = input.bits(6).toInt()
        var hash = input.bits(64)
        val heightBits = input.bits(6).toInt()
        val lowHeight = input.number()
        var previous: Row? = null
        for (index in 0 until count) {
            var sameTx = false
            if (index > 0) {
                sameTx = input.bits(1) == 1L
                if (!sameTx) hash += (input.unary().toLong() shl plain) or input.bits(plain)
            }
            val number = input.number().toInt()
            val vout = if (sameTx) previous!!.vout + 1 + number else number
            var coin: Coin? = null
            if (input.bits(1) == 1L) {
                val before = if (sameTx) previous!!.coin else null
                val ref: TxRef
                val coinbase: Boolean
                if (before != null) {
                    ref = before.ref
                    coinbase = before.coinbase
                } else {
                    val height = lowHeight + input.bits(heightBits)
                    coinbase = input.bits(1) == 1L
                    ref = TxRef(height, if (coinbase) 0 else input.number().toInt())
                }
                val value = amount(input)
                coin = Coin(ref, coinbase, TxOutput(value, script(input)))
            }
            val row = Row(hash, vout, coin)
            if (!visit(row)) return
            previous = row
        }
    }

    private fun amount(out: BitWriter, value: Long) {
        var digits = value
        var zeros = 0
        while (zeros < 7 && digits != 0L && digits % 10 == 0L) {
            digits /= 10
            zeros++
        }
        out.bits(zeros.toLong(), 3)
        out.number(digits)
    }

    private fun amount(input: BitReader): Long {
        val zeros = input.bits(3).toInt()
        var value = input.number()
        repeat(zeros) { value *= 10 }
        return value
    }

    private fun script(out: BitWriter, script: ByteArray) {
        val type = LeanFrame.typeOf(script)
        out.bits(type.toLong(), 3)
        when (type) {
            LeanFrame.O_KEY_HASH -> out.bytes(script, 3, 20)
            LeanFrame.O_SCRIPT_HASH, LeanFrame.O_WITNESS_KEY -> out.bytes(script, 2, 20)
            LeanFrame.O_WITNESS_SCRIPT, LeanFrame.O_TAPROOT -> out.bytes(script, 2, 32)
            else -> {
                out.number(script.size.toLong())
                out.bytes(script, 0, script.size)
            }
        }
    }

    private fun script(input: BitReader): ByteArray = when (val type = input.bits(3).toInt()) {
        LeanFrame.O_KEY_HASH -> Scripts.payToKeyHash(input.bytes(20))
        LeanFrame.O_SCRIPT_HASH -> byteArrayOf(0xa9.toByte(), 20) + input.bytes(20) + 0x87.toByte()
        LeanFrame.O_WITNESS_KEY -> byteArrayOf(0, 20) + input.bytes(20)
        LeanFrame.O_WITNESS_SCRIPT -> byteArrayOf(0, 32) + input.bytes(32)
        LeanFrame.O_TAPROOT -> byteArrayOf(0x51, 32) + input.bytes(32)
        LeanFrame.O_NOTE, LeanFrame.O_OTHER -> input.bytes(input.number().toInt())
        else -> throw ArchiveFormatException("unknown script type $type in the coin table")
    }

    private const val MASK = 0xffffffffL
}

internal class BitWriter {
    private var data = ByteArray(4096)
    private var position = 0L

    private fun bit(value: Int) {
        val at = (position ushr 3).toInt()
        if (at == data.size) data = data.copyOf(at * 2)
        if (value != 0) data[at] = (data[at].toInt() or (1 shl (position and 7).toInt())).toByte()
        position++
    }

    fun bits(value: Long, count: Int) {
        for (i in 0 until count) bit(((value ushr i) and 1).toInt())
    }

    fun unary(value: Int) {
        repeat(value) { bit(1) }
        bit(0)
    }

    /** Four-bit steps for the length, then the number without its leading one. */
    fun number(value: Long) {
        val length = 64 - java.lang.Long.numberOfLeadingZeros(value)
        // Lengths 0 to 14 take four bits, longer ones four more.
        if (length < 15) bits(length.toLong(), 4) else {
            bits(15, 4)
            bits((length - 15).toLong(), 6)
        }
        if (length > 1) bits(value, length - 1)
    }

    fun bytes(value: ByteArray, from: Int, count: Int) {
        for (i in from until from + count) bits(value[i].toLong() and 0xff, 8)
    }

    fun finish(): ByteArray = data.copyOf(((position + 7) ushr 3).toInt())
}

internal class BitReader(private val data: ByteArray) {
    private var position = 0L

    fun bits(count: Int): Long {
        if (position + count > data.size * 8L) throw ArchiveFormatException("coin group ends too early")
        var value = 0L
        var done = 0
        while (done < count) {
            val offset = (position and 7).toInt()
            val take = minOf(8 - offset, count - done)
            val part = ((data[(position ushr 3).toInt()].toInt() and 0xff) ushr offset) and ((1 shl take) - 1)
            value = value or (part.toLong() shl done)
            done += take
            position += take
        }
        return value
    }

    fun unary(): Int {
        var count = 0
        while (bits(1) == 1L) count++
        return count
    }

    fun number(): Long {
        var length = bits(4).toInt()
        if (length == 15) length += bits(6).toInt()
        return when (length) {
            0 -> 0L
            1 -> 1L
            else -> (1L shl (length - 1)) or bits(length - 1)
        }
    }

    fun bytes(count: Int) = ByteArray(count) { bits(8).toByte() }
}

/** SipHash-2-4, the keyed hash Core uses for its own coin cache. */
internal object SipHash {
    fun hash(k0: Long, k1: Long, data: ByteArray): Long {
        var v0 = k0 xor 0x736f6d6570736575L
        var v1 = k1 xor 0x646f72616e646f6dL
        var v2 = k0 xor 0x6c7967656e657261L
        var v3 = k1 xor 0x7465646279746573L
        val full = data.size / 8
        // All rounds are written out in this loop. A function for one of them would have to keep the
        // four words in objects, and this is asked several times for every address of the chain.
        for (step in 0 until 2 * (full + 1) + 4) {
            val block = step / 2
            var word = 0L
            if (block <= full) {
                if (block == full) {
                    word = data.size.toLong() shl 56
                    for (i in 0 until data.size % 8) word = word or ((data[block * 8 + i].toLong() and 0xff) shl (8 * i))
                } else {
                    val at = block * 8
                    word = (data[at].toLong() and 0xff) or ((data[at + 1].toLong() and 0xff) shl 8) or
                        ((data[at + 2].toLong() and 0xff) shl 16) or ((data[at + 3].toLong() and 0xff) shl 24) or
                        ((data[at + 4].toLong() and 0xff) shl 32) or ((data[at + 5].toLong() and 0xff) shl 40) or
                        ((data[at + 6].toLong() and 0xff) shl 48) or ((data[at + 7].toLong() and 0xff) shl 56)
                }
                if (step % 2 == 0) v3 = v3 xor word
            } else if (step == 2 * (full + 1)) v2 = v2 xor 0xff
            v0 += v1
            v1 = java.lang.Long.rotateLeft(v1, 13) xor v0
            v0 = java.lang.Long.rotateLeft(v0, 32)
            v2 += v3
            v3 = java.lang.Long.rotateLeft(v3, 16) xor v2
            v0 += v3
            v3 = java.lang.Long.rotateLeft(v3, 21) xor v0
            v2 += v1
            v1 = java.lang.Long.rotateLeft(v1, 17) xor v2
            v2 = java.lang.Long.rotateLeft(v2, 32)
            if (block <= full && step % 2 == 1) v0 = v0 xor word
        }
        return v0 xor v1 xor v2 xor v3
    }
}
