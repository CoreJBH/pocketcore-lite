package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.Coin
import com.corejbh.pocketcorelite.archive.KeyRecovery
import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger

/** A block's id as a map key. */
class BlockId(val bytes: ByteArray) {
    override fun hashCode() = (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8) or
        ((bytes[2].toInt() and 0xff) shl 16) or (bytes[3].toInt() shl 24)
    override fun equals(other: Any?) = other is BlockId && other.bytes.contentEquals(bytes)
}

/** A coin a block spent, as Core's undo data has it. Everything but the place inside its block. */
class SpentCoin(val height: Long, val coinbase: Boolean, val output: TxOutput)

/**
 * Reads the block files of the Bitcoin Core next to us.
 *
 * Core keeps blocks in `blk*.dat` in the order they arrived, and what each of them
 * spent in `rev*.dat` in the order they were connected. Reading the files costs a
 * small part of what asking over RPC would. They are Core's: nothing here writes.
 *
 * Nothing in a file is believed because it is there. A block is used when its
 * header has the hash that Core reports for that height and its transactions give
 * the header's merkle root, and undo data when its checksum names the block. Undo
 * data exists only for blocks that Core has validated and connected.
 *
 * After a crash Core may write over the end of its last files. The places learned
 * here are therefore only good for one run of Core: [forget] when it starts again.
 */
class CoreBlockFiles(private val directory: File, private val magic: ByteArray = MAINNET) {
    private class Place(val file: Int, val offset: Long, val size: Int)
    private class Undo(val offset: Long, val size: Int, val transactions: Int)
    private class Scan {
        var blockEnd = 0L
        var undoEnd = 0L
        val undo = ArrayList<Undo>()
        /** Heights and which record they turned out to be, for those that do not follow from the one before. */
        val found = TreeMap<Long, Int>()
    }

    private val places = HashMap<BlockId, Place>()
    private val scans = sortedMapOf<Int, Scan>()
    private var key: ByteArray? = null

    /** Records that were read for a block and turned out to be another's. */
    internal val wrongGuesses = AtomicInteger()

    private fun blocks(number: Int) = File(directory, "blk%05d.dat".format(number))
    private fun undo(number: Int) = File(directory, "rev%05d.dat".format(number))

    @Synchronized
    fun forget() {
        places.clear()
        scans.clear()
        key = null
    }

    /** Bytes that Core's block files take on the phone. */
    fun bytesOnDisk(): Long = directory.listFiles().orEmpty().filter { it.name.endsWith(".dat") }.sumOf { it.length() }

    fun fileNumbers(): Set<Int> = directory.list().orEmpty()
        .filter { it.startsWith("blk") && it.endsWith(".dat") }.mapNotNull { it.substring(3, it.length - 4).toIntOrNull() }.toSet()

    /** Learns what was added since the last call and forgets files that are gone. */
    @Synchronized
    fun refresh() {
        if (key == null) {
            val file = File(directory, "xor.dat")
            // Without this file Core stores the bytes as they are; while it starts, the file may not be there yet.
            key = if (file.isFile && file.length() == 8L) file.readBytes() else if (blocks(0).isFile || fileNumbers().isNotEmpty()) ByteArray(8) else return
        }
        val present = fileNumbers()
        if (scans.keys.retainAll(present)) places.values.removeAll { it.file !in present }
        for (number in present.sorted()) {
            val scan = scans.getOrPut(number) { Scan() }
            scan.blockEnd = scan(blocks(number), scan.blockEnd, 0, 80, 80) { offset, size, head ->
                places[BlockId(Hashes.doubleSha256(head))] = Place(number, offset, size)
            }
            if (undo(number).isFile) scan.undoEnd = scan(undo(number), scan.undoEnd, 32, COUNT, 1) { offset, size, head ->
                scan.undo.add(Undo(offset, size, ByteCursor(head).readCount()))
            }
        }
    }

    /** Walks over the records of a file. Core makes its files longer than their content, so the end is where no record starts. */
    private inline fun scan(file: File, from: Long, trailer: Int, head: Int, least: Int, found: (Long, Int, ByteArray) -> Unit): Long {
        var at = from
        RandomAccessFile(file, "r").use { source ->
            val length = source.length()
            var window = ByteArray(0)
            var start = 0L
            while (at + 8 + head <= length) {
                if (at < start || at + 8 + head > start + window.size) {
                    start = at
                    window = try {
                        read(source, at, minOf(WINDOW.toLong(), length - at).toInt())
                    } catch (_: EOFException) {
                        // Core has just finished this file and cut off the room it had reserved. Look again next time.
                        return at
                    }
                }
                val here = (at - start).toInt()
                for (i in 0 until 4) if (window[here + i] != magic[i]) return at
                val size = intAt(window, here + 4)
                if (size < least || size > MAX_RECORD || at + 8 + size + trailer > length) return at
                found(at + 8, size, window.copyOfRange(here + 8, here + 8 + head))
                at += 8L + size + trailer
            }
        }
        return at
    }

    private fun intAt(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
        ((bytes[at + 2].toInt() and 0xff) shl 16) or (bytes[at + 3].toInt() shl 24)

    private fun read(source: RandomAccessFile, offset: Long, size: Int): ByteArray {
        val bytes = ByteArray(size)
        source.seek(offset)
        source.readFully(bytes)
        val mask = key!!
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor mask[((offset + i) and 7).toInt()].toInt()).toByte()
        return bytes
    }

