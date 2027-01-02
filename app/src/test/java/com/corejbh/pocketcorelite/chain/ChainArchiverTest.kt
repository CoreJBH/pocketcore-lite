package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.ArchiveList
import com.corejbh.pocketcorelite.archive.ArchiveReplay
import com.corejbh.pocketcorelite.archive.CloudArchive
import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.ObjectStore
import com.corejbh.pocketcorelite.archive.outlinesOf
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.archive.TestChain
import com.corejbh.pocketcorelite.core.Block
import java.io.File
import java.io.IOException
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChainArchiverTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = ArchiverPlan(
        recentBlocks = 32, leastRecentBlocks = 16, limitBytes = 50_000_000, spareBytes = 100_000, mostWaitingBytes = 1 shl 20,
        frameBytes = 15_000, knownItemBytes = 1 shl 20, dropEmbeddedData = false, pruneStepBytes = 100_000, pruneAfter = 0
    )

    /** A place that can be out of reach. */
    private class Place(private val inner: ObjectStore) : ObjectStore by inner {
        var reachable = true
        var uploadsLeft = Int.MAX_VALUE
        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
            if (!reachable || --uploadsLeft < 0) throw PlaceException(PlaceProblem.OFFLINE, "No connection")
            inner.upload(name, offset, bytes, total)
        }
        override fun uploaded(name: String): Long {
            if (!reachable) throw PlaceException(PlaceProblem.OFFLINE, "No connection")
            return inner.uploaded(name)
        }
    }

    private var fileBytes = 60_000
    private val core by lazy { FakeCore(File(folder.root, "core"), chain, fileBytes) }
    private val place by lazy { Place(FolderStore(File(folder.root, "place"))) }

    private fun archiver(plan: ArchiverPlan = this.plan) = File(folder.root, "phone").let { phone ->
        ChainArchiver(phone, CloudArchive(File(phone, "archive"), place, PACK), CoreBlockFiles(File(folder.root, "core")), core, plan)
    }

    private fun drive(archiver: ChainArchiver) {
        do {
            val more = archiver.work()
            archiver.send()
        } while (more)
    }

    /** Everything that left Core comes back from the place alone, byte for byte. */
    private fun check(upTo: Long) {
        val archive = CloudArchive(File(folder.root, "phone/archive"), place, PACK)
        assertEquals(upTo, archive.nextHeight)
        var next = 0
        ArchiveReplay(archive).run { height, stored ->
            assertEquals(next.toLong(), height)
            assertArrayEquals(chain[next++].serialize(), stored.block.serialize())
        }
        assertEquals(upTo, next.toLong())
    }

    @Test
    fun theWholeChainLeavesThePhoneAndComesBackUnchanged() {
        archiver().use { archiver ->
            for (height in 20L until chain.size step 20) {
                core.connect(height)
                drive(archiver)
                assertTrue(core.network)
                // Nothing that is not in the place yet is missing on the phone.
                val files = CoreBlockFiles(File(folder.root, "core")).apply { refresh() }
                for (kept in archiver.archive.storedHeight..height) assertTrue(files.has(chain[kept.toInt()].blockHash()))
            }
            assertTrue(archiver.archive.nextHeight > chain.size - 16 - 64)
            assertTrue(File(folder.root, "core").listFiles()!!.size < 20)
            check(archiver.archive.nextHeight)
        }
    }

    /** Core, the app, or both are ended at any moment, and nothing is lost or kept twice. */
    @Test
    fun itGoesOnFromWhereverItWasKilled() {
        val random = Random(11)
        var height = 0L
        var kills = 0
        while (height < chain.size - 1) {
            val archiver = archiver()
            core.questionsLeft = 5 + random.nextInt(150)
            core.dieWhilePruning = random.nextInt(3) == 0
            place.uploadsLeft = random.nextInt(6)
            try {
                repeat(1 + random.nextInt(4)) {
                    height = minOf(chain.size - 1L, height + random.nextInt(18))
                    core.connect(height)
                    archiver.work { random.nextInt(30) > 0 }
                    archiver.send(random.nextInt(4) == 0)
                }
            } catch (killed: IOException) {
                assertEquals("killed", killed.message)
                kills++
            }
            // Killed like by the system: nothing is closed, and the next one finds what is on the disk.
            core.restart()
        }
        assertTrue("only $kills kills", kills > 10)
        place.uploadsLeft = Int.MAX_VALUE
        core.connect(chain.size - 1L)
        archiver().use { archiver ->
            drive(archiver)
            archiver.send(all = true)
            check(archiver.archive.nextHeight)
        }
    }

    @Test
    fun withoutThePlaceNothingIsDeletedAndNewBlocksAreRefused() {
        val small = plan.copy(limitBytes = 1_700_000, spareBytes = 50_000)
        archiver(small).use { archiver ->
            place.reachable = false
            var height = 0L
            while (core.network && height < chain.size - 1) {
                height += 5
                core.connect(height)
                archiver.work()
                archiver.send()
            }
            assertFalse(core.network)
            assertEquals(Hold.PLACE, archiver.state.hold)
            assertEquals(PlaceProblem.OFFLINE, archiver.state.problem)
            assertEquals(0L, archiver.state.stored)
            val files = CoreBlockFiles(File(folder.root, "core")).apply { refresh() }
            for (kept in 0..height) assertTrue(files.has(chain[kept.toInt()].blockHash()))

            place.reachable = true
            while (height < chain.size - 1) {
                repeat(3) {
                    archiver.send(all = true)
                    archiver.work()
                }
                assertTrue("held at $height: ${archiver.state}", core.network)
                height = minOf(chain.size - 1L, height + 5)
                core.connect(height)
            }
            check(archiver.archive.nextHeight)
        }
    }

    /** A new phone finds in the place where every block is, so losing this one does not lose the archive. */
    @Test
    fun theListOfPacksIsInThePlaceToo() {
        archiver().use { archiver ->
            for (height in 50L until chain.size step 50) {
                core.connect(height)
                drive(archiver)
            }
            archiver.send(all = true)
        }
        val parts = File(folder.root, "place").listFiles()!!.filter { it.name.startsWith("list-") }.sortedBy { it.name }.map { ArchiveList.decode(it.readBytes()) }
        assertTrue(parts.size > 1)
        assertEquals(0, parts.first().first)
        parts.zipWithNext { a, b -> assertEquals(a.end, b.first) }
        val catalog = File(folder.root, "phone/archive/frames.catalog").readBytes()
        assertArrayEquals(catalog, parts.flatMap { it.records }.fold(ByteArray(0)) { all, record -> all + record })
        val damaged = File(folder.root, "place/" + ArchiveList.name(0)).readBytes().also { it[40]++ }
        assertThrows(ArchiveFormatException::class.java) { ArchiveList.decode(damaged) }
    }

    /** "A month": the newest blocks can be read with the place out of reach, until the room is needed. */
    @Test
    fun copiesOfTheNewestPacksStayHere() {
        archiver(plan.copy(recentBlocks = 16, copiedBlocks = 200)).use { archiver ->
            core.catchingUp = false
            for (height in 40L until chain.size step 20) {
                core.connect(height)
                drive(archiver)
            }
            val tip = core.tip()
            place.reachable = false
            assertTrue(archiver.archive.copyBytes > 0)
            val height = tip - 150
            assertArrayEquals(chain[height.toInt()].transactions[1].serialize(), archiver.archive.nearTransaction(height, 1)!!.serialize())
            archiver.change(archiver.plan.copy(limitBytes = 1_500_000))
            archiver.work()
            assertEquals(0L, archiver.archive.copyBytes)
        }
    }

    /** After a restart Core's coins were just behind its oldest file, and from then on nothing was deleted. */
    @Test
    fun deletingGoesOnWhenTheCoinsAreBehindTheOldestFile() {
        core.connect(200)
        archiver().use(::drive)
        // All files behind the coins are gone, as after a deletion just before the kill.
        File(folder.root, "phone/archiver.properties").writeText("coins=1")
        val before = core.written
        archiver().use { archiver ->
            core.connect(400)
            drive(archiver)
            drive(archiver)
        }
        assertTrue(core.written > before)
        assertTrue(File(folder.root, "core").listFiles()!!.size < 20)
    }

    /** "Delete node data": the archive stays, Core validates again, and the archive continues where it ended. */
    @Test
    fun coreMayStartOverFromTheFirstBlock() {
        core.connect(300)
        archiver().use(::drive)
        val archived = CloudArchive(File(folder.root, "phone/archive"), place, PACK).nextHeight
        core.startOver()
        archiver().use { archiver ->
            for (height in 10L..410 step 50) {
                core.connect(height)
                drive(archiver)
                if (height < archived) assertEquals(archived, archiver.archive.nextHeight)
                // What a kill would need is there.
                core.restart()
                core.connect(height)
            }
            archiver.send(all = true)
            assertTrue(archiver.archive.nextHeight > archived)
            check(archiver.archive.nextHeight)
        }
    }

    /** Killed before it had written its list of blocks, Core writes over its own files. The old ones behind must not hide the new ones. */
    @Test
    fun filesThatAreWrittenOverAreReadAgain() {
        fileBytes = 10_000_000
        core.connect(150)
        var archiver = archiver()
        drive(archiver)
        archiver.close()
        core.startOverInPlace()
        core.connect(40)
        core.startOverInPlace()
        archiver = archiver()
        archiver.work()
        core.connect(chain.size - 1L)
        repeat(40) {
            try {
                archiver.work()
                archiver.send()
            } catch (_: IOException) {
                // As the runner does after a failure.
                archiver.close()
                archiver = archiver()
            }
        }
        assertTrue("stopped at ${archiver.archive.nextHeight}", archiver.archive.nextHeight > chain.size - 16 - 64)
        archiver.send(all = true)
        check(archiver.archive.nextHeight)
        archiver.close()
    }

    /**
     * A phone on which packs leave more slowly than blocks arrive. Nobody presses
     * anything: when the arrival of blocks was stopped, it has to go on by itself.
     * Returns what is wrong when it does not.
     */
    private fun slowPlace(plan: ArchiverPlan, every: Int, step: Int): String? {
        val phone = File(folder.newFolder(), "phone")
        val files = File(phone.parentFile, "core")
        val core = FakeCore(files, chain, 20_000)
        val place = FolderStore(File(phone.parentFile, "place"))
        ChainArchiver(phone, CloudArchive(File(phone, "archive"), place, PACK), CoreBlockFiles(files), core, plan).use { archiver ->
            var height = 20L
            var round = 0
            var still = 0
            core.connect(height)
            while (height < chain.size - 1) {
                archiver.work()
                // As the runner does it.
                if (++round % every == 0) archiver.send(archiver.wantsAll)
                if (core.network) {
                    still = 0
                    height = minOf(chain.size - 1L, height + step)
                    core.connect(height)
                } else if (++still > 20 * every) {
                    val now = archiver.state
                    return "raw ${plan.mostRawBytes}, limit ${plan.limitBytes}, sent every $every rounds, $step blocks a round: nothing arrives any more at $height. " +
                        "hold=${now.hold} archived=${now.archived} stored=${now.stored} waiting=${now.waitingBytes} phone=${now.phoneBytes} core=${now.coreBytes}"
                }
            }
        }
        return null
    }

    /** In 0.3.0 this stopped for good: the blocks were below the bound, but not far enough, and nothing was deleted any more. */
    @Test
    fun blocksGoOnArrivingAfterTheArchiveWasBehind() {
        val small = plan.copy(pruneStepBytes = 60_000)
        val stuck = listOf(160_000L, 200_000L).flatMap { raw -> listOf(1, 10).flatMap { every -> listOf(2, 9).mapNotNull { step -> slowPlace(small.copy(mostRawBytes = raw), every, step) } } }
        assertTrue("${stuck.size} of 8 are stuck\n" + stuck.joinToString("\n"), stuck.isEmpty())
    }

    /** And here it waited for a pack that was not full and that nothing could fill any more. */
    @Test
    fun blocksGoOnArrivingAfterTheLimitWasNear() {
        val small = plan.copy(pruneStepBytes = 60_000, spareBytes = 30_000)
        val stuck = listOf(1_250_000L, 1_300_000L, 1_350_000L).flatMap { limit -> listOf(3, 10).mapNotNull { every -> slowPlace(small.copy(limitBytes = limit), every, 5) } }
        assertTrue("${stuck.size} of 6 are stuck\n" + stuck.joinToString("\n"), stuck.isEmpty())
    }

    /** What Core needs is above the limit. That is told, nothing is deleted for it, and a higher limit is enough to go on. */
    @Test
    fun aHigherLimitIsEnoughToGoOn() {
        core.connect(200)
        val small = plan.copy(limitBytes = 1_100_000, spareBytes = 30_000)
        archiver(small).use { archiver ->
            repeat(40) {
                archiver.work()
                archiver.send(archiver.wantsAll)
            }
            assertEquals(Hold.LIMIT, archiver.state.hold)
            assertFalse(core.network)
            assertEquals(0L, archiver.state.waitingBytes)
            archiver.change(small.copy(limitBytes = 50_000_000))
            archiver.work()
            assertEquals(Hold.NONE, archiver.state.hold)
            assertTrue(core.network)
        }
    }

    private val outlines by lazy { outlinesOf(chain) }

    private fun checkOutlines(archive: CloudArchive) {
        for (height in 0 until archive.nextHeight) assertEquals(outlines[height.toInt()], archive.outline(height))
        assertEquals(archive.nextHeight, archive.outlinedBlocks)
    }

    /** Every block that leaves keeps its outline here, whatever ends the app on the way. */
    @Test
    fun outlinesAreHereFromTheStart() {
        val random = Random(5)
        var height = 0L
        while (height < chain.size - 1) {
            val archiver = archiver()
            core.questionsLeft = 20 + random.nextInt(200)
            try {
                repeat(3) {
                    height = minOf(chain.size - 1L, height + random.nextInt(30))
                    core.connect(height)
                    archiver.work()
                    archiver.send(random.nextInt(4) == 0)
                }
            } catch (killed: IOException) {
                assertEquals("killed", killed.message)
            }
            core.restart()
        }
        place.reachable = false
        archiver().use { checkOutlines(it.archive) }
    }

    /** Version 0.3.0 and 0.3.1 kept no outlines. Going on from them nothing is archived again. */
    @Test
    fun anArchiveOfAnOlderVersionGoesOn() {
        val outlined = File(folder.root, "phone/archive/outlines")
        archiver().use { old ->
            for (height in 20L..200 step 20) {
                core.connect(height)
                drive(old)
            }
            assertTrue(old.archive.waitingBytes > 0)
        }
        outlined.deleteRecursively()
        val packs = File(folder.root, "place").listFiles()!!.filter { it.name.endsWith(".pack") }.associate { it.name to it.readBytes().toList() }
        assertTrue(packs.size > 3)
        archiver().use { archiver ->
            val before = archiver.archive.nextHeight
            assertEquals(0L, archiver.archive.outlinedBlocks)
            var height = 200L
            while (height < chain.size - 1) {
                height = minOf(chain.size - 1L, height + 20)
                core.connect(height)
                drive(archiver)
                archiver.catchUp()
            }
            while (archiver.catchUp()) continue
            assertTrue(archiver.archive.nextHeight > before)
            checkOutlines(archiver.archive)
            assertEquals(archiver.archive.nextHeight, archiver.state.outlined)
            check(archiver.archive.nextHeight)
        }
        // What the older version had sent is still the same.
        for ((name, bytes) in packs) assertEquals(bytes, File(folder.root, "place/$name").readBytes().toList())
    }

    /** One pack that is damaged in the place and one that is missing there do not keep the others from the phone. */
    @Test
    fun outlinesOfAllPacksButTheDamagedOnes() {
        archiver().use { archiver ->
            core.connect(200)
            drive(archiver)
            File(folder.root, "phone/archive/outlines").deleteRecursively()
        }
        val packs = File(folder.root, "place").listFiles()!!.filter { it.name.endsWith(".pack") }.sorted()
        assertTrue(packs.size > 3)
        val whole = packs[1].readBytes()
        packs[1].writeBytes(whole.copyOf().also { it[10]++ })
        packs[2].renameTo(File(folder.root, "elsewhere"))
        archiver().use { archiver ->
            archiver.work()
            var failures = 0
            while (true) {
                val more = try {
                    archiver.catchUp()
                } catch (_: Exception) {
                    failures++ < 10
                }
                if (!more) break
            }
            assertEquals(2, failures)
            assertEquals(listOf(2, 1), archiver.archive.packsWithoutOutlines())
        }
        packs[1].writeBytes(whole)
        File(folder.root, "elsewhere").renameTo(packs[2])
        archiver().use { archiver ->
            archiver.work()
            while (archiver.catchUp()) continue
            checkOutlines(archiver.archive)
        }
    }

    @Test
    fun outlinesWaitForRoomOnThePhone() {
        archiver().use { archiver ->
            core.connect(200)
            drive(archiver)
            File(folder.root, "phone/archive/outlines").deleteRecursively()
        }
        archiver().use { archiver ->
            archiver.work()
            archiver.change(archiver.plan.copy(limitBytes = archiver.state.phoneBytes + 150_000))
            assertFalse(archiver.catchUp())
            archiver.work()
            assertTrue(archiver.state.outlinesNeedRoom)
            archiver.change(archiver.plan.copy(limitBytes = 50_000_000))
            while (archiver.catchUp()) continue
            archiver.work()
            assertFalse(archiver.state.outlinesNeedRoom)
            checkOutlines(archiver.archive)
            // When the room is needed the oldest go first, and the node goes on.
            archiver.change(archiver.plan.copy(limitBytes = archiver.state.phoneBytes + archiver.plan.spareBytes - archiver.archive.outlineBytes / 2))
            archiver.work()
            assertEquals(Hold.NONE, archiver.state.hold)
            assertTrue(archiver.state.outlined in 1 until archiver.archive.nextHeight)
            assertEquals(null, archiver.archive.outline(0))
            assertEquals(outlines[archiver.archive.nextHeight.toInt() - 1], archiver.archive.outline(archiver.archive.nextHeight - 1))
        }
    }

    private companion object {
        const val PACK = 40_000
        val chain: List<Block> by lazy { TestChain(5).apply { repeat(420) { mine(3) } }.blocks }
    }
}
