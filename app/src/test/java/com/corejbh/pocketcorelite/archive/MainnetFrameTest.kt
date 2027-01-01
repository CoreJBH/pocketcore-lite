package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two small mainnet blocks, stored with the coins they spend so that every key
 * can be recovered for real.
 */
class MainnetFrameTest {
    private class Sample(name: String) {
        val height: Long
        val raw: ByteArray
        private val refs = HashMap<String, TxRef>()
        private val txids = HashMap<TxRef, ByteArray>()
        private val coins = HashMap<Pair<TxRef, Int>, TxOutput>()

        init {
            val bytes = Sample::class.java.getResourceAsStream("/archive/$name")!!.use { GZIPInputStream(it).readBytes() }
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            height = data.int.toLong()
            raw = ByteArray(data.int).also { data.get(it) }
            repeat(data.int) {
                val txid = ByteArray(32).also { data.get(it) }
                val ref = TxRef(data.int.toLong(), data.int)
                val vout = data.int
                val value = data.long
                coins[Pair(ref, vout)] = TxOutput(value, ByteArray(data.int).also { data.get(it) })
                learn(txid, ref)
            }
        }

        fun learn(txid: ByteArray, ref: TxRef) {
            refs[txid.contentToString()] = ref
            txids[ref] = txid
        }

        fun learn(ref: TxRef, outputs: List<TxOutput>) = outputs.forEachIndexed { vout, output -> coins[Pair(ref, vout)] = output }

        val view = object : ChainView {
            override fun find(txid: ByteArray) = refs[txid.contentToString()]
            override fun txid(ref: TxRef) = txids[ref]!!
            override fun output(ref: TxRef, vout: Int) = coins[Pair(ref, vout)]
            override fun itemNumber(item: ByteArray) = -1L
            override fun item(number: Long, size: Int): ByteArray = throw IllegalStateException("nothing was known before")
        }
    }

    private fun rebuild(sample: Sample, lean: LeanBlock): Pair<Block, ByteArray> {
        val frame = LeanFrame.encode(sample.height, listOf(lean), sample.view)
        val stored = LeanFrame.decode(frame, sample.view::item).single()
        assertEquals(lean.cuts, stored.cuts)
        val transactions = stored.transactions.mapIndexed { index, transaction ->
            transaction.restore(sample.view).also {
                val ref = TxRef(sample.height, index)
                sample.learn(it.txid(), ref)
                sample.learn(ref, it.outputs)
            }
        }
        return Pair(Block(stored.header, transactions), frame)
    }

    private fun check(name: String, hash: String, whole: Int, cut: Int) {
        val sample = Sample(name)
        val block = Block.parse(sample.raw)
        assertEquals(hash, Hashes.hex(block.blockHash().reversedArray()))
        val (rebuilt, frame) = rebuild(sample, LeanBlock(block, emptyList()))
        assertArrayEquals(Hashes.sha256(sample.raw), Hashes.sha256(rebuilt.serialize()))
        assertArrayEquals(block.header.merkleRoot, rebuilt.computedMerkleRoot())
        assertTrue("whole: ${frame.size} of ${sample.raw.size}", frame.size <= whole)
        val lean = EmbeddedData.strip(block)
        val (kept, smaller) = rebuild(Sample(name), lean)
        assertArrayEquals(lean.block.serialize(), kept.serialize())
        assertTrue("cut: ${smaller.size} of ${sample.raw.size}", smaller.size <= cut)
    }

    @Test
    fun block906612() = check("mainnet-906612.bin.gz", HASH_906612, 45_000, 45_000)

    @Test
    fun block957946() = check("mainnet-957946.bin.gz", HASH_957946, 70_000, 70_000)

    private companion object {
        const val HASH_906612 = "00000000000000000001f7edda337c5b1665e1c7ef50525085c2e741cbafd21e"
        const val HASH_957946 = "000000000000000000015013dc677cf9da828c69e1fea3e85748170b6219d4bc"
    }
}
