package com.corejbh.pocketcorelite.core

/**
 * The 16-block frame: how the archive stores blocks before compression.
 *
 * A frame is written as one compressed unit, but it is addressable block by
 * block. The frame index keeps, for each frame, the offset and size of the
 * compressed frame and the offset of every block inside the *uncompressed*
 * payload; that is what lets a peer's `getdata` for one old block seek to the
 * frame and stream-decode only up to that block instead of touching the chain.
 *
 * What is removed, and what replaces it:
 *  - the 32-byte outpoint txid becomes (height, tx index, vout) when the parent
 *    transaction is in an earlier block of the store; a txid outside the store is
 *    kept verbatim, so an archive that starts above genesis still round-trips, and
 *    so is a parent in the same block, which cannot be looked up while that very
 *    block is being rebuilt;
 *  - every script, witness item and signature is interned in a per-frame
 *    dictionary, so repeated pubkeys and script templates cost one id;
 *  - canonical DER signatures are stored as (r, s, sighash); non-canonical ones
 *    stay raw (see [DerSignature]).
 *
 * Nothing here is lossy: [decodeBlock] rebuilds the exact wire bytes, and the
 * engine's tests compare SHA-256 of the input and the rebuilt block.
 */
object FrameFormat {
    val MAGIC = byteArrayOf(0x50, 0x43, 0x4c, 0x46) // "PCLF"
    const val VERSION = 1
    const val BLOCKS_PER_FRAME = 16

    private const val BLOB_FORM_RAW = 0
    private const val BLOB_FORM_SIGNATURE = 1
    private const val BLOB_FORM_PUSHED_SIGNATURE = 2

    private const val OUTPOINT_NULL = 0
    private const val OUTPOINT_REF = 1
    private const val OUTPOINT_RAW = 2

    private class BlobEntry(val form: Int, val payload: ByteArray)

    private class BlobKey(val form: Int, val payload: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is BlobKey && other.form == form && other.payload.contentEquals(payload)

        override fun hashCode(): Int = 31 * form + payload.contentHashCode()
    }

    private class BlobDictionary {
        private val ids = HashMap<BlobKey, Int>()
        private val entries = ArrayList<BlobEntry>()

        fun idOfScript(script: ByteArray): Int {
            val compact = DerSignature.compactScript(script)
            if (compact != null) {
                val payload = MutableByteSink(66)
                payload.writeByte(compact.pushOpcode)
                payload.write(compact.signature.r)
                payload.write(compact.signature.s)
                payload.writeByte(compact.signature.sighash)
                return idOf(BLOB_FORM_PUSHED_SIGNATURE, payload.toByteArray())
            }
            return idOf(BLOB_FORM_RAW, script)
        }

        fun idOfWitnessItem(item: ByteArray): Int {
            val compact = DerSignature.compact(item)
            if (compact != null) {
                val payload = MutableByteSink(65)
                payload.write(compact.r)
                payload.write(compact.s)
                payload.writeByte(compact.sighash)
                return idOf(BLOB_FORM_SIGNATURE, payload.toByteArray())
            }
            return idOf(BLOB_FORM_RAW, item)
        }

        private fun idOf(form: Int, payload: ByteArray): Int {
            val key = BlobKey(form, payload)
            ids[key]?.let { return it }
            val id = entries.size
            ids[key] = id
            entries.add(BlobEntry(form, payload))
            return id
        }

        fun buildSection(): ByteArray {
            val out = MutableByteSink(entries.size * 24)
            out.writeCompactSize(entries.size.toLong())
            for (entry in entries) {
                out.writeByte(entry.form)
                if (entry.form == BLOB_FORM_RAW) out.writeCompactSize(entry.payload.size.toLong())
                out.write(entry.payload)
            }
            return out.toByteArray()
        }
    }

    /**
     * Encodes [blocks] into one uncompressed frame payload.
     *
     * [refLookup] answers whether a parent transaction is in the store, which
     * decides between a 12-byte reference and a 36-byte raw outpoint.
     */
    fun encode(blocks: List<Block>, refLookup: OutpointRefLookup): ByteArray =
        encodeEach(blocks) { refLookup }

