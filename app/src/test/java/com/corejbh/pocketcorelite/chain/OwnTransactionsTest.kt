package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.CloudArchive
import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.TestChain
import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The registered wallet's transactions stay on the phone whole, and none is missed. */
class OwnTransactionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = ArchiverPlan(
        recentBlocks = 32, leastRecentBlocks = 16, limitBytes = 50_000_000, spareBytes = 100_000, mostWaitingBytes = 1 shl 20,
        frameBytes = 15_000, knownItemBytes = 1 shl 20, pruneStepBytes = 100_000, pruneAfter = 0
    )
    private val core by lazy { FakeCore(File(folder.root, "core"), chain) }
    private val own by lazy { OwnTransactions(File(folder.root, "own")) }

    private fun archiver(own: OwnTransactions = this.own) = File(folder.root, "phone").let { phone ->
        ChainArchiver(phone, CloudArchive(File(phone, "archive"), FolderStore(File(folder.root, "place")), 40_000), CoreBlockFiles(File(folder.root, "core")), core, plan, own)
    }

    private fun drive(archiver: ChainArchiver) {
        do {
            val more = archiver.work()
            archiver.send()
        } while (more)
    }

    private fun hex(bytes: ByteArray?) = bytes?.let(Hashes::hex)

    /** Everything in [heights] that pays to or spends from [scripts], found the slow way. */
    private fun expected(heights: LongRange, scripts: Set<String> = Companion.scripts): Map<TxRef, String> = buildMap {
        for (height in heights) chain[height.toInt()].transactions.forEachIndexed { index, tx ->
            val coins = if (index == 0) emptyList() else tx.inputs.map { outputs.getValue(Pair(hex(it.prevTxid)!!, it.prevVout)) }
            if ((tx.outputs + coins).any { hex(it.scriptPubKey) in scripts }) put(TxRef(height, index), hex(tx.txid())!!)
        }
    }

    private fun compare(own: OwnTransactions, heights: LongRange) {
        assertEquals(expected(heights), own.all().associate { it.place to hex(it.txid)!! })
        for (kept in own.all()) {
            val tx = chain[kept.place.height.toInt()].transactions[kept.place.txIndex]
            assertEquals(tx.serialize().size, kept.size)
            assertEquals(tx.outputs.map { Pair(it.value, hex(it.scriptPubKey)) }, kept.outputs.map { Pair(it.value, hex(it.scriptPubKey)) })
            if (kept.place.txIndex > 0) tx.inputs.forEachIndexed { i, input ->
                assertArrayEquals(input.prevTxid, kept.inputs[i].prevTxid)
                assertEquals(outputs.getValue(Pair(hex(input.prevTxid)!!, input.prevVout)).value, kept.inputs[i].coin!!.value)
            }
        }
    }

    @Test
    fun everyBlockIsLookedThroughWhileItIsArchivedAndBefore() {
        own.register("w", scripts.map(Hashes::fromHex))
        archiver().use { archiver ->
            core.connect(150)
            drive(archiver)
            assertEquals(0L, own.since)
            // While Core catches up only what is archived is looked at.
            compare(own, 0 until archiver.archive.nextHeight)
            core.catchingUp = false
            for (height in 160L..250 step 10) {
                core.connect(height)
                repeat(8) { drive(archiver) }
            }
            compare(own, 0..250L)
        }
        compare(OwnTransactions(File(folder.root, "own")), 0..250L)
    }

    /** Coins from before the wallet was known are found by a scan, and their transactions come from the archive. */
    @Test
    fun whatWasArchivedBeforeIsFetchedWhenItStillHasACoin() {
        archiver().use { archiver ->
            core.connect(200)
            drive(archiver)
            own.register("w", scripts.map(Hashes::fromHex))
            val unspent = HashMap<String, Long>()
            for (height in 0..200) chain[height].transactions.forEachIndexed { index, tx ->
                if (height == 0) return@forEachIndexed
                if (tx.outputs.indices.any { hex(tx.outputs[it].scriptPubKey) in scripts && spentAt(tx.txid(), it) > 200 }) unspent[hex(tx.txid())!!] = height.toLong()
            }
            own.found("other", listOf(OwnCoin(ByteArray(32), 5)))
            own.found("w", unspent.map { OwnCoin(Hashes.fromHex(it.key), it.value) })
            archiver.work()
            val since = own.since
            assertTrue(since > 100 && own.missing().isNotEmpty())
            while (archiver.catchUp()) continue
            assertTrue(own.missing().isEmpty())
            val kept = own.all().associateBy { hex(it.txid) }
            for ((txid, height) in unspent) if (height < since) {
                val found = kept.getValue(txid)
                assertEquals(height, found.place.height)
                val tx = chain[height.toInt()].transactions[found.place.txIndex]
                assertEquals(tx.outputs.map { hex(it.scriptPubKey) }, found.outputs.map { hex(it.scriptPubKey) })
                if (found.place.txIndex > 0) assertEquals(
                    tx.inputs.map { outputs.getValue(Pair(hex(it.prevTxid)!!, it.prevVout)).value }, found.inputs.map { it.coin!!.value }
                )
            }
            assertNotNull(own.withTxid(Hashes.fromHex(unspent.keys.first())))
        }
    }

    @Test
    fun aBlockThatIsReplacedTakesItsTransactionsWithIt() {
        own.register("w", scripts.map(Hashes::fromHex))
        own.begin(100)
        for (height in 100L..110) look(height)
        compare(own, 100L..110)
        assertEquals(110L, own.newest()!!.first)
        repeat(4) { own.dropNewest() }
        compare(own, 100L..106)
        for (height in 107L..108) look(height)
        // The same height once more, now that it is archived, changes nothing.
        look(103)
        compare(own, 100L..108)
        own.keep()
        compare(OwnTransactions(File(folder.root, "own")), 100L..108)
    }

    /** Looking at another descriptor must not cost what was kept for the one before. */
    @Test
    fun anotherWalletComesInAddition() {
        own.register("w", scripts.take(1).map(Hashes::fromHex))
        own.begin(100)
        for (height in 100L..105) look(height)
        val before = own.all().map { it.place }
        assertEquals(expected(100L..105, scripts.take(1).toSet()).keys, before.toSet())
        own.register("w", emptyList())
        assertEquals(100L, own.since)
        own.register("x", scripts.drop(1).map(Hashes::fromHex))
        assertEquals(-1L, own.since)
        assertNull(own.newest())
        own.begin(103)
        assertEquals(103L, own.since)
        for (height in 103L..110) look(height)
        assertTrue(own.all().map { it.place }.containsAll(before))
        assertEquals(expected(103L..110).keys, own.all().map { it.place }.filter { it.height >= 103 }.toSet())
        own.forget()
        assertFalse(OwnTransactions(File(folder.root, "own")).knows())
        assertTrue(own.all().isEmpty())
    }

    @Test
    fun aDamagedFileCountsAsNone() {
        own.register("w", scripts.map(Hashes::fromHex))
        val file = File(folder.root, "own/own.transactions")
        file.writeBytes(file.readBytes().also { it[20]++ })
        assertFalse(OwnTransactions(File(folder.root, "own")).knows())
        file.writeBytes(ByteArray(3))
        assertFalse(OwnTransactions(File(folder.root, "own")).knows())
    }

    private fun look(height: Long) {
        val block = chain[height.toInt()]
        own.look(
            height, block.header.time.toLong(), block.transactions, block.transactions.map { it.txid() },
            block.transactions.drop(1).map { tx -> tx.inputs.map { SpentCoin(0, false, outputs.getValue(Pair(hex(it.prevTxid)!!, it.prevVout))) } },
            { null }, block.blockHash()
        )
    }

    private companion object {
        val chain: List<Block> by lazy { TestChain(9).apply { repeat(260) { mine(3) } }.blocks }
        val outputs: Map<Pair<String, Int>, TxOutput> by lazy {
            chain.flatMap { it.transactions }.flatMap { tx -> Hashes.hex(tx.txid()).let { id -> tx.outputs.mapIndexed { i, o -> Pair(Pair(id, i), o) } } }.toMap()
        }
        private val spends: Map<Pair<String, Int>, Long> by lazy {
            buildMap { chain.forEachIndexed { height, block -> block.transactions.drop(1).forEach { tx -> tx.inputs.forEach { put(Pair(Hashes.hex(it.prevTxid), it.prevVout), height.toLong()) } } } }
        }
        fun spentAt(txid: ByteArray, vout: Int): Long = spends[Pair(Hashes.hex(txid), vout)] ?: Long.MAX_VALUE
        /** Two addresses that are used again and again. */
        val scripts: Set<String> by lazy {
            outputs.values.groupingBy { Hashes.hex(it.scriptPubKey) }.eachCount().filter { it.key.length == 44 || it.key.length == 50 }
                .entries.sortedByDescending { it.value }.take(2).map { it.key }.toSet()
        }
    }
}
