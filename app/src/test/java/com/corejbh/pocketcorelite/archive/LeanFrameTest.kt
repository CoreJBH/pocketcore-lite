package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A view that knows a whole chain, and what frames written so far have stored. */
class MemoryView(blocks: List<Block>) : ChainView {
    private val refs = HashMap<String, TxRef>()
    private val transactions = HashMap<TxRef, Transaction>()
    private val numbers = HashMap<String, Long>()
    private val short = ArrayList<ByteArray>()
    private val long = ArrayList<ByteArray>()

    init {
        blocks.forEachIndexed { height, block ->
            block.transactions.forEachIndexed { index, tx ->
                val ref = TxRef(height.toLong(), index)
                refs[tx.txid().contentToString()] = ref
                transactions[ref] = tx
            }
        }
    }

    val shortBase get() = short.size.toLong()
    val longBase get() = long.size.toLong()

    fun remember(frame: ByteArray) {
        for ((size, list) in listOf(20 to short, 32 to long)) LeanFrame.newItems(frame, size).forEach {
            numbers[it.contentToString()] = list.size.toLong()
            list.add(it)
        }
    }

    override fun find(txid: ByteArray) = refs[txid.contentToString()]
    override fun txid(ref: TxRef) = transactions[ref]!!.txid()
    override fun output(ref: TxRef, vout: Int): TxOutput? = transactions[ref]?.outputs?.getOrNull(vout)
    override fun itemNumber(item: ByteArray) = numbers[item.contentToString()] ?: -1
    override fun item(number: Long, size: Int) = (if (size == 20) short else long)[number.toInt()]
}

class LeanFrameTest {
    private val chain = TestChain(3).also { chain -> repeat(40) { chain.mine() } }

    private fun roundTrip(cut: Boolean, perFrame: Int): Pair<Long, Long> {
        val view = MemoryView(chain.blocks)
        var before = 0L
        var after = 0L
        for (first in chain.blocks.indices step perFrame) {
            val blocks = chain.blocks.subList(first, minOf(first + perFrame, chain.blocks.size))
            val lean = blocks.map { if (cut) EmbeddedData.strip(it) else LeanBlock(it, emptyList()) }
            val frame = LeanFrame.encode(first.toLong(), lean, view, view.shortBase, view.longBase)
            val stored = LeanFrame.decode(frame, view::item)
            assertEquals(blocks.size, stored.size)
            stored.forEachIndexed { index, block ->
                val rebuilt = Block(block.header, block.transactions.map { it.restore(view) })
                assertArrayEquals(lean[index].block.serialize(), rebuilt.serialize())
                assertEquals(lean[index].cuts, block.cuts)
                assertArrayEquals(rebuilt.header.merkleRoot, rebuilt.computedMerkleRoot())
                if (!cut) assertArrayEquals(blocks[index].serialize(), rebuilt.serialize())
            }
            before += blocks.sumOf { it.serialize().size.toLong() }
            after += frame.size
            view.remember(frame)
        }
        return Pair(before, after)
    }

    @Test
    fun everyKindOfSpendComesBackByteForByte() {
        for (perFrame in listOf(1, 4, 40)) {
            val (before, after) = roundTrip(cut = false, perFrame = perFrame)
            assertTrue("$after of $before", after < before)
        }
    }

    @Test
    fun embeddedDataIsTheOnlyThingACutRemoves() {
        val whole = roundTrip(cut = false, perFrame = 4).second
        val cut = roundTrip(cut = true, perFrame = 4).second
        assertTrue("$cut of $whole", cut < whole)
    }

    @Test
    fun keysThatSignaturesGiveAwayAreNotStored() {
        val view = MemoryView(chain.blocks)
        val frame = LeanFrame.encode(0, chain.blocks.map { LeanBlock(it, emptyList()) }, view)
        val missing = LeanFrame.decode(frame, view::item).flatMap { it.transactions }.flatMap { it.inputs }
            .groupingBy { it.missing }.eachCount()
        assertTrue((missing[MissingKey.SCRIPT_SIG] ?: 0) > 5)
        assertTrue((missing[MissingKey.WITNESS] ?: 0) > 5)
    }

    @Test
    fun aSingleTransactionReadsLittleOfTheFrame() {
        val view = MemoryView(chain.blocks)
        val frame = LeanFrame.encode(0, chain.blocks.map { LeanBlock(it, emptyList()) }, view)
        var read = 0
        val source = object : FrameSource {
            override val size = frame.size
            override fun read(offset: Int, length: Int): ByteArray {
                read += length
                return frame.copyOfRange(offset, offset + length)
            }
        }
        val stored = LeanFrame.decode(source, { height, index -> height == 30L && index == 2 }, view::item)
        assertArrayEquals(chain.blocks[30].transactions[2].serialize(), stored[30].transactions[2].restore(view).serialize())
        // The structure is read as a whole; of the hashes and signatures only the few that belong here.
        val structure = LeanFrame.parts(frame).structure
        assertTrue("$read of ${frame.size}", read - structure < (frame.size - structure) / 10)
    }

    @Test
    fun branchesThatMayRunAreNotCut() {
        val data = ByteArray(40) { 1 }
        val dead = byteArrayOf(0, 0x63, 40) + data + byteArrayOf(0x68)
        assertEquals(listOf(Pair(2, 43)), EmbeddedData.branches(dead))
        assertEquals(2, EmbeddedData.branches(dead + byteArrayOf(0x51) + dead).size)
        // With an else, the second half runs.
        assertTrue(EmbeddedData.branches(byteArrayOf(0, 0x63, 40) + data + byteArrayOf(0x67, 0x51, 0x68)).isEmpty())
        // A condition that is not a constant false.
        assertTrue(EmbeddedData.branches(byteArrayOf(0x51, 0x63, 40) + data + byteArrayOf(0x68)).isEmpty())
        // The same bytes inside a push are data, not operations.
        assertTrue(EmbeddedData.branches(byteArrayOf(44) + dead).isEmpty())
        // No end.
        assertTrue(EmbeddedData.branches(byteArrayOf(0, 0x63, 40) + data).isEmpty())
    }

    @Test
    fun aDamagedOrNewerFrameIsRefused() {
        val view = MemoryView(chain.blocks)
        val frame = LeanFrame.encode(0, chain.blocks.take(4).map { LeanBlock(it, emptyList()) }, view)
        assertThrows(ArchiveFormatException::class.java) { LeanFrame.decode(frame.copyOf(frame.size - 1), view::item) }
        val newer = frame.copyOf().also { it[3] = (LeanFrame.VERSION + 1).toByte() }
        assertThrows(ArchiveFormatException::class.java) { LeanFrame.decode(newer, view::item) }
        assertFalse(frame.contentEquals(newer))
    }
}
