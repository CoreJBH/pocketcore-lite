package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneLimitTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val known = 1L shl 20
    private val week = PhonePlan(
        recentBlocks = 40, leastRecentBlocks = 10, frameBytes = 12_000, blocksPerFlush = 5, packBytes = 30_000,
        knownItemBytes = known, dropEmbeddedData = false, limitBytes = 1L shl 40, spareBytes = 20_000
    )
    private val month = week.copy(recentBlocks = 10, copiedBlocks = 70)

    /** A place that answers only when it is told to. */
    private inner class Place : ManagedStore by FolderStore(folder.newFolder("place")) {
        private val files = FolderStore(File(folder.root, "place"))
        var trouble: PlaceProblem? = null
        private fun here() = trouble?.let { throw PlaceException(it, "trouble") } ?: files
        override fun uploaded(name: String) = here().uploaded(name)
        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) = here().upload(name, offset, bytes, total)
        override fun read(name: String, offset: Long, length: Int) = here().read(name, offset, length)
        override fun readAll(parts: List<ObjectStore.Part>) = here().readAll(parts)
    }

    private val place by lazy { Place() }
    private val chain = TestChain(33).also { chain -> repeat(160) { chain.mine() } }
    private fun open(plan: PhonePlan) = PhoneStorage(File(folder.root, "phone"), place, plan)

    /** Every block is still somewhere: as it came, or in the archive. */
    private fun complete(storage: PhoneStorage) {
        place.trouble = null
        var count = 0L
        ArchiveReplay(storage.archive).run { height, block ->
            assertArrayEquals(chain.blocks[height.toInt()].serialize(), block.block.serialize())
            count++
        }
        for (height in count..storage.tip) assertArrayEquals(chain.blocks[height.toInt()].serialize(), storage.recentBlock(height)!!.serialize())
    }

    private fun measured(storage: PhoneStorage) = File(folder.root, "phone").walk().filter { it.isFile }.sumOf { it.length() }

    /** Connects blocks until the phone refuses or the list ends. */
    private fun feed(storage: PhoneStorage, blocks: List<Block>): PhoneState {
        var state = storage.makeRoom()
        for (block in blocks) {
            if (!state.accepting) break
            storage.connect(block)
            state = storage.makeRoom()
            assertTrue("${storage.use()} is over ${storage.plan.limitBytes}", storage.use().total <= storage.plan.limitBytes)
        }
        return state
    }

    /** What an unlimited phone uses at the end, without the cache of fixed size. */
    private fun unlimited(plan: PhonePlan): PhoneUse {
        val storage = PhoneStorage(folder.newFolder(), FolderStore(folder.newFolder()), plan)
        chain.blocks.forEach {
            storage.connect(it)
            storage.makeRoom()
        }
        return storage.use().also { storage.close() }
    }

    @Test
    fun theReportedUseIsWhatIsOnDisk() {
        val storage = open(month)
        feed(storage, chain.blocks)
        // A few bytes of bookkeeping are not counted.
        assertTrue(measured(storage) - storage.use().total in 0..100)
        assertTrue(storage.use().copies > 0)
        storage.close()
        val again = open(month)
        assertTrue(measured(again) - again.use().total in 0..100)
        again.close()
    }

    @Test
    fun recentBlocksAreArchivedEarlyWhenRoomIsShort() {
        val usual = unlimited(week)
        val limit = usual.total - usual.recent / 3 + week.spareBytes
        val storage = open(week.copy(limitBytes = limit))
        val state = feed(storage, chain.blocks)
        assertTrue(state.accepting)
        assertEquals(159L, storage.tip)
        assertTrue("more than a week's distance is gone", storage.archive.nextHeight > 160 - week.recentBlocks)
        assertTrue("the newest blocks stay", storage.archive.nextHeight <= 160 - week.leastRecentBlocks)
        complete(storage)
        storage.close()
    }

    @Test
    fun aLongTimeOfflineStopsTheChainAndLosesNothing() {
        for (trouble in listOf(PlaceProblem.OFFLINE, PlaceProblem.FULL, PlaceProblem.SIGN_IN)) {
            File(folder.root, "phone").deleteRecursively()
            File(folder.root, "place").listFiles()?.forEach { it.delete() }
            place.trouble = null
            val usual = unlimited(week)
            var storage = open(week.copy(limitBytes = usual.total + 60_000))
            assertTrue(feed(storage, chain.blocks.take(60)).accepting)
            place.trouble = trouble
            val state = feed(storage, chain.blocks.drop(60))
            assertFalse(state.accepting)
            assertEquals(trouble, state.problem)
            assertTrue(state.message!!.startsWith("No new blocks are taken"))
            val tip = storage.tip
            assertTrue(tip in 60L..158L)
            assertThrows(PhoneFullException::class.java) { storage.connect(chain.blocks[tip.toInt() + 1]) }
            assertEquals(tip, storage.tip)
            // The same after the app was closed.
            storage.close()
            storage = open(storage.plan)
            assertEquals(tip, storage.tip)
            assertFalse(storage.makeRoom().accepting)
            complete(storage)
            val better = feed(storage, chain.blocks.drop(tip.toInt() + 1))
            assertTrue(better.accepting)
            assertNull(better.problem)
            assertEquals(159L, storage.tip)
            complete(storage)
            storage.close()
        }
    }

    @Test
    fun aMonthCanBeReadWithoutThePlace() {
        var storage = open(month)
        val state = feed(storage, chain.blocks)
        assertTrue("${state.readableFrom}", state.readableFrom in 1L..90L)
        assertTrue(storage.archive.uploadedPackCount > 3)
        storage.close()
        storage = open(month)
        place.trouble = PlaceProblem.OFFLINE
        var spends = 0
        for (height in state.readableFrom until storage.archive.nextHeight) {
            chain.blocks[height.toInt()].transactions.forEachIndexed { index, original ->
                val here = storage.archive.nearTransaction(height, index)!!
                assertArrayEquals(original.serialize(), here.serialize())
                if (index > 0) {
                    spends++
                    assertEquals(original.inputs.size, storage.archive.nearSpentCoins(height, index)!!.count { it != null })
                }
            }
        }
        assertTrue(spends > 50)
        assertEquals(0L, storage.archive.fetches)
        assertNull(storage.archive.nearTransaction(0, 0))
        complete(storage)
        storage.close()
    }

    @Test
    fun aWeekKeepsNoCopiesAndAMonthStartsWhenItIsChosen() {
        val storage = open(week)
        feed(storage, chain.blocks.take(90))
        assertEquals(0L, storage.use().copies)
        assertEquals(storage.archive.nextHeight, storage.makeRoom().readableFrom)
        storage.change(month)
        feed(storage, chain.blocks.drop(90))
        assertTrue(storage.makeRoom().readableFrom < 110)
        assertTrue(storage.use().copies > 0)
        storage.change(week)
        storage.makeRoom()
        assertEquals(0L, storage.use().copies)
        complete(storage)
        storage.close()
    }

    @Test
    fun copiesGoBeforeAnythingElse() {
        val usual = unlimited(month)
        val storage = open(month.copy(limitBytes = usual.total - usual.copies / 2 + month.spareBytes))
        val state = feed(storage, chain.blocks)
        assertTrue(state.accepting)
        assertTrue(storage.use().copies in 1 until usual.copies)
        assertTrue(state.readableFrom > 90)
        complete(storage)
        storage.close()
    }

    @Test
    fun aSmallerLimitIsReachedStepByStep() {
        val storage = open(month.copy(limitBytes = 1L shl 30))
        val before = feed(storage, chain.blocks).use
        assertTrue(before.copies > 0)
        // Small enough to cost the copies.
        storage.change(storage.plan.copy(limitBytes = before.total - before.copies + 30_000))
        val state = storage.makeRoom()
        assertTrue(state.accepting)
        assertTrue(state.use.copies < before.copies)
        // Too small for the coins alone: nothing is thrown away for it.
        storage.change(storage.plan.copy(limitBytes = known + 10_000))
        val stopped = storage.makeRoom()
        assertFalse(stopped.accepting)
        assertNull(stopped.problem)
        assertEquals("No new blocks are taken: the limit for this phone is too small", stopped.message)
        complete(storage)
        storage.change(storage.plan.copy(limitBytes = 1L shl 30))
        assertTrue(storage.makeRoom().accepting)
        assertThrows(IllegalArgumentException::class.java) { storage.change(storage.plan.copy(packBytes = 1)) }
        storage.close()
    }

    @Test
    fun theOfferedLimitsFitToday() {
        // The first limit holds for most of the way, not for the end.
        assertTrue(PhoneBudget.least > PhoneBudget.LIMITS.first() && PhoneBudget.least < PhoneBudget.LIMITS[1])
        assertTrue(PhoneBudget.most(PhoneHistory.WEEK) < PhoneBudget.LIMITS[1])
        assertTrue(PhoneBudget.usual(PhoneHistory.MONTH) < PhoneBudget.LIMITS[1])
        assertTrue(PhoneBudget.most(PhoneHistory.MONTH) < PhoneBudget.LIMITS[2])
        assertEquals(30..30, PhoneBudget.days(PhoneBudget.LIMITS[2]))
        assertTrue(PhoneBudget.days(PhoneBudget.LIMITS[1]).let { it.first in 7..30 && it.last in 20..30 })
        // What nobody chose is enough for a week and for every outline, with room for some growth.
        assertTrue(PhoneBudget.USUAL_LIMIT in PhoneBudget.LIMITS)
        assertTrue(PhoneBudget.most(PhoneHistory.WEEK) + PhoneBudget.OUTLINES < PhoneBudget.USUAL_LIMIT)
        assertEquals(1008, PhoneBudget.plan(PhoneHistory.WEEK, 10_000_000_000).recentBlocks)
        assertEquals(4320, PhoneBudget.plan(PhoneHistory.MONTH, 12_000_000_000).copiedBlocks)
    }
}
