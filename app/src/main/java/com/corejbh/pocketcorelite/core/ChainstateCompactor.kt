package com.corejbh.pocketcorelite.core

/**
 * The compact chainstate model.
 *
 * Core keeps its UTXO set in LevelDB, where an entry carries the full 32-byte
 * txid of the transaction that created it. That is about 12 GB on mainnet. The
 * archive's own chainstate drops what the block archive can reproduce:
 *
 *  - the txid is cut to a 26-bit bucket plus a 38-bit prefix (64 bits total);
 *  - the output number is 5 bytes, the creating height 3 bytes;
 *  - the amount is a varint (about 3.2 bytes for real amounts);
 *  - the script is a 4-byte id into a de-duplicated script table.
 *
 * Everything can be recovered except the low 192 bits of the txid, and those are
 * not lost: they are read back from the transaction the outpoint reference names
 * in the block archive. The two tables are one design - the chainstate says
 * *where* the coin is, the block archive says *what* the transaction was.
 *
 * A 64-bit key can collide. When two different txids share a key and an output
 * number, both are moved to an exception table with their full txid, so a lookup
 * still answers one coin and never two. The test's forced-collision run walks
 * that path; on mainnet the expected rate is far below 0.1%.
 */
class ChainstateFormat(val bucketBits: Int = 26, val prefixBits: Int = 38) {
    init {
        // 26 bits is the design's bucket width; the cap keeps (1 shl bits) an
        // Int and the dense bucket directory inside a phone's memory map.
        require(bucketBits in 1..26) { "bucketBits must be 1..26" }
        require(prefixBits in 1..38) { "prefixBits must be 1..38" }
        require(bucketBits + prefixBits <= 64) { "key must fit in 64 bits" }
    }

    val bucketCount: Int get() = 1 shl bucketBits
    val keyBits: Int get() = bucketBits + prefixBits
    private val prefixMask: Long = (1L shl prefixBits) - 1

    fun keyOf(txid: ByteArray): Long {
        require(txid.size == 32) { "txid must be 32 bytes" }
        var top = 0L
        for (i in 0 until 8) top = (top shl 8) or (txid[i].toLong() and 0xff)
        return top ushr (64 - keyBits)
    }

    fun bucketOf(key: Long): Int = (key ushr prefixBits).toInt()
    fun prefixOf(key: Long): Long = key and prefixMask
}

data class Utxo(
    val txid: ByteArray,
    val vout: Int,
    val height: Int,
    val amount: Long,
    val scriptPubKey: ByteArray
)

/**
 * One stored row. [fullTxid] is null for a normal row (the key is the 64-bit
 * prefix and the rest of the txid comes from the block archive) and set for an
 * exception row.
 */
class ChainstateRow(
    val key: Long,
    val vout: Int,
    val height: Int,
    val amount: Long,
    val scriptId: Int,
    val scriptPubKey: ByteArray,
    val fullTxid: ByteArray?
) {
    val isException: Boolean get() = fullTxid != null

    override fun toString(): String =
        "ChainstateRow(key=$key, vout=$vout, height=$height, amount=$amount, exception=$isException)"
}

