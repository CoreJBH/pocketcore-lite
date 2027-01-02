package com.corejbh.pocketcorelite.core

import java.security.MessageDigest

/**
 * The Bitcoin serialization primitives the storage engine works on.
 *
 * The engine never invents block bytes: it parses the wire format Core produces,
 * re-encodes the same transactions in a denser form, and rebuilds the original
 * bytes on read. Everything here is byte-exact, because a block that does not
 * serialize back to the same bytes has a different hash and is not the block.
 */

object Hashes {
    /** Looking one up takes longer than hashing a short text with it. */
    private val sha256 = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }

    fun sha256(bytes: ByteArray): ByteArray = sha256.get()!!.digest(bytes)

    fun doubleSha256(bytes: ByteArray): ByteArray =
        sha256(sha256(bytes))

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            append(HEX[value ushr 4])
            append(HEX[value and 0x0f])
        }
    }

    fun fromHex(text: String): ByteArray {
        require(text.length % 2 == 0) { "hex length must be even" }
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            out[i] = ((HEX_INDEX[text[i * 2].code] shl 4) or HEX_INDEX[text[i * 2 + 1].code]).toByte()
        }
        return out
    }

    private const val HEX = "0123456789abcdef"
    private val HEX_INDEX = IntArray(128) { -1 }.also { table ->
        HEX.forEachIndexed { index, c -> table[c.code] = index }
        "ABCDEF".forEachIndexed { index, c -> table[c.code] = index }
    }
}

/** Bitcoin's CompactSize integer, used for every count and length on the wire. */
object CompactSize {
    fun read(data: ByteArray, offset: Int): Pair<Long, Int> {
        require(offset < data.size) { "compact size at end of buffer" }
        val first = data[offset].toInt() and 0xff
        return when (first) {
            0xfd -> Pair(
                ((data[offset + 1].toInt() and 0xff) or
                    ((data[offset + 2].toInt() and 0xff) shl 8)).toLong(),
                offset + 3
            )
            0xfe -> Pair(
                ((data[offset + 1].toInt() and 0xff).toLong()) or
                    ((data[offset + 2].toInt() and 0xff).toLong() shl 8) or
                    ((data[offset + 3].toInt() and 0xff).toLong() shl 16) or
                    ((data[offset + 4].toInt() and 0xff).toLong() shl 24),
                offset + 5
            )
            0xff -> {
                var value = 0L
                for (i in 0 until 8) {
                    value = value or ((data[offset + 1 + i].toLong() and 0xff) shl (8 * i))
                }
                require(value >= 0) { "compact size above Long range" }
                Pair(value, offset + 9)
            }
            else -> Pair(first.toLong(), offset + 1)
        }
    }

    fun write(out: MutableByteSink, value: Long) {
        require(value >= 0) { "compact size must be non-negative" }
        when {
            value < 0xfd -> out.writeByte(value.toInt())
            value <= 0xffff -> {
                out.writeByte(0xfd)
                out.writeShortLe(value.toInt())
            }
            value <= 0xffffffffL -> {
                out.writeByte(0xfe)
                out.writeIntLe(value.toInt())
            }
            else -> {
                out.writeByte(0xff)
                repeat(8) { out.writeByte(((value ushr (8 * it)) and 0xff).toInt()) }
            }
        }
    }
}

/** A growable little-endian byte sink; every integer written here is little-endian. */
class MutableByteSink(initialCapacity: Int = 256) {
    private var buffer = ByteArray(initialCapacity)
    var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra <= buffer.size) return
        var capacity = buffer.size * 2
        while (capacity < size + extra) capacity *= 2
        buffer = buffer.copyOf(capacity)
    }

    fun writeByte(value: Int) {
        ensure(1)
        buffer[size++] = value.toByte()
    }

    fun write(bytes: ByteArray) {
        ensure(bytes.size)
        System.arraycopy(bytes, 0, buffer, size, bytes.size)
        size += bytes.size
    }

    fun writeShortLe(value: Int) {
        ensure(2)
        buffer[size++] = (value and 0xff).toByte()
        buffer[size++] = ((value ushr 8) and 0xff).toByte()
    }

    fun writeIntLe(value: Int) {
        ensure(4)
        val to = buffer
        val at = size
        to[at] = value.toByte()
        to[at + 1] = (value ushr 8).toByte()
        to[at + 2] = (value ushr 16).toByte()
        to[at + 3] = (value ushr 24).toByte()
        size = at + 4
    }

    fun writeLongLe(value: Long) {
        writeIntLe(value.toInt())
        writeIntLe((value ushr 32).toInt())
    }

    fun writeCompactSize(value: Long) = CompactSize.write(this, value)

    fun toByteArray(): ByteArray = buffer.copyOf(size)
}

