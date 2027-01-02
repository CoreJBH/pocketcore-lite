package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Hashes
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a read of old history costs in requests, and that it gives the same as before. */
class ArchiveReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = PhonePlan(
        recentBlocks = 12, frameBytes = 12_000, blocksPerFlush = 5, packBytes = 60_000,
        knownItemBytes = 1 shl 20, dropEmbeddedData = false
    )
    private val chain = TestChain(44).also { chain -> repeat(70) { chain.mine() } }

    /** Every list of parts that was asked for. What is asked for together is one wait. */
    private inner class Counting(private val inner: ObjectStore) : ObjectStore by inner {
        val waits = ArrayList<List<ObjectStore.Part>>()
        override fun readAll(parts: List<ObjectStore.Part>) = inner.readAll(parts).also { waits.add(parts) }
        fun count(block: () -> Unit): Pair<Int, Int> {
            waits.clear()
            block()
            return Pair(waits.size, waits.sumOf { it.size })
        }
    }

    private lateinit var store: Counting
    private val layout get() = File(folder.root, "phone/archive/frames.layout")

    @Before
    fun fill() {
        store = Counting(FolderStore(folder.newFolder("cloud")))
        open().use { storage ->
            chain.blocks.forEach {
                storage.connect(it)
                storage.archiveOldBlocks()
            }
            storage.archive.upload(all = true)
            assertTrue(storage.archive.uploadedPackCount > 2)
        }
    }

    private fun open() = PhoneStorage(File(folder.root, "phone"), store, plan)

    private fun compare(archive: CloudArchive) {
        for (height in 0 until archive.nextHeight) {
            val original = chain.blocks[height.toInt()]
            val whole = archive.block(height)
            assertEquals(original.transactions.size, whole.transactions.size)
            for (i in original.transactions.indices step 3) {
                val one = archive.transaction(height, i)
                for (stored in listOf(one, whole.transactions[i])) {
                    original.transactions[i].outputs.forEachIndexed { n, output ->
                        assertEquals(output.value, stored.outputs[n].value)
                        assertArrayEquals(output.scriptPubKey, stored.outputs[n].scriptPubKey)
                    }
                    stored.inputs.forEachIndexed { n, input -> if (input.witness.isNotEmpty() && input.missing == MissingKey.NONE) {
                        input.witness.forEachIndexed { w, item -> assertArrayEquals(original.transactions[i].witnesses[n][w], item) }
                    } }
                }
            }
        }
        var blocks = 0
        ArchiveReplay(archive).run { height, block ->
            assertArrayEquals(chain.blocks[height.toInt()].serialize(), block.block.serialize())
            blocks++
        }
        assertEquals(archive.nextHeight, blocks.toLong())
    }

    @Test
    fun aReadAsksForEverythingTogether() {
        val height = open().use { it.archive.nextHeight - 2 }
        fun cost(read: (CloudArchive) -> Unit) = open().use { storage -> store.count { read(storage.archive) } }
        // One wait for the structure, one for what it refers to.
        assertTrue(cost { it.transaction(height, 2) }.first <= 2)
        assertTrue(cost { it.block(height) }.first <= 2)
        val (waits, requests) = cost { archive ->
            val made = chain.blocks.flatMap { it.transactions }.associateBy { Hashes.hex(it.txid()) }
            val original = chain.blocks[height.toInt()].transactions[2]
            archive.spentCoins(archive.transaction(height, 2)).forEachIndexed { i, coin ->
                val expected = made[Hashes.hex(original.inputs[i].prevTxid)]!!.outputs[original.inputs[i].prevVout]
                assertEquals(expected.value, coin!!.value)
                assertArrayEquals(expected.scriptPubKey, coin.scriptPubKey)
            }
        }
        assertTrue("$waits waits", waits <= 4)
        assertTrue("$requests requests", requests < 20)
    }

    @Test
    fun readingItAllTakesAboutOneRequestForEachPack() {
        open().use { storage ->
            val archive = storage.archive
            val (_, requests) = store.count { ArchiveReplay(archive).run { _, _ -> } }
            assertTrue("$requests requests", requests <= 2 * archive.uploadedPackCount + archive.frameCount / 8)
            assertEquals("nothing twice", archive.storedBytes, archive.fetchedBytes)
        }
    }

    @Test
    fun aScreenfulOfABlockIsReadByItself() {
        open().use { storage ->
            val height = storage.archive.nextHeight - 1
            val original = chain.blocks[height.toInt()].transactions
            val shown = storage.archive.transactions(height, 1..2)
            assertEquals(2, shown.size)
            shown.forEachIndexed { i, stored ->
                assertArrayEquals(original[1 + i].outputs[0].scriptPubKey, stored.outputs[0].scriptPubKey)
            }
            assertEquals(original.size, storage.archive.transactions(height, 0..10_000).size)
            assertTrue(storage.archive.transactions(height, 9_000..9_009).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { storage.archive.transaction(height, 9_000) }
        }
    }

    @Test
    fun anArchiveWithoutTheLayoutFileLearnsIt() {
        val written = layout.readBytes()
        open().use { compare(it.archive) }
        // As an app from before this file left it.
        assertTrue(layout.delete())
        open().use { compare(it.archive) }
        assertArrayEquals(written, layout.readBytes())
        // Damaged, and cut off in the middle of a record.
        layout.writeBytes(written.clone().also { it[2]++; it[17]++; it[35]++ }.copyOf(written.size - 5))
        open().use { compare(it.archive) }
        assertArrayEquals(written, layout.readBytes())
    }

    /** An archive that version 0.3.1 made from the first 320 blocks is still read, and is added to in the new way. */
    @Test
    fun anArchiveFromBeforeTheFlowIsStillRead() {
        val root = folder.newFolder("old")
        java.util.zip.ZipInputStream(javaClass.getResourceAsStream("/archive/made-by-0.3.1.zip")!!).use { zip ->
            generateSequence { zip.nextEntry }.forEach { File(root, it.name).apply { parentFile!!.mkdirs() }.writeBytes(zip.readBytes()) }
        }
        val originals = java.io.DataInputStream(java.util.zip.GZIPInputStream(File("src/main/assets/blocks/mainnet-first-1000.packed").inputStream())).use { input ->
            input.readInt()
            List(330) { ByteArray(input.readInt()).also(input::readFully) }
        }
        val old = File(root, "phone/archive/frames.catalog")
        fun archive() = CloudArchive(File(root, "phone/archive"), FolderStore(File(root, "place")), 16_000)
        fun check(archive: CloudArchive, upTo: Int) {
            var next = 0
            ArchiveReplay(archive).run { height, stored ->
                assertEquals(next.toLong(), height)
                assertArrayEquals(originals[next++], stored.block.serialize())
            }
            assertEquals(upTo, next)
        }
        assertTrue(old.isFile)
        check(archive(), 320)
        assertFalse(old.exists())
        check(archive(), 320)
        val view = object : ChainView {
            override fun find(txid: ByteArray): com.corejbh.pocketcorelite.core.TxRef? = null
            override fun txid(ref: com.corejbh.pocketcorelite.core.TxRef) = throw IllegalStateException()
            override fun output(ref: com.corejbh.pocketcorelite.core.TxRef, vout: Int) = throw IllegalStateException()
            override fun itemNumber(item: ByteArray) = -1L
            override fun item(number: Long, size: Int) = throw IllegalStateException()
        }
        archive().let {
            val more = originals.subList(320, 330).map { bytes -> LeanBlock(com.corejbh.pocketcorelite.core.Block.parse(bytes), emptyList()) }
            it.append(LeanFrame.encode(320, more, view, it.shortItems, it.longItems), 320, 10, 2_160)
            assertEquals(0L, it.blocksWithoutFlow)
            it.upload(all = true)
        }
        check(archive(), 330)
    }
}