class CompactedChainstate internal constructor(
    val format: ChainstateFormat,
    private val normal: List<ChainstateRow>,
    private val exceptions: List<ChainstateRow>,
    private val scripts: List<ByteArray>,
    private val bucketStarts: IntArray
) {
    val entryCount: Int get() = normal.size + exceptions.size
    val normalCount: Int get() = normal.size
    val scriptCount: Int get() = scripts.size
    val exceptionCount: Int get() = exceptions.size
    val bucketDirectoryEntries: Int get() = bucketStarts.size

    val entrySectionBytes: Long
        get() = normal.sumOf { (NORMAL_ENTRY_BYTES + compactSizeLength(it.amount)).toLong() } +
            exceptions.sumOf { (EXCEPTION_ENTRY_BYTES + compactSizeLength(it.amount)).toLong() }

    val scriptSectionBytes: Long
        get() = scripts.sumOf { (compactSizeLength(it.size.toLong()) + it.size).toLong() }

    val bucketDirectoryBytes: Long get() = bucketStarts.size.toLong() * 4

    val totalBytes: Long
        get() = HEADER_BYTES + bucketDirectoryBytes + entrySectionBytes + scriptSectionBytes

    val averageBytesPerEntry: Double
        get() = if (entryCount == 0) 0.0 else totalBytes.toDouble() / entryCount

    fun rows(): List<ChainstateRow> = normal + exceptions

    fun scriptOf(id: Int): ByteArray = scripts[id]

    /** The coin at [txid]:[vout], or null when this set does not hold it. */
    fun find(txid: ByteArray, vout: Int): ChainstateRow? {
        exceptions.firstOrNull { it.vout == vout && it.fullTxid!!.contentEquals(txid) }?.let { return it }
        val key = format.keyOf(txid)
        val bucket = format.bucketOf(key)
        var index = bucketStarts[bucket]
        val end = bucketStarts[bucket + 1]
        while (index < end) {
            val row = normal[index]
            if (row.key == key && row.vout == vout) return row
            index++
        }
        return null
    }

    // ------------------------------------------------------------- serialization

    fun serialize(): ByteArray {
        val out = MutableByteSink(1 shl 16)
        out.write(MAGIC)
        out.writeByte(VERSION)
        out.writeByte(format.bucketBits)
        out.writeByte(format.prefixBits)
        out.writeByte(0)
        out.writeIntLe(normal.size)
        out.writeIntLe(exceptions.size)
        out.writeIntLe(scripts.size)
        out.writeIntLe(bucketStarts.size)
        for (start in bucketStarts) out.writeIntLe(start)
        for (row in normal) {
            writeUnsigned(out, format.prefixOf(row.key), PREFIX_BYTES)
            writeUnsigned(out, row.vout.toLong() and 0xffffffffL, VOUT_BYTES)
            writeUnsigned(out, row.height.toLong() and 0xffffffL, HEIGHT_BYTES)
            CompactSize.write(out, row.amount)
            out.writeIntLe(row.scriptId)
        }
        for (row in exceptions) {
            out.write(row.fullTxid!!)
            out.writeLongLe(row.key)
            writeUnsigned(out, row.vout.toLong() and 0xffffffffL, VOUT_BYTES)
            writeUnsigned(out, row.height.toLong() and 0xffffffL, HEIGHT_BYTES)
            CompactSize.write(out, row.amount)
            out.writeIntLe(row.scriptId)
        }
        for (script in scripts) {
            out.writeCompactSize(script.size.toLong())
            out.write(script)
        }
        return out.toByteArray()
    }

    companion object {
        val MAGIC = byteArrayOf(0x50, 0x43, 0x43, 0x53) // "PCCS"
        const val VERSION = 1
        const val HEADER_BYTES = 24
        const val PREFIX_BYTES = 5
        const val VOUT_BYTES = 5
        const val HEIGHT_BYTES = 3
        const val SCRIPT_ID_BYTES = 4
        const val NORMAL_ENTRY_BYTES = PREFIX_BYTES + VOUT_BYTES + HEIGHT_BYTES + SCRIPT_ID_BYTES
        const val EXCEPTION_ENTRY_BYTES = 32 + 8 + VOUT_BYTES + HEIGHT_BYTES + SCRIPT_ID_BYTES

        fun parse(bytes: ByteArray): CompactedChainstate {
            val cursor = ByteCursor(bytes)
            require(cursor.readBytes(4).contentEquals(MAGIC)) { "not a compact chainstate" }
            require(cursor.readByte() == VERSION) { "unsupported chainstate version" }
            val format = ChainstateFormat(cursor.readByte(), cursor.readByte())
            cursor.readByte()
            val normalCount = cursor.readIntLe()
            val exceptionCount = cursor.readIntLe()
            val scriptCount = cursor.readIntLe()
            val bucketEntries = cursor.readIntLe()
            require(bucketEntries == format.bucketCount + 1) { "bucket directory has the wrong size" }
            val bucketStarts = IntArray(bucketEntries) { cursor.readIntLe() }
            val rawPrefixes = LongArray(normalCount)
            val rawVouts = IntArray(normalCount)
            val rawHeights = IntArray(normalCount)
            val rawAmounts = LongArray(normalCount)
            val rawScriptIds = IntArray(normalCount)
            for (index in 0 until normalCount) {
                rawPrefixes[index] = readUnsigned(cursor, PREFIX_BYTES)
                rawVouts[index] = readUnsigned(cursor, VOUT_BYTES).toInt()
                rawHeights[index] = readUnsigned(cursor, HEIGHT_BYTES).toInt()
                rawAmounts[index] = cursor.readCompactSize()
                rawScriptIds[index] = cursor.readIntLe()
            }
            val exceptionTxids = ArrayList<ByteArray>(exceptionCount)
            val exceptionKeys = LongArray(exceptionCount)
            val exceptionVouts = IntArray(exceptionCount)
            val exceptionHeights = IntArray(exceptionCount)
            val exceptionAmounts = LongArray(exceptionCount)
            val exceptionScriptIds = IntArray(exceptionCount)
            for (index in 0 until exceptionCount) {
                exceptionTxids.add(cursor.readBytes(32))
                exceptionKeys[index] = cursor.readLongLe()
                exceptionVouts[index] = readUnsigned(cursor, VOUT_BYTES).toInt()
                exceptionHeights[index] = readUnsigned(cursor, HEIGHT_BYTES).toInt()
                exceptionAmounts[index] = cursor.readCompactSize()
                exceptionScriptIds[index] = cursor.readIntLe()
            }
            val scripts = ArrayList<ByteArray>(scriptCount)
            repeat(scriptCount) {
                val length = cursor.readCount(10_000_000)
                scripts.add(cursor.readBytes(length))
            }
            require(cursor.remaining == 0) { "trailing bytes in the chainstate" }

            // The bucket of a normal row is implied by where it sits in the
            // directory, not by a stored field: that is the 26 bits the format
            // does not write per entry.
            val normal = ArrayList<ChainstateRow>(normalCount)
            for (bucket in 0 until format.bucketCount) {
                val start = bucketStarts[bucket]
                val end = bucketStarts[bucket + 1]
                require(start in 0..normalCount && end in start..normalCount) {
                    "bucket directory is not monotonic at bucket $bucket"
                }
                for (entry in start until end) {
                    val key = (bucket.toLong() shl format.prefixBits) or rawPrefixes[entry]
                    normal.add(
                        ChainstateRow(
                            key = key,
                            vout = rawVouts[entry],
                            height = rawHeights[entry],
                            amount = rawAmounts[entry],
                            scriptId = rawScriptIds[entry],
                            scriptPubKey = scripts[rawScriptIds[entry]],
                            fullTxid = null
                        )
                    )
                }
            }
            val exceptions = ArrayList<ChainstateRow>(exceptionCount)
            for (index in 0 until exceptionCount) {
                exceptions.add(
                    ChainstateRow(
                        key = exceptionKeys[index],
                        vout = exceptionVouts[index],
                        height = exceptionHeights[index],
                        amount = exceptionAmounts[index],
                        scriptId = exceptionScriptIds[index],
                        scriptPubKey = scripts[exceptionScriptIds[index]],
                        fullTxid = exceptionTxids[index]
                    )
                )
            }
            return CompactedChainstate(format, normal, exceptions, scripts, bucketStarts)
        }

        private fun readUnsigned(cursor: ByteCursor, byteCount: Int): Long {
            var value = 0L
            repeat(byteCount) { value = value or (cursor.readByte().toLong() shl (8 * it)) }
            return value
        }

        private fun writeUnsigned(out: MutableByteSink, value: Long, byteCount: Int) {
            repeat(byteCount) { out.writeByte(((value ushr (8 * it)) and 0xff).toInt()) }
        }
    }
}

