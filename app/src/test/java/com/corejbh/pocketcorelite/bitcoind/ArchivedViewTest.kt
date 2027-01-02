package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.archive.CoinKind
import com.corejbh.pocketcorelite.archive.OutlineInput
import com.corejbh.pocketcorelite.archive.OutlineOutput
import com.corejbh.pocketcorelite.archive.OutlineTransaction
import com.corejbh.pocketcorelite.archive.StoredInput
import com.corejbh.pocketcorelite.archive.StoredTransaction
import com.corejbh.pocketcorelite.archive.MissingKey
import com.corejbh.pocketcorelite.chain.OwnInput
import com.corejbh.pocketcorelite.chain.OwnTransaction
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput as RawOutput
import com.corejbh.pocketcorelite.core.TxRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a transaction that has left Bitcoin Core is shown: first from the phone alone, then with its addresses. */
class ArchivedViewTest {
    // Transaction 1 of block 57,043 paid 10,000 BTC to this address.
    private val script = Hashes.fromHex("76a91446af3fb481837fadbb421727f9959c2d32a3682988ac")
    private val address = "17SkEw2md5avVNyYgj6RiXuQKNwkXaxFyQ"
    private val place = TxRef(57_043, 1)
    private val outline = OutlineTransaction(
        listOf(OutlineInput(TxRef(50_000, 3), 2), OutlineInput(TxRef(57_000, 0), 0)),
        listOf(OutlineOutput(1_000_000_000_000, CoinKind.KEY_HASH))
    )
    private val coins = listOf(OutlineOutput(600_000_000_000, CoinKind.KEY_HASH), OutlineOutput(400_099_000_000, CoinKind.OTHER))

    @Test
    fun aPlaceIsAHeightAndANumber() {
        assertEquals(place, placeOf("57043:1"))
        assertEquals(place, placeOf(" #57043 / 1 "))
        assertEquals(TxRef(800_000, 0), placeOf("800000 0"))
        for (text in listOf("57043", "57043:", ":1", "57043:1:2", "-1:2", "ab:1", "", "1".repeat(64), "57043:1234567")) assertNull(text, placeOf(text))
    }

    @Test
    fun withoutThePlaceThereAreAmountsAndWhereTheyCameFrom() {
        val tx = outlined(outline, coins, place, 900_000, 1_274_552_191, "hash")
        assertEquals(99_000_000L, tx.feeSats)
        assertEquals(1_000_000_000_000, tx.totalOutSats)
        assertEquals(listOf(TxRef(50_000, 3), TxRef(57_000, 0)), tx.inputs.map { it.from })
        assertEquals(listOf(2, 0), tx.inputs.map { it.previousOutput })
        assertTrue(tx.inputs.all { it.address == null } && tx.outputs.all { it.address == null })
        assertEquals("pubkeyhash", tx.outputs[0].type)
        assertFalse(tx.complete)
        assertEquals("", tx.txid)
        // One coin whose outline is not here: no fee rather than a wrong one.
        assertNull(outlined(outline, listOf(coins[0], null), place, 1, 1, "hash").feeSats)
        assertNull(outlined(outline, null, place, 1, 1, "hash").feeSats)
    }

    @Test
    fun thePlaceAddsTheAddresses() {
        val stored = StoredTransaction(
            1, 0, false, outline.inputs.map { StoredInput(it.parent, null, it.vout, -1, ByteArray(0), emptyList(), MissingKey.NONE) },
            listOf(RawOutput(1_000_000_000_000, script)), listOf(CoinKind.KEY_HASH)
        )
        val tx = withAddresses(outlined(outline, coins, place, 1, 1, "hash"), stored, listOf(RawOutput(600_000_000_000, script), null), BitcoinNetwork.MAINNET)
        assertEquals(address, tx.outputs[0].address)
        assertEquals(listOf(address, null), tx.inputs.map { it.address })
        assertEquals(99_000_000L, tx.feeSats)
        assertTrue(tx.complete)
    }

    @Test
    fun oneOfTheWalletIsWhole() {
        val own = OwnTransaction(
            place, ByteArray(32) { it.toByte() }, 5, 1, 0, 300, 1201, listOf(OwnInput(null, ByteArray(32) { 9 }, 4, RawOutput(1_000_000_000_500, script))),
            listOf(RawOutput(1_000_000_000_000, script))
        )
        val tx = owned(own, 57_052, 99, BitcoinNetwork.MAINNET)
        assertEquals("1f1e1d1c", tx.txid.take(8))
        assertEquals(10L, tx.confirmations)
        assertEquals(301L, tx.vsize)
        assertEquals(500L, tx.feeSats)
        assertEquals(5L, tx.blockTime)
        assertEquals(address, tx.inputs[0].address)
        assertTrue(tx.complete)
        // Fetched from the archive: the time comes from the block's header.
        assertEquals(99L, owned(OwnTransaction(place, own.txid, 0, 1, 0, 0, 0, emptyList(), own.outputs), 57_052, 99, BitcoinNetwork.MAINNET).blockTime)
    }

    @Test
    fun aBareKeyHasAChangeBranch() {
        val key = "xpub6CUGRUonZSQ4TWtTMmzXdrXDtypWKiKrhko4egpiMZbpiaQL2jkwSB1icqYh2cfDfVxdx4df189oLKnC5fSwqPfgyP3hooxujYzAu3fDVmz"
        val descriptor = (Descriptors.parse(key) as Descriptors.Parsed.Valid).descriptor + "#abcdefgh"
        assertEquals("wpkh($key/1/*)", Descriptors.changeBranch(key, descriptor))
        assertNull(Descriptors.changeBranch("wpkh($key/0/*)", descriptor))
    }
}