    /** [encode] with a lookup of its own for every block, given its place in the frame. */
    fun encodeEach(blocks: List<Block>, refLookupFor: (Int) -> OutpointRefLookup): ByteArray {
        require(blocks.size <= BLOCKS_PER_FRAME) { "a frame holds at most $BLOCKS_PER_FRAME blocks" }
        val dictionary = BlobDictionary()
        val records = ArrayList<ByteArray>(blocks.size)
        for ((index, block) in blocks.withIndex()) {
            val out = MutableByteSink(2048)
            writeBlock(out, block, dictionary, refLookupFor(index))
            records.add(out.toByteArray())
        }
        val header = MutableByteSink(64)
        header.write(MAGIC)
        header.writeByte(VERSION)
        header.writeByte(blocks.size)
        header.write(dictionary.buildSection())
        val total = header.size + records.sumOf { it.size }
        val payload = MutableByteSink(total)
        payload.write(header.toByteArray())
        for (record in records) payload.write(record)
        return payload.toByteArray()
    }

    /** The offset of every block record inside an encoded payload. */
    fun blockOffsets(payload: ByteArray): IntArray = FrameReader(payload).blockOffsets()

    /**
     * Reads one block out of an encoded payload. [blockOffset] is an offset from
     * the frame index; the payload is the whole frame, so this is independent of
     * how the frame was stored.
     */
    fun decodeBlock(payload: ByteArray, blockOffset: Int, resolver: TxidResolver): Block =
        FrameReader(payload).blockAt(blockOffset, resolver)

    /** Decodes every block in a frame, in order. */
    fun decodeAll(payload: ByteArray, resolver: TxidResolver): List<Block> {
        val reader = FrameReader(payload)
        return reader.blockOffsets().map { reader.blockAt(it, resolver) }
    }

    private fun writeBlock(
        out: MutableByteSink,
        block: Block,
        dictionary: BlobDictionary,
        refLookup: OutpointRefLookup
    ) {
        out.write(block.header.serialize())
        out.writeCompactSize(block.transactions.size.toLong())
        for (transaction in block.transactions) {
            out.writeIntLe(transaction.version)
            out.writeIntLe(transaction.lockTime)
            out.writeCompactSize(transaction.inputs.size.toLong())
            for (input in transaction.inputs) {
                when {
                    input.isCoinbase -> out.writeByte(OUTPOINT_NULL)
                    else -> {
                        val reference = refLookup.refOf(input.prevTxid)
                        if (reference != null) {
                            out.writeByte(OUTPOINT_REF)
                            out.writeIntLe(reference.height.toInt())
                            out.writeIntLe(reference.txIndex)
                            out.writeIntLe(input.prevVout)
                        } else {
                            out.writeByte(OUTPOINT_RAW)
                            out.write(input.prevTxid)
                            out.writeIntLe(input.prevVout)
                        }
                    }
                }
                out.writeIntLe(dictionary.idOfScript(input.scriptSig))
                out.writeIntLe(input.sequence)
            }
            out.writeCompactSize(transaction.outputs.size.toLong())
            for (output in transaction.outputs) {
                out.writeLongLe(output.value)
                out.writeIntLe(dictionary.idOfScript(output.scriptPubKey))
            }
            if (transaction.witnessSerialization) {
                out.writeByte(1)
                for (index in transaction.inputs.indices) {
                    val stack = transaction.witnesses.getOrElse(index) { emptyList() }
                    out.writeCompactSize(stack.size.toLong())
                    for (item in stack) out.writeIntLe(dictionary.idOfWitnessItem(item))
                }
            } else {
                out.writeByte(0)
            }
        }
    }

    class FrameReader(private val payload: ByteArray) {
        private val dictionary = ArrayList<BlobEntry>()
        private val blockStarts = ArrayList<Int>()

        init {
            val cursor = ByteCursor(payload)
            require(cursor.readBytes(4).contentEquals(MAGIC)) { "not a PocketCore Archive frame" }
            require(cursor.readByte() == VERSION) { "unsupported frame version" }
            val blockCount = cursor.readByte()
            require(blockCount in 0..BLOCKS_PER_FRAME) { "frame block count $blockCount" }
            val blobCount = cursor.readCount(5_000_000)
            repeat(blobCount) {
                val form = cursor.readByte()
                when (form) {
                    BLOB_FORM_SIGNATURE -> dictionary.add(BlobEntry(form, cursor.readBytes(65)))
                    BLOB_FORM_PUSHED_SIGNATURE -> dictionary.add(BlobEntry(form, cursor.readBytes(66)))
                    BLOB_FORM_RAW -> {
                        val length = cursor.readCount(100_000_000)
                        dictionary.add(BlobEntry(form, cursor.readBytes(length)))
                    }
                    else -> throw FrameFormatException("unknown blob form $form")
                }
            }
            repeat(blockCount) {
                blockStarts.add(cursor.offset)
                skipBlock(cursor)
            }
            require(cursor.remaining == 0) { "trailing bytes after the last frame block" }
        }