/** A cursor over a byte array, little-endian, bounds-checked. */
class ByteCursor(private val data: ByteArray, private var position: Int = 0) {
    val offset: Int get() = position
    val remaining: Int get() = data.size - position

    fun readByte(): Int {
        require(position < data.size) { "read past end at $position" }
        return data[position++].toInt() and 0xff
    }

    fun readBytes(count: Int): ByteArray {
        require(count >= 0 && position + count <= data.size) {
            "read of $count bytes past end at $position of ${data.size}"
        }
        val out = data.copyOfRange(position, position + count)
        position += count
        return out
    }

    fun skip(count: Int) {
        require(count >= 0 && position + count <= data.size) { "skip past end" }
        position += count
    }

    fun readIntLe(): Int {
        require(position + 4 <= data.size) { "read Int past end" }
        var value = 0
        for (i in 0 until 4) value = value or ((data[position + i].toInt() and 0xff) shl (8 * i))
        position += 4
        return value
    }

    fun readLongLe(): Long {
        require(position + 8 <= data.size) { "read Long past end" }
        var value = 0L
        for (i in 0 until 8) value = value or ((data[position + i].toLong() and 0xff) shl (8 * i))
        position += 8
        return value
    }

    fun readCompactSize(): Long {
        val (value, next) = CompactSize.read(data, position)
        position = next
        return value
    }

    fun readCount(limit: Int = 1 shl 22): Int {
        val value = readCompactSize()
        require(value in 0L..limit.toLong()) { "implausible count $value" }
        return value.toInt()
    }

    /** Steps back to a position already read, used to re-read a marker byte. */
    fun rewindTo(position: Int) {
        require(position in 0..data.size) { "rewind out of range" }
        this.position = position
    }
}

data class TxInput(
    val prevTxid: ByteArray,
    val prevVout: Int,
    val scriptSig: ByteArray,
    val sequence: Int
) {
    val isCoinbase: Boolean get() = prevVout == -1 && prevTxid.all { it == 0.toByte() }
}

data class TxOutput(val value: Long, val scriptPubKey: ByteArray)

data class Transaction(
    val version: Int,
    val inputs: List<TxInput>,
    val outputs: List<TxOutput>,
    /** One stack per input; empty stacks for inputs without witness items. */
    val witnesses: List<List<ByteArray>>,
    val lockTime: Int,
    /** Whether the wire form carried the marker/flag pair, even with empty stacks. */
    val witnessSerialization: Boolean
) {
    fun serialize(includeWitness: Boolean = witnessSerialization): ByteArray =
        MutableByteSink(64 + inputs.sumOf { it.scriptSig.size + 45 } + outputs.size * 36).also { write(it, includeWitness) }.toByteArray()

    fun write(out: MutableByteSink, includeWitness: Boolean = witnessSerialization) {
        out.writeIntLe(version)
        if (includeWitness) {
            out.writeByte(0)
            out.writeByte(1)
        }
        out.writeCompactSize(inputs.size.toLong())
        for (input in inputs) {
            out.write(input.prevTxid)
            out.writeIntLe(input.prevVout)
            out.writeCompactSize(input.scriptSig.size.toLong())
            out.write(input.scriptSig)
            out.writeIntLe(input.sequence)
        }
        out.writeCompactSize(outputs.size.toLong())
        for (output in outputs) {
            out.writeLongLe(output.value)
            out.writeCompactSize(output.scriptPubKey.size.toLong())
            out.write(output.scriptPubKey)
        }
        if (includeWitness) {
            for (index in inputs.indices) {
                val stack = witnesses.getOrElse(index) { emptyList() }
                out.writeCompactSize(stack.size.toLong())
                for (item in stack) {
                    out.writeCompactSize(item.size.toLong())
                    out.write(item)
                }
            }
        }
        out.writeIntLe(lockTime)
    }

    fun txid(): ByteArray = Hashes.doubleSha256(serialize(includeWitness = false))

    fun wtxid(): ByteArray = Hashes.doubleSha256(serialize(includeWitness = witnessSerialization))

    companion object {
        fun parse(cursor: ByteCursor): Transaction {
            val version = cursor.readIntLe()
            var witnessSerialization = false
            if (cursor.remaining >= 2) {
                // A legacy transaction starts with its input count; a witness one
                // carries the 0x00 marker and 0x01 flag at the same position.
                val markerPosition = cursor.offset
                val first = cursor.readByte()
                if (first == 0x00) {
                    val flag = cursor.readByte()
                    require(flag == 0x01) { "unsupported witness flag $flag" }
                    witnessSerialization = true
                } else {
                    cursor.rewindTo(markerPosition)
                }
            }
            val inputCount = cursor.readCount()
            val inputs = ArrayList<TxInput>(inputCount)
            repeat(inputCount) {
                val prevTxid = cursor.readBytes(32)
                val prevVout = cursor.readIntLe()
                val scriptLength = cursor.readCount(10_000_000)
                val scriptSig = cursor.readBytes(scriptLength)
                val sequence = cursor.readIntLe()
                inputs.add(TxInput(prevTxid, prevVout, scriptSig, sequence))
            }
            val outputCount = cursor.readCount()
            val outputs = ArrayList<TxOutput>(outputCount)
            repeat(outputCount) {
                val value = cursor.readLongLe()
                val scriptLength = cursor.readCount(10_000_000)
                outputs.add(TxOutput(value, cursor.readBytes(scriptLength)))
            }
            val witnesses = ArrayList<List<ByteArray>>(inputs.size)
            if (witnessSerialization) {
                repeat(inputs.size) {
                    val items = cursor.readCount(1_000_000)
                    val stack = ArrayList<ByteArray>(items)
                    repeat(items) {
                        val length = cursor.readCount(10_000_000)
                        stack.add(cursor.readBytes(length))
                    }
                    witnesses.add(stack)
                }
            }
            val lockTime = cursor.readIntLe()
            return Transaction(version, inputs, outputs, witnesses, lockTime, witnessSerialization)
        }

    }
}