/** Builds the compact chainstate from a UTXO list. */
class ChainstateCompactor(val format: ChainstateFormat = ChainstateFormat()) {

    private class ByteArrayKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is ByteArrayKey && other.bytes.contentEquals(bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    fun compact(utxos: List<Utxo>): CompactedChainstate {
        val scripts = ArrayList<ByteArray>()
        val scriptIds = HashMap<ByteArrayKey, Int>()
        fun scriptIdOf(script: ByteArray): Int {
            val key = ByteArrayKey(script)
            scriptIds[key]?.let { return it }
            val id = scripts.size
            scriptIds[key] = id
            scripts.add(script)
            return id
        }

        val rows = utxos.map { utxo ->
            val key = format.keyOf(utxo.txid)
            ChainstateRow(
                key = key,
                vout = utxo.vout,
                height = utxo.height,
                amount = utxo.amount,
                scriptId = scriptIdOf(utxo.scriptPubKey),
                scriptPubKey = utxo.scriptPubKey,
                fullTxid = utxo.txid
            )
        }.sortedWith(compareBy<ChainstateRow> { format.bucketOf(it.key) }.thenBy { it.key }.thenBy { it.vout })

        // A key is only a locator when it names one coin. Rows whose (key, vout)
        // pair is shared by two txids, or whose fields do not fit their widths,
        // keep their full txid in the exception table.
        val ambiguous = HashSet<Pair<Long, Int>>()
        var index = 0
        while (index < rows.size) {
            var end = index + 1
            while (end < rows.size && rows[end].key == rows[index].key && rows[end].vout == rows[index].vout) end++
            val distinct = HashSet<String>()
            for (position in index until end) distinct.add(Hashes.hex(rows[position].fullTxid!!))
            if (distinct.size > 1) ambiguous.add(Pair(rows[index].key, rows[index].vout))
            index = end
        }

        val normal = ArrayList<ChainstateRow>(rows.size)
        val exceptions = ArrayList<ChainstateRow>()
        for (row in rows) {
            val overflow = row.vout < 0 ||
                row.vout.toLong() >= (1L shl (CompactedChainstate.VOUT_BYTES * 8)) ||
                row.height < 0 ||
                row.height.toLong() >= (1L shl (CompactedChainstate.HEIGHT_BYTES * 8))
            val isException = overflow || Pair(row.key, row.vout) in ambiguous
            if (isException) {
                exceptions.add(row)
            } else {
                normal.add(
                    ChainstateRow(
                        row.key,
                        row.vout,
                        row.height,
                        row.amount,
                        row.scriptId,
                        row.scriptPubKey,
                        null
                    )
                )
            }
        }
        // Normal rows must sit in bucket order; the exception rows carry their
        // own key and are searched linearly. The directory is built over the
        // normal rows only: an exception row has no place in the bucket ranges.
        normal.sortWith(compareBy<ChainstateRow> { format.bucketOf(it.key) }.thenBy { it.key }.thenBy { it.vout })
        val counts = IntArray(format.bucketCount)
        for (row in normal) counts[format.bucketOf(row.key)]++
        val bucketStarts = IntArray(format.bucketCount + 1)
        for (bucket in 0 until format.bucketCount) {
            bucketStarts[bucket + 1] = bucketStarts[bucket] + counts[bucket]
        }
        return CompactedChainstate(format, normal, exceptions, scripts, bucketStarts)
    }

    companion object {
        /**
         * The size a real chainstate would take, without building it: the bucket
         * directory is one 4-byte offset per bucket plus a sentinel, and each
         * entry is its fixed width plus the amount varint.
         */
        fun projectedBytes(
            entryCount: Long,
            scriptCount: Long,
            averageScriptBytes: Double,
            format: ChainstateFormat = ChainstateFormat(),
            averageAmountBytes: Double = 3.2
        ): Long {
            val directory = (format.bucketCount + 1).toLong() * 4
            val entries = (entryCount * (CompactedChainstate.NORMAL_ENTRY_BYTES + averageAmountBytes)).toLong()
            val scripts = (scriptCount * (1 + averageScriptBytes)).toLong()
            return CompactedChainstate.HEADER_BYTES + directory + entries + scripts
        }
    }
}

private fun compactSizeLength(value: Long): Int = when {
    value < 0xfd -> 1
    value <= 0xffff -> 3
    value <= 0xffffffffL -> 5
    else -> 9
}