        private fun skipBlock(cursor: ByteCursor) {
            cursor.skip(80)
            val txCount = cursor.readCount(1_000_000)
            repeat(txCount) {
                cursor.readIntLe() // version
                cursor.readIntLe() // lock time
                val inputCount = cursor.readCount(1_000_000)
                repeat(inputCount) {
                    when (cursor.readByte()) {
                        OUTPOINT_NULL -> Unit
                        OUTPOINT_REF -> cursor.skip(12)
                        OUTPOINT_RAW -> cursor.skip(36)
                        else -> throw FrameFormatException("bad outpoint kind")
                    }
                    cursor.readIntLe() // script id
                    cursor.readIntLe() // sequence
                }
                val outputCount = cursor.readCount(1_000_000)
                repeat(outputCount) {
                    cursor.readLongLe() // value
                    cursor.readIntLe() // script id
                }
                if (cursor.readByte() == 1) {
                    repeat(inputCount) {
                        val items = cursor.readCount(1_000_000)
                        repeat(items) { cursor.readIntLe() }
                    }
                }
            }
        }

        fun blockOffsets(): IntArray = blockStarts.toIntArray()

        fun blockCount(): Int = blockStarts.size

        fun blockAt(offset: Int, resolver: TxidResolver): Block {
            require(offset in payload.indices) { "block offset $offset outside frame" }
            val cursor = ByteCursor(payload, offset)
            val header = BlockHeader(
                version = cursor.readIntLe(),
                prevHash = cursor.readBytes(32),
                merkleRoot = cursor.readBytes(32),
                time = cursor.readIntLe(),
                bits = cursor.readIntLe(),
                nonce = cursor.readIntLe()
            )
            val txCount = cursor.readCount(1_000_000)
            val transactions = ArrayList<Transaction>(txCount)
            repeat(txCount) { transactions.add(readTransaction(cursor, resolver)) }
            return Block(header, transactions)
        }

        fun blockAt(index: Int, resolver: TxidResolver, offsets: IntArray): Block =
            blockAt(offsets[index], resolver)

        private fun readTransaction(cursor: ByteCursor, resolver: TxidResolver): Transaction {
            val version = cursor.readIntLe()
            val lockTime = cursor.readIntLe()
            val inputCount = cursor.readCount(1_000_000)
            val inputs = ArrayList<TxInput>(inputCount)
            repeat(inputCount) {
                val kind = cursor.readByte()
                val input = when (kind) {
                    OUTPOINT_NULL -> {
                        val scriptId = cursor.readIntLe()
                        val sequence = cursor.readIntLe()
                        TxInput(ByteArray(32), -1, scriptOf(scriptId), sequence)
                    }
                    OUTPOINT_REF -> {
                        val height = cursor.readIntLe().toLong() and 0xffffffffL
                        val txIndex = cursor.readIntLe()
                        val vout = cursor.readIntLe()
                        val txid = resolver.txidOf(TxRef(height, txIndex))
                        val scriptId = cursor.readIntLe()
                        val sequence = cursor.readIntLe()
                        TxInput(txid, vout, scriptOf(scriptId), sequence)
                    }
                    OUTPOINT_RAW -> {
                        val txid = cursor.readBytes(32)
                        val vout = cursor.readIntLe()
                        val scriptId = cursor.readIntLe()
                        val sequence = cursor.readIntLe()
                        TxInput(txid, vout, scriptOf(scriptId), sequence)
                    }
                    else -> throw FrameFormatException("bad outpoint kind $kind")
                }
                inputs.add(input)
            }
            val outputCount = cursor.readCount(1_000_000)
            val outputs = ArrayList<TxOutput>(outputCount)
            repeat(outputCount) {
                val value = cursor.readLongLe()
                outputs.add(TxOutput(value, scriptOf(cursor.readIntLe())))
            }
            val witnessFlag = cursor.readByte() == 1
            val witnesses = ArrayList<List<ByteArray>>(inputs.size)
            if (witnessFlag) {
                repeat(inputs.size) {
                    val items = cursor.readCount(1_000_000)
                    val stack = ArrayList<ByteArray>(items)
                    repeat(items) { stack.add(witnessItemOf(cursor.readIntLe())) }
                    witnesses.add(stack)
                }
            }
            return Transaction(version, inputs, outputs, witnesses, lockTime, witnessFlag)
        }

