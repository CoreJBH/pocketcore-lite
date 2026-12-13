package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame codec: lossless round trip on real block bytes, the DER rewrite, the
 * script dictionary and the outpoint reference.
 */
class FrameCodecTest {

    private fun vector(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/blocks/$name.hex")
            ?: error("missing vector $name")
        return Hashes.fromHex(stream.bufferedReader().use { it.readText() }.trim())
    }

    private val noRefs = OutpointRefLookup { null }
    private val noResolver = TxidResolver { error("no reference should be resolved") }

    private fun roundTrip(block: Block) {
        val bytes = block.serialize()
        val payload = FrameFormat.encode(listOf(block), noRefs)
        val offsets = FrameFormat.blockOffsets(payload)
        val rebuilt = FrameFormat.decodeBlock(payload, offsets[0], noResolver)
        assertArrayEquals(bytes, rebuilt.serialize())
        assertArrayEquals(Hashes.sha256(bytes), Hashes.sha256(rebuilt.serialize()))
    }

    @Test
    fun `every sample block rebuilds byte for byte through a frame`() {
        roundTrip(Block.parse(vector("00-mainnet-0")))
        roundTrip(Block.parse(vector("01-mainnet-170")))
        roundTrip(Block.parse(vector("02-mainnet-100000")))
        roundTrip(Block.parse(vector("03-witness-sample")))
    }

    @Test
    fun `a four block frame keeps every block addressable on its own`() {
        val blocks = listOf(
            Block.parse(vector("00-mainnet-0")),
            Block.parse(vector("01-mainnet-170")),
            Block.parse(vector("02-mainnet-100000")),
            Block.parse(vector("03-witness-sample"))
        )
        val originals = blocks.map { it.serialize() }
        val payload = FrameFormat.encode(blocks, noRefs)
        val offsets = FrameFormat.blockOffsets(payload)
        assertEquals(4, offsets.size)
        assertTrue(offsets.toList().zipWithNext().all { (a, b) -> b > a })
        for (index in blocks.indices) {
            val rebuilt = FrameFormat.decodeBlock(payload, offsets[index], noResolver)
            assertArrayEquals(originals[index], rebuilt.serialize())
        }
    }

    @Test
    fun `a canonical signature is stored compact and rebuilt exactly`() {
        val compact = DerSignature.Compact(ByteArray(32) { 0x11 }, ByteArray(32) { 0x22 }, 0x01)
        val der = DerSignature.encode(compact)
        val parsed = DerSignature.compact(der)
        assertTrue(parsed != null)
        assertArrayEquals(der, DerSignature.encode(parsed!!))
        assertEquals(1, parsed.sighash)
    }

    @Test
    fun `a non minimal signature is left raw`() {
        // r = 0x0001, padded: legal DER, not minimal, so a rewrite would change
        // the bytes - and a changed signature byte is a changed transaction id.
        val padded = byteArrayOf(
            0x30, 0x07, 0x02, 0x02, 0x00, 0x01, 0x02, 0x01, 0x01, 0x01
        )
        assertNull(DerSignature.compact(padded))
        val script = byteArrayOf(padded.size.toByte()) + padded
        val transaction = Transaction(
            version = 1,
            inputs = listOf(
                TxInput(ByteArray(32) { 0x33 }, 0, script, -1)
            ),
            outputs = listOf(TxOutput(1_000, byteArrayOf(0x51))),
            witnesses = emptyList(),
            lockTime = 0,
            witnessSerialization = false
        )
        val block = blockWith(listOf(transaction), previous = ByteArray(32) { 0x44 })
        roundTrip(block)
    }

    @Test
    fun `repeated scripts cost one dictionary entry`() {
        val block = Block.parse(vector("02-mainnet-100000"))
        val onePayload = FrameFormat.encode(listOf(block), noRefs).size
        val sixteenPayload = FrameFormat.encode(List(16) { block }, noRefs).size
        assertTrue(
            "sixteen copies ($sixteenPayload) should cost far less than sixteen frames ($onePayload each)",
            sixteenPayload < onePayload * 12
        )
        val rebuilt = FrameFormat.decodeAll(FrameFormat.encode(List(16) { block }, noRefs), noResolver)
        assertEquals(16, rebuilt.size)
        assertTrue(rebuilt.all { it.serialize().contentEquals(block.serialize()) })
    }

    @Test
    fun `an outpoint already in the store becomes a 12 byte reference`() {
        val parent = coinbaseBlock(ByteArray(32) { 0x01 }, 5_000_000_000)
        val parentTxid = parent.transactions[0].txid()
        val child = spendBlock(parentTxid, 5_000_000_000)
        val originals = listOf(parent.serialize(), child.serialize())

        val lookup = OutpointRefLookup { txid -> if (txid.contentEquals(parentTxid)) TxRef(0, 0) else null }
        val withRef = FrameFormat.encode(listOf(parent, child), lookup)
        val withRaw = FrameFormat.encode(listOf(parent, child), noRefs)
        assertTrue(
            "reference frame ${withRef.size} should be smaller than raw frame ${withRaw.size}",
            withRef.size < withRaw.size
        )

        val resolver = TxidResolver { ref ->
            check(ref.height == 0L && ref.txIndex == 0)
            parentTxid
        }
        val rebuilt = FrameFormat.decodeAll(withRef, resolver)
        assertArrayEquals(originals[1], rebuilt[1].serialize())
        assertArrayEquals(originals[0], rebuilt[0].serialize())
    }

    // ---------------------------------------------------------------- fixtures

    private fun coinbaseBlock(seed: ByteArray, value: Long): Block {
        val transaction = Transaction(
            version = 1,
            inputs = listOf(TxInput(ByteArray(32), -1, byteArrayOf(0x04, 0x01, 0x02, 0x03), -1)),
            outputs = listOf(TxOutput(value, byteArrayOf(0x76, 0xa9.toByte(), 0x14) + ByteArray(20) { seed[0].toByte() } + byteArrayOf(0x88.toByte(), 0xac.toByte()))),
            witnesses = emptyList(),
            lockTime = 0,
            witnessSerialization = false
        )
        return blockWith(listOf(transaction), previous = ByteArray(32) { 0x00 })
    }

    private fun spendBlock(parentTxid: ByteArray, value: Long): Block {
        val transaction = Transaction(
            version = 2,
            inputs = listOf(
                TxInput(parentTxid, 0, byteArrayOf(0x47) + ByteArray(71) { 0x30 }, -1)
            ),
            outputs = listOf(TxOutput(value - 10_000, byteArrayOf(0x51))),
            witnesses = emptyList(),
            lockTime = 0,
            witnessSerialization = false
        )
        return blockWith(listOf(transaction), previous = ByteArray(32) { 0x02 })
    }

    private fun blockWith(transactions: List<Transaction>, previous: ByteArray): Block {
        val header = BlockHeader(1, previous, ByteArray(32), 1_700_000_000, 0x1d00ffff, 0)
        val placeholder = Block(header, transactions)
        return Block(header.copy(merkleRoot = placeholder.computedMerkleRoot()), transactions)
    }
}
