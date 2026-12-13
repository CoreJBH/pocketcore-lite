package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parser and serializer against real mainnet blocks.
 *
 * The vectors are the exact bytes block explorers serve: block 0, block 170
 * (the first coins ever spent, which spends block 9's coinbase) and block
 * 100000, plus a real witness transaction wrapped in a small block. A block that
 * parses but does not serialize back to the same bytes has a different hash and
 * is not that block, so every case compares the byte array, not the fields.
 */
class BitcoinBlockTest {

    private fun vector(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/blocks/$name.hex")
        assertNotNull("missing vector $name", stream)
        return Hashes.fromHex(stream!!.bufferedReader().use { it.readText() }.trim())
    }

    @Test
    fun `genesis block round trips and hashes to its known id`() {
        val bytes = vector("00-mainnet-0")
        val block = Block.parse(bytes)
        assertArrayEquals(bytes, block.serialize())
        assertEquals(
            "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f",
            Hashes.hex(block.blockHash().reversedArray())
        )
        assertEquals(
            "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
            Hashes.hex(block.transactions.single().txid().reversedArray())
        )
        assertTrue(block.computedMerkleRoot().contentEquals(block.header.merkleRoot))
    }

    @Test
    fun `block 170 round trips and keeps its outpoint to block 9`() {
        val bytes = vector("01-mainnet-170")
        val block = Block.parse(bytes)
        assertArrayEquals(bytes, block.serialize())
        assertEquals(
            "00000000d1145790a8694403d4063f323d499e655c83426834d4ce2f8dd4a2ee",
            Hashes.hex(block.blockHash().reversedArray())
        )
        val spend = block.transactions[1]
        assertEquals(
            "0437cd7f8525ceed2324359c2d0ba26006d92d856a9c20fa0241106ee5a597c9",
            Hashes.hex(spend.inputs.single().prevTxid.reversedArray())
        )
        assertEquals(0, spend.inputs.single().prevVout)
        assertFalse(spend.witnessSerialization)
        assertTrue(block.computedMerkleRoot().contentEquals(block.header.merkleRoot))
    }

    @Test
    fun `block 100000 round trips and hashes to its known id`() {
        val bytes = vector("02-mainnet-100000")
        val block = Block.parse(bytes)
        assertArrayEquals(bytes, block.serialize())
        assertEquals(
            "000000000003ba27aa200b1cecaad478d2b00432346c3f1f3986da1afd33e506",
            Hashes.hex(block.blockHash().reversedArray())
        )
        assertTrue(block.computedMerkleRoot().contentEquals(block.header.merkleRoot))
    }

    @Test
    fun `a real witness transaction survives parsing with its witness flag`() {
        val bytes = vector("03-witness-sample")
        val block = Block.parse(bytes)
        assertArrayEquals(bytes, block.serialize())
        val transaction = block.transactions.single()
        assertTrue(transaction.witnessSerialization)
        assertTrue(transaction.witnesses.any { stack -> stack.any { it.size > 40 } })
        assertTrue(block.computedMerkleRoot().contentEquals(block.header.merkleRoot))
    }

    @Test
    fun `compact size boundaries survive a write and read`() {
        for (value in listOf(0L, 252L, 253L, 65_535L, 65_536L, 4_294_967_295L, 4_294_967_296L)) {
            val sink = MutableByteSink()
            CompactSize.write(sink, value)
            val bytes = sink.toByteArray()
            val cursor = ByteCursor(bytes)
            assertEquals(value, cursor.readCompactSize())
            assertEquals(bytes.size, cursor.offset)
        }
    }
}
