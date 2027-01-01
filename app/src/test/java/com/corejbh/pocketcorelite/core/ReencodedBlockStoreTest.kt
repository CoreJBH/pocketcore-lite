package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The archive on disk: 16-block frames, the 76-byte index entry, random access,
 * pruning and reopening.
 */
class ReencodedBlockStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun vector(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/blocks/$name.hex")
            ?: error("missing vector $name")
        return Hashes.fromHex(stream.bufferedReader().use { it.readText() }.trim())
    }

    private fun sampleBlocks(): List<ByteArray> = listOf(
        vector("00-mainnet-0"),
        vector("01-mainnet-170"),
        vector("02-mainnet-100000"),
        vector("03-witness-sample")
    )

    private fun newStore(dir: File = temporary.newFolder()) = ReencodedBlockStore(dir)

    @Test
    fun `an archive writes one frame and a fixed index entry`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        sampleBlocks().forEachIndexed { height, bytes ->
            store.append(height.toLong(), Block.parse(bytes))
        }
        store.flush()

        assertEquals(1, store.frameCount())
        assertEquals(4, store.stats().blockCount)
        assertTrue(File(dir, ReencodedBlockStore.ARCHIVE_NAME).isFile)
        assertTrue(File(dir, ReencodedBlockStore.INDEX_NAME).isFile)
        assertEquals(14 + 76, File(dir, ReencodedBlockStore.INDEX_NAME).length().toInt())
        val header = File(dir, ReencodedBlockStore.ARCHIVE_NAME).readBytes().copyOfRange(0, 4)
        assertArrayEquals(ReencodedBlockStore.ARCHIVE_MAGIC, header)
        // No undo files: the archive never writes rev*.dat.
        assertTrue(
            dir.listFiles()!!.map { it.name }.none { it.startsWith("rev") && it.endsWith(".dat") }
        )
    }

    @Test
    fun `every stored block rebuilds to its hash`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val blocks = sampleBlocks()
        blocks.forEachIndexed { height, bytes -> store.append(height.toLong(), Block.parse(bytes)) }
        store.flush()
        blocks.forEachIndexed { height, bytes ->
            assertArrayEquals(bytes, store.readRawBlock(height.toLong()))
            assertTrue(store.verify(height.toLong(), Hashes.sha256(bytes)))
            assertFalse(store.verify(height.toLong(), ByteArray(32)))
        }
        assertTrue(store.stats().storedBytes > 0)
        assertTrue("deflate should beat raw here", store.stats().compressionRatio > 1.0)
    }

    @Test
    fun `a second frame is addressable without reading the first`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val blocks = sampleBlocks()
        val extra = blocks[2]
        // A full first frame (16 blocks), then a short second frame.
        for (height in 0L..3L) store.append(height, Block.parse(blocks[height.toInt()]))
        for (height in 4L..15L) store.append(height, Block.parse(extra))
        store.flush()
        for (height in 16L..19L) store.append(height, Block.parse(extra))
        store.flush()
        assertEquals(2, store.frameCount())
        assertEquals(listOf(0L..15L, 16L..19L), store.frameRanges())
        assertArrayEquals(extra, store.readRawBlock(12))
        assertArrayEquals(extra, store.readRawBlock(18))
    }

    @Test
    fun `pruning deletes the oldest frame and frees its room`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val blocks = sampleBlocks()
        val extra = blocks[2]
        for (height in 0L..3L) store.append(height, Block.parse(blocks[height.toInt()]))
        for (height in 4L..15L) store.append(height, Block.parse(extra))
        store.flush()
        for (height in 16L..19L) store.append(height, Block.parse(extra))
        store.flush()
        val before = store.stats().storedBytes
        val freed = store.pruneBelow(16L)
        assertTrue("pruning should free room", freed > 0)
        assertTrue(store.stats().storedBytes < before)
        assertFalse(store.contains(0))
        assertTrue(store.contains(16))
        assertArrayEquals(extra, store.readRawBlock(16))
        assertEquals(1, store.frameCount())
    }

    @Test
    fun `starting over works on files a cut off write left behind`() {
        for (broken in listOf(ReencodedBlockStore.ARCHIVE_NAME, ReencodedBlockStore.INDEX_NAME)) {
            for (keptBytes in listOf(0, 5)) {
                val dir = temporary.newFolder()
                ReencodedBlockStore(dir).apply {
                    append(0L, Block.parse(sampleBlocks()[0]))
                    flush()
                }
                val file = File(dir, broken)
                file.writeBytes(file.readBytes().copyOf(keptBytes))
                assertTrue(
                    "opening $broken cut to $keptBytes bytes should fail",
                    runCatching { ReencodedBlockStore(dir) }.isFailure
                )

                val store = ReencodedBlockStore.startOver(dir)
                assertEquals(0, store.frameCount())
                assertEquals(0L, store.nextHeight)
                sampleBlocks().forEachIndexed { height, bytes ->
                    store.append(height.toLong(), Block.parse(bytes))
                }
                store.flush()
                assertArrayEquals(sampleBlocks()[2], store.readRawBlock(2))
            }
        }
    }

    @Test
    fun `reopening an archive keeps its frames readable`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val blocks = sampleBlocks()
        blocks.forEachIndexed { height, bytes -> store.append(height.toLong(), Block.parse(bytes)) }
        store.flush()
        store.close()

        val reopened = ReencodedBlockStore(dir)
        assertEquals(1, reopened.frameCount())
        blocks.forEachIndexed { height, bytes ->
            assertArrayEquals(bytes, reopened.readRawBlock(height.toLong()))
        }
        assertEquals(4, reopened.stats().blockCount)
    }

    @Test
    fun `an outpoint reference is rebuilt from the parent block in the archive`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val parent = coinbaseBlock(5_000_000_000, 0x11)
        val parentTxid = parent.transactions[0].txid()
        val child = spendBlock(parentTxid, 5_000_000_000, 0x22)
        store.append(0, parent)
        store.append(1, child)
        store.flush()
        assertArrayEquals(child.serialize(), store.readRawBlock(1))

        // The reference is only 12 bytes on disk; the txid comes from the parent.
        val withRef = FrameFormat.encode(listOf(parent, child)) { txid ->
            if (txid.contentEquals(parentTxid)) TxRef(0, 0) else null
        }
        val withRaw = FrameFormat.encode(listOf(parent, child)) { null }
        assertTrue(withRef.size < withRaw.size)
    }

    @Test
    fun `a transaction spent in its own block is rebuilt`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir)
        val first = coinbaseBlock(5_000_000_000, 0x11)
        val spend = spendBlock(first.transactions[0].txid(), 5_000_000_000, 0x22).transactions[0]
        val spendAgain = spendBlock(spend.txid(), 4_999_999_000, 0x33).transactions[0]
        val block = blockWith(
            coinbaseBlock(5_000_000_000, 0x44).transactions + spend + spendAgain, ByteArray(32)
        )
        store.append(0, first)
        store.append(1, block)
        assertArrayEquals(block.serialize(), store.readRawBlock(1))
        assertArrayEquals(block.serialize(), ReencodedBlockStore(dir).readRawBlock(1))
    }

    @Test
    fun `a block that spends a pruned coin is still rebuilt`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir, blocksPerFrame = 2)
        val blocks = ArrayList<Block>()
        blocks += coinbaseBlock(5_000_000_000, 0)
        // Every block spends the one before it, so references cross every frame.
        for (height in 1..7) {
            blocks += spendBlock(blocks.last().transactions[0].txid(), 5_000_000_000L - height * 1_000, height)
        }
        blocks.forEachIndexed { height, block -> store.append(height.toLong(), block) }
        store.pruneBelow(3)
        assertEquals(2L, store.firstHeight)
        for (archive in listOf(store, ReencodedBlockStore(dir, blocksPerFrame = 2))) {
            assertFalse(archive.contains(1))
            for (height in 2..7) assertArrayEquals(blocks[height].serialize(), archive.readRawBlock(height.toLong()))
        }
        store.append(8, spendBlock(blocks[7].transactions[0].txid(), 1_000_000, 8))
        store.pruneBelow(6)
        assertArrayEquals(blocks[6].serialize(), store.readRawBlock(6))
        assertEquals(setOf(ReencodedBlockStore.ARCHIVE_NAME, ReencodedBlockStore.INDEX_NAME), dir.list()!!.toSet())
    }

    @Test
    fun `an archive that cannot be read is not changed by pruning`() {
        val dir = temporary.newFolder()
        val store = ReencodedBlockStore(dir, blocksPerFrame = 2)
        for (height in 0..5) store.append(height.toLong(), coinbaseBlock(5_000_000_000, height))
        store.flush()
        val archive = File(dir, ReencodedBlockStore.ARCHIVE_NAME)
        archive.writeBytes(archive.readBytes().dropLast(20).toByteArray())
        val before = dir.listFiles()!!.associate { it.name to it.readBytes().toList() }
        assertTrue(runCatching { ReencodedBlockStore(dir, blocksPerFrame = 2).pruneBelow(2) }.isFailure)
        for ((name, bytes) in before) assertEquals(name, bytes, File(dir, name).readBytes().toList())
    }

    private fun coinbaseBlock(value: Long, marker: Int): Block {
        val transaction = Transaction(
            version = 1,
            inputs = listOf(TxInput(ByteArray(32), -1, byteArrayOf(0x04, marker.toByte()), -1)),
            outputs = listOf(TxOutput(value, byteArrayOf(0x51, marker.toByte()))),
            witnesses = emptyList(),
            lockTime = 0,
            witnessSerialization = false
        )
        return blockWith(listOf(transaction), ByteArray(32) { 0x00 })
    }

    private fun spendBlock(parentTxid: ByteArray, value: Long, marker: Int): Block {
        val transaction = Transaction(
            version = 2,
            inputs = listOf(TxInput(parentTxid, 0, byteArrayOf(0x51, marker.toByte()), -1)),
            outputs = listOf(TxOutput(value - 1_000, byteArrayOf(0x51, marker.toByte()))),
            witnesses = emptyList(),
            lockTime = 0,
            witnessSerialization = false
        )
        return blockWith(listOf(transaction), ByteArray(32) { 0x02 })
    }

    private fun blockWith(transactions: List<Transaction>, previous: ByteArray): Block {
        val header = BlockHeader(1, previous, ByteArray(32), 1_700_000_000, 0x1d00ffff, 0)
        val placeholder = Block(header, transactions)
        return Block(header.copy(merkleRoot = placeholder.computedMerkleRoot()), transactions)
    }
}
