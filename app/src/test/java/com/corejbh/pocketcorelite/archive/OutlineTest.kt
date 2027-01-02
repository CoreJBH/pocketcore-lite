package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the chain says about every block, in the words of an outline. */
fun outlinesOf(chain: List<Block>): List<OutlineBlock> {
    val places = HashMap<String, TxRef>()
    return chain.mapIndexed { height, block ->
        OutlineBlock(height.toLong(), block.transactions.mapIndexed { index, tx ->
            val made = OutlineTransaction(
                tx.inputs.map { input -> if (index == 0) OutlineInput(null, -1) else OutlineInput(places.getValue(Hashes.hex(input.prevTxid)), input.prevVout) },
                tx.outputs.map { OutlineOutput(it.value, CoinKind.entries[LeanFrame.typeOf(it.scriptPubKey)]) }
            )
            places[Hashes.hex(tx.txid())] = TxRef(height.toLong(), index)
            made
        })
    }
}

/** Old blocks can be looked at without the place, also those that were archived before outlines existed. */
class OutlineTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = PhonePlan(recentBlocks = 12, frameBytes = 12_000, blocksPerFlush = 5, packBytes = 20_000, knownItemBytes = 1 shl 20)
    private val chain = TestChain(7).also { chain -> repeat(90) { chain.mine() } }
    private val expected by lazy { outlinesOf(chain.blocks) }
    private val cloud by lazy { File(folder.root, "cloud") }

    private object Away : ObjectStore {
        private fun gone(): Nothing = throw PlaceException(PlaceProblem.OFFLINE, "No connection")
        override fun uploaded(name: String): Long = gone()
        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) = gone()
        override fun read(name: String, offset: Long, length: Int): ByteArray = gone()
        override fun discard(name: String) = gone()
    }

    private fun archive(store: ObjectStore = FolderStore(cloud)) = CloudArchive(File(folder.root, "phone/archive"), store, 20_000)

    /** An archive as an older version of the app leaves it: no outlines, and the last pack still here. */
    @Before
    fun fill() {
        PhoneStorage(File(folder.root, "phone"), FolderStore(cloud), plan).use { storage ->
            chain.blocks.forEach {
                storage.connect(it)
                storage.archiveOldBlocks()
                storage.archive.upload()
            }
        }
        assertTrue(archive().uploadedPackCount > 2)
        assertTrue(File(folder.root, "phone/archive").listFiles()!!.any { it.name.endsWith(".pack") })
    }

    private fun compare(archive: CloudArchive) {
        for (height in 0 until archive.nextHeight) assertEquals(expected[height.toInt()], archive.outline(height))
        assertEquals(archive.nextHeight, archive.outlinedBlocks)
    }

    @Test
    fun theyAreMadeFromWhatIsInThePlaceAndThenItIsNotNeeded() {
        val archive = archive()
        assertEquals(0L, archive.outlinedBlocks)
        assertNull(archive.outline(3))
        for (pack in archive.packsWithoutOutlines()) assertTrue(archive.fillOutlines(pack))
        compare(archive)
        val later = archive(Away)
        compare(later)
        assertTrue(later.outlineBytes * 5 < later.archivedBytes)
        // The coins of a transaction come from other blocks.
        val block = expected[60]
        val coins = later.outlineCoins(block.transactions[1])
        block.transactions[1].inputs.forEachIndexed { i, input ->
            assertEquals(expected[input.parent!!.height.toInt()].transactions[input.parent!!.txIndex].outputs[input.vout], coins[i])
        }
        // Addresses still need the place.
        assertThrows(PlaceException::class.java) { later.transaction(20, 1) }
    }

    @Test
    fun withoutThePlaceOnlyThePackThatIsHereIsDone() {
        val archive = archive(Away)
        val packs = archive.packsWithoutOutlines()
        assertTrue(archive.fillOutlines(packs.first()))
        assertThrows(PlaceException::class.java) { archive.fillOutlines(packs[1]) }
        assertEquals(packs.drop(1), archive.packsWithoutOutlines())
    }

    @Test
    fun aDamagedFileIsMadeAgain() {
        archive().let { a -> a.packsWithoutOutlines().forEach { a.fillOutlines(it) } }
        val file = File(folder.root, "phone/archive/outlines").listFiles()!!.minByOrNull { it.name }!!
        RandomAccessFile(file, "rw").use {
            it.seek(file.length() / 2)
            val byte = it.read()
            it.seek(file.length() / 2)
            it.write(byte xor 1)
        }
        val archive = archive()
        val blocks = (0 until archive.nextHeight).filter { archive.outline(it) != null }
        assertTrue(blocks.size < archive.nextHeight)
        assertEquals(listOf(0), archive.packsWithoutOutlines())
        assertTrue(archive.fillOutlines(0))
        compare(archive)
    }

    @Test
    fun thePlaceIsNotBelieved() {
        val name = cloud.listFiles()!!.filter { it.name.endsWith(".pack") }.minByOrNull { it.name }!!
        RandomAccessFile(name, "rw").use {
            it.seek(100)
            it.write(77)
        }
        val archive = archive()
        assertThrows(ArchiveFormatException::class.java) { archive.fillOutlines(0) }
        assertTrue(0 in archive.packsWithoutOutlines())
    }

    @Test
    fun stoppingInTheMiddleLeavesNothingBehind() {
        val archive = archive()
        assertFalse(archive.fillOutlines(0) { false })
        assertEquals(0L, archive.outlineBytes)
        assertTrue(0 in archive.packsWithoutOutlines())
    }

    @Test
    fun whatIsNotAnOutlineIsRefused() {
        val bytes = BlockOutline.encode(expected.take(20))
        assertEquals(expected.take(20), BlockOutline.decode(bytes, 0, 20))
        assertThrows(ArchiveFormatException::class.java) { BlockOutline.decode(bytes.copyOf(bytes.size / 3), 0, 20) }
    }
}
