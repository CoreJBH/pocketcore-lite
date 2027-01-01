package com.corejbh.pocketcorelite.core

import java.io.File
import java.io.RandomAccessFile

/**
 * The re-encoded block archive on disk.
 *
 * Two files, both rewritten only at their tail while blocks are appended:
 *
 *  - `archive.dat`: an 8-byte header (magic, version, codec, blocks per frame)
 *    followed by compressed 16-block frames.
 *  - `frames.idx`: a 14-byte header (magic, version, blocks per frame, frame
 *    count, first height) followed by one fixed entry per frame:
 *    `frameOffset` 8 bytes, `frameSize` 4 bytes, then one 4-byte block offset
 *    per block in the frame. An unused block slot carries -1, which is how a
 *    final short frame is described without a second count.
 *
 * `rev*.dat` is not part of this store at all. The undo data Core writes for a
 * block belongs to validating the next 288 blocks; once those are buried it is
 * dead weight to an archive that serves old blocks, and the store never writes
 * it.
 *
 * The store refuses to append a block out of order and refuses to decode a frame
 * whose dictionary or offsets do not line up; a frame that cannot be rebuilt
 * byte for byte is an error, not a shorter block.
 */
class ReencodedBlockStore(
    val directory: File,
    val compressor: FrameCompressor = DeflateFrameCompressor,
    val blocksPerFrame: Int = FrameFormat.BLOCKS_PER_FRAME
) {
    private class FrameEntry(
        val index: Int,
        val offset: Long,
        val size: Int,
        val blockOffsets: IntArray,
        val firstHeight: Long,
        val rawBytes: Long,
        val payloadBytes: Int
    ) {
        val blockCount: Int get() = blockOffsets.count { it >= 0 }
        val lastHeight: Long get() = firstHeight + blockCount - 1

        fun offsetOf(height: Long): Int? {
            val slot = (height - firstHeight).toInt()
            if (slot < 0 || slot >= blockOffsets.size) return null
            val value = blockOffsets[slot]
            return if (value >= 0) value else null
        }
    }

    private class TxidKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is TxidKey && other.bytes.contentEquals(bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    private val archiveFile = File(directory, ARCHIVE_NAME)
    private val indexFile = File(directory, INDEX_NAME)
    private val frames = ArrayList<FrameEntry>()
    private val pendingBlocks = ArrayList<Block>()
    private val pendingRawBytes = ArrayList<Long>()
    private val txRefs = HashMap<TxidKey, TxRef>()
    private val frameCache = object : LinkedHashMap<Int, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean = size > 4
    }
    private val resolving = HashSet<Long>()

    var firstHeight: Long = 0L
        private set
    var nextHeight: Long = 0L
        private set

    /**
     * The references a block at [height] may use: transactions of earlier blocks,
     * from [from] on.
     *
     * A parent in the same block is spent often in real blocks, and a reference to
     * it could never be read back: finding its txid needs the block that is being
     * rebuilt. Such an outpoint keeps its txid.
     */
    private fun refsBefore(height: Long, from: Long) = OutpointRefLookup { txid ->
        txRefs[TxidKey(txid)]?.takeIf { it.height in from until height }
    }

    private val resolver = TxidResolver { ref ->
        if (ref.height in resolving) {
            throw FrameFormatException("outpoint reference forms a cycle at ${ref.height}")
        }
        val parent = readBlock(ref.height)
        parent.transactions.getOrNull(ref.txIndex)?.txid()
            ?: throw FrameFormatException("tx ${ref.height}:${ref.txIndex} does not exist")
    }

    init {
        require(blocksPerFrame in 1..FrameFormat.BLOCKS_PER_FRAME) {
            "blocksPerFrame must be 1..${FrameFormat.BLOCKS_PER_FRAME}"
        }
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        if (indexFile.isFile && archiveFile.isFile) {
            load()
        } else {
            archiveFile.writeBytes(archiveHeader())
            indexFile.writeBytes(emptyIndex())
        }
    }

    // ---------------------------------------------------------------- writing

    /** Appends one block at [height], which must be the next height in the store. */
    @Synchronized
    fun append(height: Long, block: Block) {
        require(height == nextHeight) { "expected height $nextHeight, got $height" }
        // Frames are addressed by arithmetic (height - firstHeight) / 16, which
        // is only true while every frame but the last is full. A short frame is
        // therefore the end of the archive until it is pruned.
        val last = frames.lastOrNull()
        check(last == null || last.blockCount == blocksPerFrame || pendingBlocks.isNotEmpty()) {
            "cannot append height $height after the short frame ${last!!.firstHeight}..${last.lastHeight}"
        }
        if (frames.isEmpty() && pendingBlocks.isEmpty()) firstHeight = height
        pendingBlocks.add(block)
        pendingRawBytes.add(block.serialize().size.toLong())
        registerTransactions(block, height)
        nextHeight = height + 1
        if (pendingBlocks.size == blocksPerFrame) flush()
    }

    /** Writes the final, possibly short, frame. */
    @Synchronized
    fun flush() {
        if (pendingBlocks.isEmpty()) return
        val first = nextHeight - pendingBlocks.size
        val payload = FrameFormat.encodeEach(pendingBlocks) { refsBefore(first + it, firstHeight) }
        val offsets = FrameFormat.blockOffsets(payload)
        val compressed = compressor.compress(payload)
        val entryOffset = archiveFile.length()
        RandomAccessFile(archiveFile, "rw").use { file ->
            file.seek(entryOffset)
            file.write(compressed)
        }
        val slots = IntArray(blocksPerFrame) { -1 }
        for (index in offsets.indices) slots[index] = offsets[index]
        frames.add(
            FrameEntry(
                index = frames.size,
                offset = entryOffset,
                size = compressed.size,
                blockOffsets = slots,
                firstHeight = first,
                rawBytes = pendingRawBytes.sum(),
                payloadBytes = payload.size
            )
        )
        pendingBlocks.clear()
        pendingRawBytes.clear()
        writeIndex()
    }

    private fun registerTransactions(block: Block, height: Long) {
        block.transactions.forEachIndexed { index, transaction ->
            txRefs[TxidKey(transaction.txid())] = TxRef(height, index)
        }
    }

    // ---------------------------------------------------------------- reading

    /** The exact wire bytes of a stored block. */
    @Synchronized
    fun readRawBlock(height: Long): ByteArray {
        flush()
        return readBlock(height).serialize()
    }

    @Synchronized
    fun readBlock(height: Long): Block {
        require(height in firstHeight until nextHeight) {
            "height $height is not in this archive ($firstHeight..${nextHeight - 1})"
        }
        val frameIndex = ((height - firstHeight) / blocksPerFrame).toInt()
        val entry = frames.getOrNull(frameIndex)
            ?: throw FrameFormatException("frame $frameIndex is missing")
        val offset = entry.offsetOf(height)
            ?: throw FrameFormatException("height $height is marked empty in frame $frameIndex")
        val payload = loadFrame(frameIndex, entry)
        resolving.add(height)
        try {
            return FrameFormat.decodeBlock(payload, offset, resolver)
        } finally {
            resolving.remove(height)
        }
    }

    private fun loadFrame(frameIndex: Int, entry: FrameEntry): ByteArray {
        frameCache[frameIndex]?.let { return it }
        val compressed = ByteArray(entry.size)
        RandomAccessFile(archiveFile, "r").use { file ->
            file.seek(entry.offset)
            file.readFully(compressed)
        }
        val payload = compressor.decompress(compressed)
        frameCache[frameIndex] = payload
        return payload
    }

    /**
     * Rebuilds a block and checks it against the SHA-256 the caller measured
     * before the block was stored. True means the archive reproduced the block
     * exactly: same bytes, and the rebuilt transactions still hash to the block's
     * own merkle root.
     */
    @Synchronized
    fun verify(height: Long, expectedSha256: ByteArray): Boolean {
        val rebuilt = readRawBlock(height)
        val block = readBlock(height)
        return Hashes.sha256(rebuilt).contentEquals(expectedSha256) &&
            block.computedMerkleRoot().contentEquals(block.header.merkleRoot)
    }

    @Synchronized
    fun contains(height: Long): Boolean {
        if (height < firstHeight || height >= nextHeight) return false
        val frameIndex = ((height - firstHeight) / blocksPerFrame).toInt()
        val entry = frames.getOrNull(frameIndex) ?: return false
        return entry.offsetOf(height) != null
    }

    // ---------------------------------------------------------------- pruning

    /**
     * Deletes every frame whose blocks all sit below [keepFromHeight].
     *
     * A frame that straddles the boundary is kept whole: a frame's dictionary
     * belongs to all sixteen blocks in it, so half a frame is not addressable.
     * The archive and the index are rewritten with the first surviving frame as
     * the new base height. The surviving frames are encoded again, because an input
     * that refers to a deleted block has to carry its txid from now on. Both files
     * are complete beside the old ones before either is replaced, so a frame that
     * cannot be read leaves the archive as it was. Returns the bytes freed on disk.
     */
    @Synchronized
    fun pruneBelow(keepFromHeight: Long): Long {
        flush()
        val before = archiveFile.length() + indexFile.length()
        val keep = frames.filter { it.lastHeight >= keepFromHeight }
        if (keep.isEmpty()) {
            clear()
            return before - (archiveFile.length() + indexFile.length())
        }
        val base = keep.first().firstHeight
        val tempArchive = File(directory, "$ARCHIVE_NAME.tmp")
        val newEntries = ArrayList<FrameEntry>(keep.size)
        RandomAccessFile(tempArchive, "rw").use { out ->
            out.setLength(0)
            out.write(archiveHeader())
            for ((newIndex, frame) in keep.withIndex()) {
                val offset = out.length()
                val blocks = (frame.firstHeight..frame.lastHeight).map { readBlock(it) }
                val payload = FrameFormat.encodeEach(blocks) { refsBefore(frame.firstHeight + it, base) }
                val offsets = FrameFormat.blockOffsets(payload)
                val bytes = compressor.compress(payload)
                out.write(bytes)
                newEntries.add(
                    FrameEntry(
                        index = newIndex,
                        offset = offset,
                        size = bytes.size,
                        blockOffsets = IntArray(blocksPerFrame) { offsets.getOrElse(it) { -1 } },
                        firstHeight = frame.firstHeight,
                        rawBytes = frame.rawBytes,
                        payloadBytes = payload.size
                    )
                )
            }
        }
        val tempIndex = File(directory, "$INDEX_NAME.tmp")
        tempIndex.writeBytes(indexBytes(newEntries, base))
        replace(tempArchive, archiveFile)
        replace(tempIndex, indexFile)
        frames.clear()
        frames.addAll(newEntries)
        frameCache.clear()
        firstHeight = base
        rebuildTxRefs()
        return before - (archiveFile.length() + indexFile.length())
    }

    /** Removes everything; the store is empty and continues at the current tip. */
    @Synchronized
    fun clear() {
        frames.clear()
        pendingBlocks.clear()
        pendingRawBytes.clear()
        txRefs.clear()
        frameCache.clear()
        archiveFile.writeBytes(archiveHeader())
        indexFile.writeBytes(emptyIndex())
    }

    /** Removes everything and starts over at height 0. */
    @Synchronized
    fun reset() {
        clear()
        firstHeight = 0L
        nextHeight = 0L
        writeIndex()
    }

    // ---------------------------------------------------------------- stats

    @Synchronized
    fun stats(): StoreStats {
        val archiveBytes = if (archiveFile.isFile) (archiveFile.length() - ARCHIVE_HEADER_SIZE).coerceAtLeast(0) else 0
        val indexBytes = if (indexFile.isFile) indexFile.length() else 0
        val blocks = frames.sumOf { it.blockCount }.toLong()
        val rawBytes = frames.sumOf { it.rawBytes }
        val payloadBytes = frames.sumOf { it.payloadBytes.toLong() }
        val stored = archiveBytes + indexBytes
        return StoreStats(
            blockCount = blocks,
            frameCount = frames.size,
            rawBytes = rawBytes,
            payloadBytes = payloadBytes,
            archiveBytes = archiveBytes,
            indexBytes = indexBytes,
            firstHeight = firstHeight,
            lastHeight = if (blocks > 0) firstHeight + blocks - 1 else -1,
            compressionRatio = if (stored > 0) rawBytes.toDouble() / stored.toDouble() else 0.0,
            payloadRatio = if (payloadBytes > 0) rawBytes.toDouble() / payloadBytes.toDouble() else 0.0
        )
    }

    @Synchronized
    fun frameCount(): Int = frames.size

    @Synchronized
    fun frameRanges(): List<LongRange> = frames.map { it.firstHeight..it.lastHeight }

    @Synchronized
    fun close() {
        flush()
    }

    // ---------------------------------------------------------------- index IO

    private fun archiveHeader(): ByteArray {
        val out = MutableByteSink(ARCHIVE_HEADER_SIZE)
        out.write(ARCHIVE_MAGIC)
        out.writeByte(ARCHIVE_VERSION)
        out.writeByte(compressor.id.wireId)
        out.writeByte(blocksPerFrame)
        out.writeByte(0)
        return out.toByteArray()
    }

    private fun emptyIndex(): ByteArray {
        val out = MutableByteSink(FrameIndexFormat.HEADER_SIZE)
        out.write(FrameIndexFormat.MAGIC)
        out.writeByte(FrameIndexFormat.VERSION)
        out.writeByte(blocksPerFrame)
        out.writeIntLe(0)
        out.writeIntLe(firstHeight.toInt())
        return out.toByteArray()
    }

    private fun replace(source: File, target: File) {
        if (source.renameTo(target)) return
        source.copyTo(target, overwrite = true)
        source.delete()
    }

    private fun writeIndex() = indexFile.writeBytes(indexBytes(frames, firstHeight))

    private fun indexBytes(frames: List<FrameEntry>, firstHeight: Long): ByteArray {
        val out = MutableByteSink(
            FrameIndexFormat.HEADER_SIZE + frames.size * FrameIndexFormat.entrySize(blocksPerFrame)
        )
        out.write(FrameIndexFormat.MAGIC)
        out.writeByte(FrameIndexFormat.VERSION)
        out.writeByte(blocksPerFrame)
        out.writeIntLe(frames.size)
        out.writeIntLe(firstHeight.toInt())
        for (frame in frames) {
            out.writeLongLe(frame.offset)
            out.writeIntLe(frame.size)
            for (slot in frame.blockOffsets) out.writeIntLe(slot)
        }
        return out.toByteArray()
    }

    private fun load() {
        val archiveBytes = archiveFile.readBytes()
        require(archiveBytes.size >= ARCHIVE_HEADER_SIZE) { "archive header is truncated" }
        val archiveCursor = ByteCursor(archiveBytes)
        require(archiveCursor.readBytes(4).contentEquals(ARCHIVE_MAGIC)) { "not a Lite archive" }
        require(archiveCursor.readByte() == ARCHIVE_VERSION) { "unsupported archive version" }
        val codec = FrameCodecId.of(archiveCursor.readByte())
        require(codec == compressor.id) {
            "archive was written with $codec, the store was opened with ${compressor.id}"
        }
        val storedBlocksPerFrame = archiveCursor.readByte()
        require(storedBlocksPerFrame == blocksPerFrame) {
            "archive holds $storedBlocksPerFrame blocks per frame, store is set to $blocksPerFrame"
        }

        val indexCursor = ByteCursor(indexFile.readBytes())
        require(indexCursor.readBytes(4).contentEquals(FrameIndexFormat.MAGIC)) { "not a Lite index" }
        require(indexCursor.readByte() == FrameIndexFormat.VERSION) { "unsupported index version" }
        require(indexCursor.readByte() == blocksPerFrame) { "index/store frame size disagree" }
        val frameCount = indexCursor.readIntLe()
        require(frameCount >= 0) { "negative frame count" }
        firstHeight = indexCursor.readIntLe().toLong() and 0xffffffffL
        repeat(frameCount) { index ->
            val offset = indexCursor.readLongLe()
            val size = indexCursor.readIntLe()
            val slots = IntArray(blocksPerFrame) { indexCursor.readIntLe() }
            frames.add(
                FrameEntry(
                    index = index,
                    offset = offset,
                    size = size,
                    blockOffsets = slots,
                    firstHeight = firstHeight + index.toLong() * blocksPerFrame,
                    rawBytes = 0L,
                    payloadBytes = 0
                )
            )
        }
        require(frames.dropLast(1).all { it.blockCount == blocksPerFrame }) {
            "an archive may hold a short frame only at its end"
        }
        val last = frames.lastOrNull()
        nextHeight = if (last == null) firstHeight else last.lastHeight + 1
        rebuildTxRefs()
    }

    /**
     * Rebuilds the txid map the outpoint references need, and the per-frame raw
     * and payload sizes the stats report. A prototype archive is small enough to
     * scan at open; a shipping store persists the tx index beside the frames
     * instead (the design's 6-8 GB transaction offset index).
     */
    private fun rebuildTxRefs() {
        txRefs.clear()
        frameCache.clear()
        for (frameIndex in frames.indices) {
            val frame = frames[frameIndex]
            val payload = runCatching { loadFrame(frameIndex, frame) }.getOrNull() ?: continue
            var raw = 0L
            for (height in frame.firstHeight..frame.lastHeight) {
                val offset = frame.offsetOf(height) ?: continue
                val block = FrameFormat.decodeBlock(payload, offset, resolver)
                raw += block.serialize().size
                registerTransactions(block, height)
            }
            frames[frameIndex] = FrameEntry(
                frame.index,
                frame.offset,
                frame.size,
                frame.blockOffsets,
                frame.firstHeight,
                raw,
                payload.size
            )
        }
    }

    companion object {
        const val ARCHIVE_NAME = "archive.dat"
        const val INDEX_NAME = "frames.idx"
        val ARCHIVE_MAGIC = byteArrayOf(0x50, 0x43, 0x4c, 0x41) // "PCLA"
        const val ARCHIVE_VERSION = 1
        const val ARCHIVE_HEADER_SIZE = 8

        /**
         * An empty store at height 0, whatever [directory] held before.
         *
         * For an archive that is built again from its source each time. The old
         * files are deleted unread, because a write that was cut off can leave one
         * empty or half written, and opening such a file is an error.
         */
        fun startOver(directory: File): ReencodedBlockStore {
            for (name in listOf(ARCHIVE_NAME, INDEX_NAME, "$ARCHIVE_NAME.tmp", "$INDEX_NAME.tmp")) {
                val file = File(directory, name)
                check(!file.exists() || file.delete()) { "cannot delete $file" }
            }
            return ReencodedBlockStore(directory)
        }
    }
}

/** The fixed widths of the frame index, kept here so a test can assert them. */
object FrameIndexFormat {
    val MAGIC = byteArrayOf(0x50, 0x43, 0x4c, 0x58) // "PCLX"
    const val VERSION = 1
    const val HEADER_SIZE = 14
    const val FRAME_OFFSET_BYTES = 8
    const val FRAME_SIZE_BYTES = 4
    const val BLOCK_OFFSET_BYTES = 4

    fun entrySize(blocksPerFrame: Int): Int =
        FRAME_OFFSET_BYTES + FRAME_SIZE_BYTES + blocksPerFrame * BLOCK_OFFSET_BYTES
}

data class StoreStats(
    val blockCount: Long,
    val frameCount: Int,
    val rawBytes: Long,
    val payloadBytes: Long,
    val archiveBytes: Long,
    val indexBytes: Long,
    val firstHeight: Long,
    val lastHeight: Long,
    /** Raw block bytes divided by everything the archive occupies (frames + index). */
    val compressionRatio: Double,
    /** Raw block bytes divided by the re-encoded, uncompressed payload. */
    val payloadRatio: Double
) {
    val storedBytes: Long get() = archiveBytes + indexBytes
}
