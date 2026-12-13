package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The chainstate model: the compact rows, the de-duplicated script table, the
 * exception path for a shared key, and the serialized form.
 */
class ChainstateCompactorTest {

    private fun utxos(count: Int, scriptPool: Int, seed: Long = 7L): List<Utxo> {
        val random = Random(seed)
        val scripts = List(scriptPool) { index -> byteArrayOf(0x51, (index and 0xff).toByte()) + ByteArray(4) }
        return List(count) { index ->
            val txid = ByteArray(32).also { random.nextBytes(it) }
            Utxo(
                txid = txid,
                vout = random.nextInt(4),
                height = random.nextInt(900_000),
                amount = (random.nextInt(20_000_000) + 1_000L) * 1_000L,
                scriptPubKey = scripts[random.nextInt(scriptPool)]
            )
        }
    }

    @Test
    fun `rows are found by txid and output after a compact round trip`() {
        val format = ChainstateFormat(bucketBits = 10, prefixBits = 10)
        val input = utxos(4_000, 64)
        val compact = ChainstateCompactor(format).compact(input)

        assertEquals(input.size, compact.entryCount)
        assertTrue(compact.scriptCount <= 64)
        for (utxo in input) {
            val row = compact.find(utxo.txid, utxo.vout)
            assertNotNull("missing ${Hashes.hex(utxo.txid)}:${utxo.vout}", row)
            assertEquals(utxo.height, row!!.height)
            assertEquals(utxo.amount, row.amount)
            assertTrue(utxo.scriptPubKey.contentEquals(row.scriptPubKey))
        }
    }

    @Test
    fun `a shared key moves both transactions to the exception table`() {
        // 6-bit keys over 3,000 coins: collisions are certain, so the exception
        // path is walked, not assumed.
        val format = ChainstateFormat(bucketBits = 3, prefixBits = 3)
        val input = utxos(3_000, 8, seed = 11L)
        val compact = ChainstateCompactor(format).compact(input)
        assertTrue("expected collisions with a 6-bit key", compact.exceptionCount > 0)
        for (utxo in input) {
            val row = compact.find(utxo.txid, utxo.vout)
            assertNotNull(row)
            assertEquals(utxo.amount, row!!.amount)
        }
        val exceptions = compact.rows().filter { it.isException }
        assertTrue(exceptions.all { it.fullTxid != null })
    }

    @Test
    fun `the compact chainstate serializes and parses back`() {
        val format = ChainstateFormat(bucketBits = 10, prefixBits = 12)
        val input = utxos(2_000, 40)
        val compact = ChainstateCompactor(format).compact(input)
        val bytes = compact.serialize()
        val parsed = CompactedChainstate.parse(bytes)

        assertEquals(compact.normalCount, parsed.normalCount)
        assertEquals(compact.exceptionCount, parsed.exceptionCount)
        assertEquals(compact.scriptCount, parsed.scriptCount)
        assertEquals(compact.totalBytes, parsed.totalBytes)
        assertEquals(format.keyBits, parsed.format.keyBits)
        for (utxo in input) {
            val row = parsed.find(utxo.txid, utxo.vout)
            assertNotNull(row)
            assertEquals(utxo.amount, row!!.amount)
            assertTrue(utxo.scriptPubKey.contentEquals(row.scriptPubKey))
        }
    }

    @Test
    fun `scripts are stored once and referenced by id`() {
        val shared = byteArrayOf(0x76, 0xa9.toByte(), 0x14) + ByteArray(20) { 0x55.toByte() } + byteArrayOf(0x88.toByte(), 0xac.toByte())
        val input = List(500) { index ->
            Utxo(
                txid = ByteArray(32) { (index + 1).toByte() },
                vout = 0,
                height = index,
                amount = 50_000L,
                scriptPubKey = shared
            )
        }
        val compact = ChainstateCompactor(ChainstateFormat(bucketBits = 8, prefixBits = 8)).compact(input)
        assertEquals(1, compact.scriptCount)
        assertEquals(0, compact.exceptionCount)
        assertEquals(0, compact.rows().count { it.scriptId != 0 })
    }

    @Test
    fun `the 26 bit bucket directory and entry width project the real chainstate`() {
        val format = ChainstateFormat()
        assertEquals(67_108_864, format.bucketCount)
        val projected = ChainstateCompactor.projectedBytes(
            entryCount = 175_000_000,
            scriptCount = 60_000_000,
            averageScriptBytes = 22.0,
            format = format
        )
        val directory = (format.bucketCount + 1).toLong() * 4
        assertEquals(268_435_460L, directory)
        assertTrue("projection $projected should be about 5 GB", projected in 5_000_000_000L..5_500_000_000L)
        // The design's 15.23 B/UTXO figure excludes the 5-byte prefix that carries
        // the txid; the model's fixed row is 17 B before the amount varint.
        assertEquals(17, CompactedChainstate.NORMAL_ENTRY_BYTES)
    }

    @Test
    fun `fields wider than their slot go to the exception table instead of being cut`() {
        val format = ChainstateFormat(bucketBits = 8, prefixBits = 8)
        val row = Utxo(
            txid = ByteArray(32) { 0x01 },
            vout = 3,
            height = 1 shl 24,
            amount = 1_000,
            scriptPubKey = byteArrayOf(0x51)
        )
        val compact = ChainstateCompactor(format).compact(listOf(row))
        assertEquals(1, compact.exceptionCount)
        val found = compact.find(row.txid, row.vout)
        assertNotNull(found)
        assertEquals(1 shl 24, found!!.height)
    }
}
