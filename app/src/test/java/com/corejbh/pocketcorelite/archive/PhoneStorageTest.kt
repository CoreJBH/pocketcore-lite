package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneStorageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = PhonePlan(
        recentBlocks = 12, frameBytes = 12_000, blocksPerFlush = 5, packBytes = 60_000,
        knownItemBytes = 1 shl 20, dropEmbeddedData = false
    )

    /** A store on a bad connection: every few calls it fails, and an upload may arrive only in part. */
    private class FlakyStore(private val inner: ObjectStore) : ObjectStore by inner {
        private var calls = 0
        var failures = 0
        var tampering = false

        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
            if (++calls % 3 == 0) {
                failures++
                inner.upload(name, offset, bytes.copyOf(bytes.size / 2), total)
                throw IOException("connection lost")
            }
            inner.upload(name, offset, bytes, total)
        }

        override fun read(name: String, offset: Long, length: Int): ByteArray =
            inner.read(name, offset, length).also { if (tampering) it[it.size / 2] = (it[it.size / 2] + 1).toByte() }

        override fun readAll(parts: List<ObjectStore.Part>) = parts.map { read(it.name, it.offset, it.length) }
    }

    private fun fill(storage: PhoneStorage, blocks: List<Block>) = blocks.forEach {
        storage.connect(it)
        storage.archiveOldBlocks()
    }

    private fun check(storage: PhoneStorage, blocks: List<Block>) {
        var count = 0
        ArchiveReplay(storage.archive).run { height, block ->
            assertArrayEquals(blocks[height.toInt()].serialize(), block.block.serialize())
            count++
        }
        assertEquals(storage.archive.nextHeight, count.toLong())
        assertTrue(count > 0)
    }

    @Test
    fun theArchiveAloneRebuildsEveryBlock() {
        val chain = TestChain(5).also { chain -> repeat(70) { chain.mine() } }
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(folder.newFolder("cloud")), plan)
        fill(storage, chain.blocks)
        storage.archive.upload(all = true)
        assertEquals(0, File(folder.root, "phone/archive").list()!!.count { it.endsWith(".pack") })
        check(storage, chain.blocks)
        // Recent blocks are still here as they came.
        assertArrayEquals(chain.blocks[69].serialize(), storage.recentBlock(69)!!.serialize())
        assertNull(storage.recentBlock(0))
        storage.close()
    }

    @Test
    fun appendingNeverChangesWhatWasUploaded() {
        val chain = TestChain(6).also { chain -> repeat(50) { chain.mine() } }
        val cloud = folder.newFolder("cloud")
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(cloud), plan)
        fill(storage, chain.blocks)
        storage.archive.upload()
        val uploaded = cloud.listFiles()!!.associate { it.name to Hashes.hex(Hashes.sha256(it.readBytes())) }
        assertTrue(uploaded.isNotEmpty())
        repeat(40) { chain.mine() }
        fill(storage, chain.blocks.drop(50))
        storage.archive.upload()
        val now = cloud.listFiles()!!.associate { it.name to Hashes.hex(Hashes.sha256(it.readBytes())) }
        assertTrue(now.size > uploaded.size)
        uploaded.forEach { (name, hash) -> assertEquals(hash, now[name]) }
        check(storage, chain.blocks)
        storage.close()
    }

    @Test
    fun aReorganizationStaysInTheRecentBlocks() {
        val chain = TestChain(7).also { chain -> repeat(40) { chain.mine() } }
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(folder.newFolder("cloud")), plan)
        fill(storage, chain.blocks)
        val branch = chain.fork(6).also { branch -> repeat(30) { branch.mine() } }
        repeat(6) { assertArrayEquals(chain.blocks[39 - it].serialize(), storage.disconnect().serialize()) }
        assertEquals(33L, storage.tip)
        fill(storage, branch.blocks.drop(34))
        storage.archive.upload(all = true)
        check(storage, branch.blocks)
        // Coins of the abandoned blocks are gone, coins of the branch are there.
        val lost = chain.blocks[39].transactions[0]
        assertNull(storage.coin(lost.txid(), 0))
        val kept = branch.blocks.last().transactions.last()
        assertNotNull(kept.outputs.indices.firstNotNullOfOrNull { storage.coin(kept.txid(), it) })
        storage.close()
    }

    @Test
    fun aKilledAppContinuesWhereItWas() {
        val chain = TestChain(8).also { chain -> repeat(60) { chain.mine() } }
        val phone = folder.newFolder("phone")
        val store = FolderStore(folder.newFolder("cloud"))
        var storage = PhoneStorage(phone, store, plan)
        chain.blocks.forEachIndexed { index, block ->
            // Opening a second time without closing is what follows a kill.
            if (index % 13 == 9) storage = PhoneStorage(phone, store, plan)
            assertEquals(index - 1L, storage.tip)
            storage.connect(block)
            storage.archiveOldBlocks()
        }
        check(storage, chain.blocks)
        storage.close()
    }

    @Test
    fun anInterruptedUploadContinues() {
        val chain = TestChain(9).also { chain -> repeat(60) { chain.mine() } }
        val store = FlakyStore(FolderStore(folder.newFolder("cloud")))
        val storage = PhoneStorage(folder.newFolder("phone"), store, plan)
        fill(storage, chain.blocks)
        var attempts = 0
        while (true) {
            try {
                storage.archive.upload(all = true, chunk = 10_000)
                break
            } catch (_: IOException) {
                check(++attempts < 200)
            }
        }
        assertTrue(store.failures > 2)
        check(storage, chain.blocks)
        storage.close()
    }

    @Test
    fun changedDataIsNoticedAndNeverReplacesTheLocalCopy() {
        val chain = TestChain(10).also { chain -> repeat(60) { chain.mine() } }
        val store = FlakyStore(FolderStore(folder.newFolder("cloud")))
        val phone = folder.newFolder("phone")
        val storage = PhoneStorage(phone, store, plan)
        fill(storage, chain.blocks)
        store.tampering = true
        assertThrows(Exception::class.java) { storage.archive.upload(all = true, chunk = 1 shl 20) }
        assertTrue(File(phone, "archive").list()!!.any { it.endsWith(".pack") })
        store.tampering = false
        while (true) {
            try {
                storage.archive.upload(all = true)
                break
            } catch (_: IOException) {
            }
        }
        store.tampering = true
        assertThrows(ArchiveFormatException::class.java) { storage.archive.block(3) }
    }

    @Test
    fun startingNeedsNoConnection() {
        val chain = TestChain(11).also { chain -> repeat(60) { chain.mine() } }
        val phone = folder.newFolder("phone")
        val storage = PhoneStorage(phone, FolderStore(folder.newFolder("cloud")), plan)
        fill(storage, chain.blocks)
        storage.archive.upload(all = true)
        storage.close()
        val offline = object : ObjectStore {
            override fun uploaded(name: String): Long = throw IOException("offline")
            override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long): Unit = throw IOException("offline")
            override fun read(name: String, offset: Long, length: Int): ByteArray = throw IOException("offline")
        }
        val again = PhoneStorage(phone, offline, plan)
        assertEquals(59L, again.tip)
        again.connect(chain.mine())
        again.archiveOldBlocks()
        assertThrows(IOException::class.java) { again.archive.block(3) }
        again.close()
    }

    @Test
    fun anOldTransactionShowsItsAmountsAndAddresses() {
        val chain = TestChain(12).also { chain -> repeat(60) { chain.mine() } }
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(folder.newFolder("cloud")), plan)
        fill(storage, chain.blocks)
        storage.archive.upload(all = true)
        val made = chain.blocks.flatMap { it.transactions }.associateBy { Hashes.hex(it.txid()) }
        val original = chain.blocks[30].transactions[3]
        val stored = storage.archive.transaction(30, 3)
        original.outputs.forEachIndexed { i, output ->
            assertEquals(output.value, stored.outputs[i].value)
            assertArrayEquals(output.scriptPubKey, stored.outputs[i].scriptPubKey)
        }
        storage.archive.spentCoins(stored).forEachIndexed { i, coin ->
            val expected = made[Hashes.hex(original.inputs[i].prevTxid)]!!.outputs[original.inputs[i].prevVout]
            assertEquals(expected.value, coin!!.value)
            assertArrayEquals(expected.scriptPubKey, coin.scriptPubKey)
        }
        storage.close()
    }

    @Test
    fun withoutEmbeddedDataEveryTxidStillMatchesTheHeader() {
        val chain = TestChain(13).also { chain -> repeat(60) { chain.mine() } }
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(folder.newFolder("cloud")), plan.copy(dropEmbeddedData = true))
        fill(storage, chain.blocks)
        var cut = 0
        ArchiveReplay(storage.archive).run { height, block ->
            val original = chain.blocks[height.toInt()]
            assertEquals(original.transactions.map { Hashes.hex(it.txid()) }, block.block.transactions.map { Hashes.hex(it.txid()) })
            if (block.isWhole) assertArrayEquals(original.serialize(), block.block.serialize()) else cut++
        }
        assertTrue(cut > 0)
        storage.close()
    }

    @Test
    fun aBlockThatDoesNotFollowIsRefused() {
        val chain = TestChain(14).also { chain -> repeat(8) { chain.mine() } }
        val storage = PhoneStorage(folder.newFolder("phone"), FolderStore(folder.newFolder("cloud")), plan)
        chain.blocks.take(5).forEach(storage::connect)
        assertThrows(IllegalArgumentException::class.java) { storage.connect(chain.blocks[6]) }
        assertEquals(4L, storage.tip)
        storage.close()
    }
}