    @Synchronized
    fun has(id: ByteArray): Boolean = BlockId(id) in places

    @Synchronized
    fun sizeOf(id: ByteArray): Int? = places[BlockId(id)]?.size

    /** The block with this hash, or null when it is not in the files (yet). */
    fun block(id: ByteArray): ByteArray? {
        val place = synchronized(this) { places[BlockId(id)] } ?: return null
        val bytes = RandomAccessFile(blocks(place.file), "r").use { read(it, place.offset, place.size) }
        if (!Hashes.doubleSha256(bytes.copyOf(80)).contentEquals(id)) throw IOException("the block file changed under its reader")
        return bytes
    }

    /**
     * What the block at [height] spent, by transaction and input, without the coinbase.
     * It has [transactions] apart from that one. Null when Core has not connected the
     * block (yet).
     *
     * Nothing in the file says which block a record belongs to; only its checksum can
     * confirm a guess. The records are in the order of height, so the guess is as good as
     * right, also when several threads read different parts of the chain.
     */
    fun spent(id: ByteArray, previous: ByteArray, height: Long, transactions: Int): List<List<SpentCoin>>? {
        val (place, scan, guess) = synchronized(this) {
            val place = places[BlockId(id)] ?: return null
            val scan = scans[place.file] ?: return null
            val known = scan.found.floorEntry(height) ?: scan.found.ceilingEntry(height)
            val guess = if (known == null) 0 else known.value + height - known.key
            Triple(place, scan, guess.coerceIn(0, maxOf(0, scan.undo.size - 1).toLong()).toInt())
        }
        val file = undo(place.file)
        if (!file.isFile) return null
        RandomAccessFile(file, "r").use { source ->
            var step = 0
            while (true) {
                var at = -1
                val undo = synchronized(this) {
                    while (step <= 2 * scan.undo.size) {
                        // The guess, then one after it, one before it, two after it and so on.
                        at = guess + if (step % 2 == 1) step / 2 + 1 else -(step / 2)
                        step++
                        if (at in scan.undo.indices && scan.undo[at].transactions == transactions) return@synchronized scan.undo[at]
                    }
                    null
                } ?: return null
                val bytes = read(source, undo.offset, undo.size + 32)
                val content = bytes.copyOf(undo.size)
                if (Hashes.doubleSha256(previous + content).contentEquals(bytes.copyOfRange(undo.size, bytes.size))) {
                    if (at != guess || scan.found.isEmpty()) synchronized(this) { scan.found[height] = at }
                    return CoreUndo.parse(content)
                }
                wrongGuesses.incrementAndGet()
            }
        }
    }

    companion object {
        val MAINNET = byteArrayOf(0xf9.toByte(), 0xbe.toByte(), 0xb4.toByte(), 0xd9.toByte())
        val REGTEST = byteArrayOf(0xfa.toByte(), 0xbf.toByte(), 0xb5.toByte(), 0xda.toByte())
        private const val WINDOW = 1 shl 18
        /** Bytes of the longest number of transactions. A shorter record is followed by its checksum, so they can always be read. */
        private const val COUNT = 5
        private const val MAX_RECORD = 64 shl 20
    }
}

/** Core's undo format: amounts and scripts in its own compressed form (undo.h, compressor.cpp). */
internal object CoreUndo {
    fun parse(bytes: ByteArray): List<List<SpentCoin>> {
        val cursor = ByteCursor(bytes)
        val out = List(cursor.readCount()) { List(cursor.readCount()) { coin(cursor) } }
        require(cursor.remaining == 0) { "undo data has bytes left over" }
        return out
    }

    private fun coin(cursor: ByteCursor): SpentCoin {
        val code = number(cursor)
        val height = code ushr 1
        if (height > 0) number(cursor)
        val value = amount(number(cursor))
        return SpentCoin(height, code and 1 == 1L, TxOutput(value, script(cursor)))
    }

    /** Core's VARINT, which is not CompactSize. */
    private fun number(cursor: ByteCursor): Long {
        var value = 0L
        while (true) {
            val byte = cursor.readByte()
            value = (value shl 7) or (byte and 0x7f).toLong()
            if (byte and 0x80 == 0) return value
            value++
        }
    }

    fun amount(packed: Long): Long {
        if (packed == 0L) return 0
        var x = packed - 1
        val zeros = (x % 10).toInt()
        x /= 10
        var value = if (zeros < 9) (x / 9) * 10 + x % 9 + 1 else x + 1
        repeat(zeros) { value *= 10 }
        return value
    }

    private fun script(cursor: ByteCursor): ByteArray {
        val kind = number(cursor).toInt()
        return when (kind) {
            0 -> byteArrayOf(0x76, 0xa9.toByte(), 20) + cursor.readBytes(20) + byteArrayOf(0x88.toByte(), 0xac.toByte())
            1 -> byteArrayOf(0xa9.toByte(), 20) + cursor.readBytes(20) + 0x87.toByte()
            2, 3 -> byteArrayOf(33, kind.toByte()) + cursor.readBytes(32) + 0xac.toByte()
            4, 5 -> {
                val x = cursor.readBytes(32)
                val y = KeyRecovery.decompress(x, kind == 5) ?: throw IOException("a spent key is not on the curve")
                byteArrayOf(65, 4) + x + y + 0xac.toByte()
            }
            else -> cursor.readBytes(kind - 6)
        }
    }
}

internal fun SpentCoin.at(txIndex: Int) = Coin(TxRef(height, txIndex), coinbase, output)
