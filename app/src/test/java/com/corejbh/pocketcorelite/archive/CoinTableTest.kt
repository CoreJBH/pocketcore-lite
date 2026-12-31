package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoinTableTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(11)

    private fun script(): ByteArray = when (random.nextInt(8)) {
        0 -> Scripts.payToKeyHash(bytes(20))
        1 -> byteArrayOf(0xa9.toByte(), 20) + bytes(20) + 0x87.toByte()
        2, 3 -> byteArrayOf(0, 20) + bytes(20)
        4 -> byteArrayOf(0, 32) + bytes(32)
        5, 6 -> byteArrayOf(0x51, 32) + bytes(32)
        else -> bytes(random.nextInt(120))
    }

    private fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private fun coin(height: Long) = Coin(
        TxRef(height, if (random.nextInt(50) == 0) 0 else 1 + random.nextInt(5000)),
        false,
        TxOutput(if (random.nextInt(9) == 0) 0 else (random.nextLong() ushr (13 + random.nextInt(45))), script())
    )

    private fun assertCoin(expected: Coin, actual: Coin?) {
        assertNotNull(actual)
        assertEquals(expected.ref, actual!!.ref)
        assertEquals(expected.coinbase, actual.coinbase)
        assertEquals(expected.output.value, actual.output.value)
        assertArrayEquals(expected.output.scriptPubKey, actual.output.scriptPubKey)
    }

    @Test
    fun behavesLikeAMapAcrossFlushesMergesAndRestarts() {
        val directory = File(folder.root, "coins")
        var table = CoinTable(directory)
        val expected = LinkedHashMap<Pair<String, Int>, Coin>()
        for (round in 0L until 24L) {
            repeat(300) {
                val txid = bytes(32)
                val ref = coin(round)
                for (vout in 0..random.nextInt(4)) {
                    val made = coin(round).copy(ref = ref.ref)
                    val at = if (random.nextInt(40) == 0) vout + 70_000 else vout
                    table.add(txid, at, made)
                    expected[Pair(Hashes.hex(txid), at)] = made
                }
            }
            expected.keys.filter { random.nextInt(4) == 0 }.forEach { key ->
                assertCoin(expected.remove(key)!!, table.spend(Hashes.fromHex(key.first), key.second))
                assertNull(table.spend(Hashes.fromHex(key.first), key.second))
            }
            table.flush(round)
            if (round % 7 == 3L) {
                table.close()
                table = CoinTable(directory)
                assertEquals(round, table.height)
            }
            assertEquals(expected.size.toLong(), table.count)
        }
        expected.forEach { (key, coin) -> assertCoin(coin, table.get(Hashes.fromHex(key.first), key.second)) }
        table.compact(24)
        expected.forEach { (key, coin) -> assertCoin(coin, table.get(Hashes.fromHex(key.first), key.second)) }
        assertNull(table.get(bytes(32), 0))
        table.close()
    }

    @Test
    fun forgetsUnflushedChangesAfterACrash() {
        val directory = File(folder.root, "crash")
        val txid = bytes(32)
        val table = CoinTable(directory)
        table.add(txid, 0, coin(1))
        table.flush(1)
        table.spend(txid, 0)
        // No flush: opening the directory again is what a killed app would find.
        val again = CoinTable(directory)
        assertNotNull(again.get(txid, 0))
        assertEquals(1L, again.height)
        table.rollback()
        assertNotNull(table.get(txid, 0))
        table.close()
        again.close()
    }

    @Test
    fun aCoinMayComeBackAfterAReorganization() {
        val table = CoinTable(File(folder.root, "reorg"))
        val txid = bytes(32)
        val coin = coin(5)
        table.add(txid, 0, coin)
        table.flush(5)
        table.spend(txid, 0)
        table.add(txid, 0, coin.copy(ref = TxRef(6, 3)))
        table.compact(6)
        assertEquals(TxRef(6, 3), table.get(txid, 0)!!.ref)
        assertEquals(1L, table.count)
        table.close()
    }
}