        private fun scriptOf(id: Int): ByteArray {
            val entry = entryOf(id)
            return when (entry.form) {
                BLOB_FORM_PUSHED_SIGNATURE -> {
                    val compact = DerSignature.Compact(
                        entry.payload.copyOfRange(1, 33),
                        entry.payload.copyOfRange(33, 65),
                        entry.payload[65].toInt() and 0xff
                    )
                    DerSignature.encodeScript(
                        DerSignature.CompactScript(entry.payload[0].toInt() and 0xff, compact)
                    )
                }
                else -> entry.payload
            }
        }

        private fun witnessItemOf(id: Int): ByteArray {
            val entry = entryOf(id)
            return when (entry.form) {
                BLOB_FORM_SIGNATURE -> DerSignature.encode(
                    DerSignature.Compact(
                        entry.payload.copyOfRange(0, 32),
                        entry.payload.copyOfRange(32, 64),
                        entry.payload[64].toInt() and 0xff
                    )
                )
                else -> entry.payload
            }
        }

        private fun entryOf(id: Int): BlobEntry {
            require(id in dictionary.indices) { "blob id $id outside dictionary" }
            return dictionary[id]
        }
    }
}

class FrameFormatException(message: String) : IllegalStateException(message)

/** The codecs a frame can be written with; the archive header records which one. */
enum class FrameCodecId(val wireId: Int) {
    NONE(0),
    /** Reserved for the shipping zstd codec (JNI); the prototype does not write it. */
    ZSTD(1),
    /** The prototype codec: java.util.zip Deflater, level 9, raw stream. */
    DEFLATE(2);

    companion object {
        fun of(wireId: Int): FrameCodecId =
            entries.firstOrNull { it.wireId == wireId }
                ?: throw FrameFormatException("unknown frame codec $wireId")
    }
}

interface FrameCompressor {
    val id: FrameCodecId
    fun compress(frame: ByteArray): ByteArray
    fun decompress(data: ByteArray): ByteArray
}

/**
 * A working codec for the prototype, so the frame path can be tested end to end
 * on a phone and in a unit test without a native library. The shipping codec
 * (zstd with era dictionaries, measured at about 1.4x on Ordinals-era blocks)
 * plugs in behind the same interface and is identified by [FrameCodecId.ZSTD];
 * frames written with this one stay readable because the codec id travels with
 * the archive.
 */
object DeflateFrameCompressor : FrameCompressor {
    override val id: FrameCodecId = FrameCodecId.DEFLATE

    override fun compress(frame: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater(9, true)
        try {
            deflater.setInput(frame)
            deflater.finish()
            val out = java.io.ByteArrayOutputStream(frame.size / 2 + 64)
            val buffer = ByteArray(64 * 1024)
            while (!deflater.finished()) {
                val produced = deflater.deflate(buffer)
                out.write(buffer, 0, produced)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    override fun decompress(data: ByteArray): ByteArray {
        val inflater = java.util.zip.Inflater(true)
        try {
            inflater.setInput(data)
            val out = java.io.ByteArrayOutputStream(data.size * 4)
            val buffer = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val produced = inflater.inflate(buffer)
                if (produced == 0) {
                    if (inflater.needsInput()) throw FrameFormatException("truncated frame")
                    if (inflater.needsDictionary()) throw FrameFormatException("frame needs a dictionary")
                }
                out.write(buffer, 0, produced)
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}

/** Identity codec, used to measure the re-encoded payload without compression. */
object NoFrameCompressor : FrameCompressor {
    override val id: FrameCodecId = FrameCodecId.NONE
    override fun compress(frame: ByteArray): ByteArray = frame
    override fun decompress(data: ByteArray): ByteArray = data
}

fun compressorFor(id: FrameCodecId): FrameCompressor = when (id) {
    FrameCodecId.NONE -> NoFrameCompressor
    FrameCodecId.DEFLATE -> DeflateFrameCompressor
    FrameCodecId.ZSTD -> throw FrameFormatException(
        "zstd frames need the native codec, which this prototype build does not bundle"
    )
}