data class BlockHeader(
    val version: Int,
    val prevHash: ByteArray,
    val merkleRoot: ByteArray,
    val time: Int,
    val bits: Int,
    val nonce: Int
) {
    fun serialize(): ByteArray {
        val out = MutableByteSink(80)
        out.writeIntLe(version)
        out.write(prevHash)
        out.write(merkleRoot)
        out.writeIntLe(time)
        out.writeIntLe(bits)
        out.writeIntLe(nonce)
        return out.toByteArray()
    }

    fun hash(): ByteArray = Hashes.doubleSha256(serialize())
}

data class Block(val header: BlockHeader, val transactions: List<Transaction>) {
    fun serialize(): ByteArray {
        val out = MutableByteSink(1 shl 16)
        out.write(header.serialize())
        out.writeCompactSize(transactions.size.toLong())
        for (transaction in transactions) transaction.write(out)
        return out.toByteArray()
    }

    fun blockHash(): ByteArray = header.hash()

    /** Core's merkle root over txids, duplicating the last node at odd widths. */
    fun computedMerkleRoot(): ByteArray {
        if (transactions.isEmpty()) return ByteArray(32)
        var level = transactions.map { it.txid() }
        while (level.size > 1) {
            val next = ArrayList<ByteArray>((level.size + 1) / 2)
            var index = 0
            while (index < level.size) {
                val left = level[index]
                val right = if (index + 1 < level.size) level[index + 1] else left
                next.add(Hashes.doubleSha256(left + right))
                index += 2
            }
            level = next
        }
        return level[0]
    }

    companion object {
        fun parse(bytes: ByteArray): Block {
            val cursor = ByteCursor(bytes)
            val header = BlockHeader(
                version = cursor.readIntLe(),
                prevHash = cursor.readBytes(32),
                merkleRoot = cursor.readBytes(32),
                time = cursor.readIntLe(),
                bits = cursor.readIntLe(),
                nonce = cursor.readIntLe()
            )
            val count = cursor.readCount(1_000_000)
            val txs = ArrayList<Transaction>(count)
            repeat(count) { txs.add(Transaction.parse(cursor)) }
            return Block(header, txs)
        }
    }
}

/**
 * The reference outpoint the engine may store instead of a 32-byte txid.
 *
 * Core's numbering: the transaction is addressed by the height of the block that
 * contains it and its index in that block; the output by its position.
 */
data class TxRef(val height: Long, val txIndex: Int)

/** Resolves a transaction already in the store to its txid, for outpoint refs. */
fun interface TxidResolver {
    fun txidOf(ref: TxRef): ByteArray
}

/** Finds the reference for a txid already in the store, or null when it is not there. */
fun interface OutpointRefLookup {
    fun refOf(txid: ByteArray): TxRef?
}
