package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.ArchiveList
import com.corejbh.pocketcorelite.archive.ArchiveReplay
import com.corejbh.pocketcorelite.archive.CloudArchive
import com.corejbh.pocketcorelite.archive.DriveStore
import com.corejbh.pocketcorelite.archive.FakeDrive
import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.ObjectStore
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
        /** Runs while a piece is on its way, which takes as long as the connection wants. */
        var meanwhile: () -> Unit = {}
        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
            if (!reachable || --uploadsLeft < 0) throw PlaceException(PlaceProblem.OFFLINE, "No connection")
            meanwhile()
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

    /**
     * Blocks go on being archived while a pack is on its way, and uploading takes long.
     * In 0.3.0 and 0.3.1 the pack being filled was then sent as well, and what was added
     * to it meanwhile was neither sent nor kept.
     */
    @Test
    fun whatIsArchivedDuringAnUploadIsNotLost() {
        archiver().use { archiver ->
            var height = 0L
            var during = 0
            fun next(blocks: Int) {
                height = minOf(chain.size - 1L, height + blocks)
                core.connect(height)
                archiver.work()
            }
            place.meanwhile = {
                val before = archiver.archive.nextHeight
                next(10)
                if (archiver.archive.nextHeight > before) during++
            }
            while (height < chain.size - 1) {
                next(5)
                archiver.send()
            }
            assertTrue("blocks were added during $during uploads only", during > 3)
            place.meanwhile = {}
            drive(archiver)
            archiver.send(all = true)
            val status = archiver.archive.uploadedPacks()
            for (pack in status) assertEquals(pack.name, pack.bytes, File(folder.root, "place/${pack.name}").length())
            check(archiver.archive.nextHeight)
        }
    }

    /** Drive says what it holds, so a pack need not come back. Whatever it says is not taken on trust for a wrong file. */
    @Test
    fun aHashFromDriveIsEnoughAndAWrongFileStaysHere() {
        val drive = FakeDrive()
        val store = DriveStore(drive, drive, "pocketcore-archive-test", File(folder.root, "sessions"), {}, "https://api.test")
        val phone = File(folder.root, "phone")
        core.connect(200)
        ChainArchiver(phone, CloudArchive(File(phone, "archive"), store, 400_000), CoreBlockFiles(File(folder.root, "core")), core, plan.copy(mostWaitingBytes = 1 shl 26)).use { archiver ->
            while (archiver.work()) continue
            drive.spoils = true
            assertFalse(archiver.send(all = true))
            assertEquals(PlaceProblem.DAMAGED, archiver.state.problem)
            assertEquals(0, archiver.archive.uploadedPackCount)
            drive.tellsHashes = false
            assertFalse(archiver.send(all = true))
            assertEquals(PlaceProblem.DAMAGED, archiver.state.problem)
            assertEquals(0, drive.files.values.count { it.name.startsWith("blocks-") })
            drive.spoils = false
            drive.tellsHashes = true
            drive.downloaded = 0
            assertTrue(archiver.send(all = true))
            val sent = archiver.archive.storedBytes
            assertTrue("$sent", sent > 100_000)
            // A piece of each pack, and the list of packs.
            val packs = archiver.archive.uploadedPackCount
            assertTrue("${drive.downloaded} of $sent", drive.downloaded <= packs * (32 shl 10) + 100 + archiver.archive.frameCount * 84)
            core.connect(300)
            while (archiver.work()) continue
            drive.tellsHashes = false
            drive.downloaded = 0
            assertTrue(archiver.send(all = true))
            assertTrue(drive.downloaded >= archiver.archive.storedBytes - sent)
            ArchiveReplay(CloudArchive(File(phone, "archive"), store, 400_000)).run { height, stored -> assertArrayEquals(chain[height.toInt()].serialize(), stored.block.serialize()) }
        }
    }

    /** A warm phone does less, and a hot one nothing, without losing its place. */
    @Test
    fun aWarmPhoneGetsLessToDo() {
        var pace = 0.0
        val phone = File(folder.root, "phone")
        core.connect(150)
        ChainArchiver(phone, CloudArchive(File(phone, "archive"), place, PACK), CoreBlockFiles(File(folder.root, "core")), core, plan, pace = { pace }).use { archiver ->
            assertFalse(archiver.work())
            assertEquals(0L, archiver.archive.nextHeight)
            pace = 0.5
            drive(archiver)
            val easy = archiver.archive.nextHeight
            assertTrue(easy > 100)
            core.connect(250)
            pace = 0.3
            drive(archiver)
            assertTrue(archiver.archive.nextHeight > easy)
            core.connect(chain.size - 1L)
            pace = 0.9
            drive(archiver)
            check(archiver.archive.nextHeight)
        }
    }

    /** What 0.3.0 left behind: a pack in the place that ends before the catalog says. */
    @Test
    fun missingBlocksAreFoundAndTheOwnerDecides() {
        core.connect(200)
        archiver().use(::drive)
        val before = CloudArchive(File(folder.root, "phone/archive"), place, PACK)
        val packs = before.uploadedPacks()
        assertEquals(null, before.gaps(packs.associate { it.name to it.bytes }))
        // The whole folder is gone. What is still on the phone does not count.
        assertEquals(CloudArchive.Gaps(before.storedHeight, 0, true), before.gaps(emptyMap()))
        val cut = File(folder.root, "place/${packs[1].name}")
        java.io.RandomAccessFile(cut, "rw").use { it.setLength(cut.length() - 1) }
        fun sizes() = File(folder.root, "place").listFiles()!!.associate { it.name to it.length() }
        val gap = before.gaps(sizes())!!
        assertFalse(gap.all)
        assertThrows(IOException::class.java) { before.verifyPack(1, place) }

        var goesOn = false
        val phone = File(folder.root, "phone")
        val archive = CloudArchive(File(phone, "archive"), place, PACK)
        ChainArchiver(phone, archive, CoreBlockFiles(File(folder.root, "core")), core, plan, ::sizes, { goesOn }).use { archiver ->
            archiver.send()
            core.connect(260)
            repeat(3) {
                assertFalse(archiver.work())
                assertTrue(archiver.send())
            }
            assertEquals(Hold.GAPS, archiver.state.hold)
            assertEquals(gap, archiver.state.gaps)
            assertFalse(core.network)
            assertEquals(before.nextHeight, archive.nextHeight)
            goesOn = true
            drive(archiver)
            assertTrue(core.network)
            assertTrue(archive.nextHeight > before.nextHeight && archive.uploadedPackCount > packs.size)
            assertEquals(gap, archiver.state.gaps)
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
        val catalog = File(folder.root, "phone/archive/frames.index").readBytes()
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

    /** The peers of a Core that is stopped leave. So it is slowed down in time, and is never stopped for what waits here. */
    @Test
    fun coreIsSlowedDownInsteadOfStopped() {
        fun stops(heeds: Boolean): Pair<Int, Double> {
            val phone = File(folder.newFolder(), "phone")
            val files = File(phone.parentFile, "core")
            val core = FakeCore(files, chain, 20_000)
            val small = plan.copy(pruneStepBytes = 20_000, mostWaitingBytes = 160_000)
            var stops = 0
            var least = 1.0
            ChainArchiver(phone, CloudArchive(File(phone, "archive"), FolderStore(File(phone.parentFile, "place")), 20_000), CoreBlockFiles(files), core, small).use { archiver ->
                var height = 20.0
                var round = 0
                core.connect(20)
                while (height < chain.size - 1) {
                    archiver.work()
                    if (++round % 8 == 0) archiver.send(archiver.wantsAll)
                    least = minOf(least, core.share)
                    if (core.network) height = minOf(chain.size - 1.0, height + 9 * (if (heeds) core.share else 1.0)) else stops++
                    core.connect(height.toLong())
                }
            }
            return Pair(stops, least)
        }
        assertTrue(stops(heeds = false).first > 0)
        val (stops, least) = stops(heeds = true)
        assertEquals(0, stops)
        assertTrue("$least", least < 0.9)
    }

    /** What happened stays on the phone, and the place has the rest and a copy of it. Each part alone is of no use. */
    @Test
    fun theFlowStaysHereAndItsCopyBringsALostPhoneBack() {
        var whole = 0L
        archiver().use {
            core.connect(200)
            drive(it)
            it.send(all = true)
            while (it.archive.flowCopies < it.archive.uploadedPackCount) assertTrue(it.send())
            whole = it.archive.nextHeight
        }
        val phone = File(folder.root, "phone/archive")
        val flow = File(phone, "flow").listFiles()!!.sortedBy { it.name }
        assertTrue(flow.size > 3)
        check(whole)
        // Another phone that has the catalog and nothing else.
        val other = folder.newFolder("other")
        fun lose() {
            other.listFiles()!!.forEach { it.deleteRecursively() }
            listOf("frames.index", "packs.uploaded").forEach { File(phone, it).copyTo(File(other, it)) }
        }
        fun replay(archive: CloudArchive): Int {
            var blocks = 0
            ArchiveReplay(archive).run { height, stored -> assertArrayEquals(chain[height.toInt()].serialize(), stored.block.serialize()); blocks++ }
            return blocks
        }
        lose()
        CloudArchive(other, place, PACK).let {
            assertEquals(whole, it.blocksWithoutFlow)
            assertEquals(0L, it.flowBytes)
            assertEquals(whole.toInt(), replay(it))
            assertTrue(it.bringFlow())
            assertEquals(0L, it.blocksWithoutFlow)
            assertEquals(flow.sumOf { file -> file.length() }, it.flowBytes)
        }
        for (file in flow) assertArrayEquals(file.readBytes(), File(other, "flow/${file.name}").readBytes())
        // A flow that went bad here is noticed, and the copy is used.
        val bad = File(other, "flow/${flow[1].name}")
        bad.writeBytes(bad.readBytes().also { it[it.size / 2]++ })
        assertEquals(whole.toInt(), replay(CloudArchive(other, place, PACK)))
        // Without the copies there is no way back, and that is said.
        File(folder.root, "place").listFiles { file -> file.name.startsWith("flow-") }!!.forEach { it.delete() }
        assertThrows(ArchiveFormatException::class.java) { replay(CloudArchive(other, place, PACK)) }
        lose()
        CloudArchive(other, place, PACK).let {
            assertFalse(it.bringFlow())
            assertThrows(ArchiveFormatException::class.java) { it.frameBlocks(0) }
        }
        check(whole)
    }

    /** A pack whose flow went bad must not leave, because Core would delete the blocks then. */
    @Test
    fun aPackIsNotSentWithoutItsFlow() {
        archiver(plan.copy(pruneStepBytes = 1)).use {
            core.connect(60)
            it.work()
            val flow = File(folder.root, "phone/archive/flow/flow-000000.pack")
            val good = flow.readBytes()
            flow.writeBytes(good.copyOf().also { bytes -> bytes[9]++ })
            assertFalse(it.send())
            assertEquals(0, it.archive.uploadedPackCount)
            flow.writeBytes(good)
            assertTrue(it.send())
            assertTrue(it.archive.uploadedPackCount > 0)
        }
    }

    /** And here it waited for a pack that was not full and that nothing could fill any more. */
    @Test
    fun blocksGoOnArrivingAfterTheLimitWasNear() {
        val small = plan.copy(pruneStepBytes = 60_000, spareBytes = 30_000)
        val stuck = listOf(1_320_000L, 1_360_000L, 1_400_000L).flatMap { limit -> listOf(3, 10).mapNotNull { every -> slowPlace(small.copy(limitBytes = limit), every, 5) } }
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

    private companion object {
        const val PACK = 40_000
        val chain: List<Block> by lazy { TestChain(5).apply { repeat(420) { mine(3) } }.blocks }
    }
}
