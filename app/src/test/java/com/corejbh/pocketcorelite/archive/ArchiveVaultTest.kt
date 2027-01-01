package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import java.io.File
import java.io.IOException
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveVaultTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plan = PhonePlan(
        recentBlocks = 12, frameBytes = 12_000, blocksPerFlush = 5, packBytes = 30_000,
        knownItemBytes = 1 shl 20, dropEmbeddedData = false
    )

    /** A disk that can be pulled out, forbidden, full or faulty. */
    private inner class Disk(name: String) {
        val root: File = folder.newFolder(name)
        val place = Place(PlaceKind.FOLDER, name, name)
        var trouble: PlaceProblem? = null
        var room = 1L shl 40
        var breaksAfter = Int.MAX_VALUE
        var corruptsNext = false
        var writes = 0

        fun archive() = root.listFiles()!!.single()
        fun packs() = root.walk().filter { it.name.endsWith(".pack") }.toList()

        fun open(archive: String): ManagedStore {
            val inner by lazy { FolderStore(File(root, archive)) }
            fun here() = trouble?.let { throw PlaceException(it, "$it") } ?: inner
            return object : ManagedStore {
                override fun uploaded(name: String) = here().uploaded(name)
                override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
                    if (++writes > breaksAfter) {
                        here().upload(name, offset, bytes.copyOf(bytes.size / 3), total)
                        trouble = PlaceProblem.MISSING
                        here()
                    }
                    if (bytes.size > room) throw PlaceException(PlaceProblem.FULL, "full")
                    room -= bytes.size
                    val data = if (corruptsNext && name.endsWith(".pack")) bytes.clone().also { it[7]++; corruptsNext = false } else bytes
                    here().upload(name, offset, data, total)
                }
                override fun read(name: String, offset: Long, length: Int) = here().read(name, offset, length)
                override fun objects() = here().objects()
                override fun delete(name: String) = here().delete(name)
                override fun freeBytes(): Long? = here().let { room }
                override fun removeIfEmpty() = here().removeIfEmpty()
            }
        }
    }

    private val disks = HashMap<String, Disk>()
    private fun disk(name: String) = disks.getOrPut(name) { Disk(name) }
    private val phone by lazy { folder.newFolder("phone") }
    private fun vault() = ArchiveVault(File(phone, "vault")) { place, archive -> disk(place.address).open(archive) }
    private val chain = TestChain(21).also { chain -> repeat(70) { chain.mine() } }

    private fun fill(storage: PhoneStorage, blocks: List<Block>) = blocks.forEach {
        storage.connect(it)
        storage.archiveOldBlocks()
    }

    private fun check(storage: PhoneStorage) {
        var count = 0L
        ArchiveReplay(storage.archive).run { height, block ->
            assertArrayEquals(chain.blocks[height.toInt()].serialize(), block.block.serialize())
            count++
        }
        assertEquals(storage.archive.nextHeight, count)
        assertTrue(count > 30)
    }

    private fun problem(block: () -> Unit) = assertThrows(PlaceException::class.java) { block() }.problem

    private fun filled(vault: ArchiveVault, place: Disk): PhoneStorage {
        val storage = PhoneStorage(File(phone, "node"), vault, plan)
        assertEquals(Choice.InUse, vault.choose(place.place, storage.archive))
        fill(storage, chain.blocks.take(60))
        storage.archive.upload()
        assertTrue(storage.archive.uploadedPackCount >= 3)
        return storage
    }

    @Test
    fun theChoiceIsRemembered() {
        var vault = vault()
        assertNull(vault.current)
        val storage = PhoneStorage(File(phone, "node"), vault, plan)
        fill(storage, chain.blocks)
        // Nothing chosen: packs wait on the phone.
        assertEquals(PlaceProblem.MISSING, problem { storage.archive.upload() })
        check(storage)
        vault.choose(disk("usb").place, storage.archive)
        storage.archive.upload()
        storage.close()
        vault = vault()
        assertEquals(disk("usb").place, vault.current)
        val again = PhoneStorage(File(phone, "node"), vault, plan)
        check(again)
        val status = vault.status(again.archive)
        assertTrue(status.usable)
        assertEquals(disk("usb").packs().sumOf { it.length() }, status.bytes)
        assertEquals("no test file is left", disk("usb").packs().size, disk("usb").archive().list()!!.count { !it.startsWith("list-") })
        again.close()
    }

    @Test
    fun movingCopiesVerifiesAndThenSwitches() {
        val vault = vault()
        val (usb, other) = disk("usb") to disk("other")
        val storage = filled(vault, usb)
        val needed = vault.choose(other.place, storage.archive) as Choice.NeedsMove
        assertEquals(storage.archive.uploadedPackCount, needed.packs)
        assertEquals(usb.place, vault.current)
        // The first copy of a pack is damaged on its way and is made again.
        other.corruptsNext = true
        val seen = ArrayList<MoveProgress>()
        assertTrue(vault.move(storage.archive) { seen.add(it) })
        assertEquals(other.place, vault.current)
        assertEquals(seen.last().totalBytes, seen.last().bytes)
        assertEquals(listOf(usb.place), vault.previous)
        // The old copy is untouched until the owner says so.
        assertEquals(usb.packs().map { it.name }.sorted(), other.packs().map { it.name }.sorted())
        check(storage)
        assertTrue(vault.clearPrevious(usb.place, storage.archive) > 0)
        assertEquals(0, usb.root.list()!!.size)
        assertTrue(vault.previous.isEmpty())
        check(storage)
        // New blocks go to the new place.
        fill(storage, chain.blocks.drop(60))
        storage.archive.upload(all = true)
        check(storage)
        storage.close()
    }

    @Test
    fun anInterruptedMoveLeavesEverythingReadable() {
        var vault = vault()
        val (usb, other) = disk("usb") to disk("other")
        var storage = filled(vault, usb)
        vault.choose(other.place, storage.archive)
        // Pulled out in the middle of the second pack.
        other.breaksAfter = other.writes + 2
        assertEquals(PlaceProblem.MISSING, problem { vault.move(storage.archive) })
        assertEquals(usb.place, vault.current)
        check(storage)
        storage.close()
        // The app starts again, the disk is back, and blocks were added meanwhile.
        vault = vault()
        storage = PhoneStorage(File(phone, "node"), vault, plan)
        assertEquals(other.place, vault.target)
        other.trouble = null
        other.breaksAfter = Int.MAX_VALUE
        fill(storage, chain.blocks.drop(60))
        storage.archive.upload(all = true)
        var calls = 0
        assertFalse(vault.move(storage.archive, keepGoing = { ++calls < 2 }))
        assertEquals(usb.place, vault.current)
        assertTrue(vault.move(storage.archive))
        vault.clearPrevious(usb.place, storage.archive)
        check(storage)
        storage.close()
    }

    @Test
    fun aMissingForbiddenOrFullPlaceLosesNothing() {
        val vault = vault()
        val usb = disk("usb")
        val storage = filled(vault, usb)
        val packs = usb.packs().associate { it.name to it.readBytes().toList() }
        fill(storage, chain.blocks.drop(60))
        for (trouble in listOf(PlaceProblem.MISSING, PlaceProblem.NO_ACCESS, PlaceProblem.OFFLINE)) {
            usb.trouble = trouble
            assertEquals(trouble, problem { storage.archive.upload(all = true) })
            assertEquals(trouble, problem { storage.archive.block(0) })
            val status = vault.status(storage.archive)
            assertEquals(trouble, status.problem)
            assertFalse(status.usable)
            // Recent blocks and coins do not need the place.
            assertArrayEquals(chain.blocks[69].serialize(), storage.recentBlock(69)!!.serialize())
            // Another empty place is refused, because the archive could not follow.
            assertEquals(PlaceProblem.INCOMPLETE, problem { vault.choose(disk("other").place, storage.archive) })
            assertEquals(usb.place, vault.current)
        }
        usb.trouble = null
        usb.room = 1000
        assertEquals(PlaceProblem.FULL, problem { storage.archive.upload(all = true) })
        check(storage)
        usb.room = 1L shl 40
        storage.archive.upload(all = true)
        check(storage)
        packs.forEach { (name, bytes) -> assertEquals(bytes, File(usb.archive(), name).readBytes().toList()) }
        // No room for the whole archive: the move does not even begin.
        disk("other").room = 40L shl 20
        vault.choose(disk("other").place, storage.archive)
        disk("other").room = 32L shl 20
        assertEquals(PlaceProblem.FULL, problem { vault.move(storage.archive) })
        assertTrue(disk("other").packs().isEmpty())
        vault.cancelMove()
        assertNull(vault.target)
        check(storage)
        storage.close()
    }

    @Test
    fun theWrongDiskIsNoticedAndTheRightOneIsFoundAgain() {
        val vault = vault()
        val usb = disk("usb")
        val storage = filled(vault, usb)
        // Somebody deleted a file.
        val lost = usb.packs().first()
        val bytes = lost.readBytes()
        lost.delete()
        assertEquals(PlaceProblem.INCOMPLETE, vault.status(storage.archive).problem)
        assertEquals(1, vault.status(storage.archive).missing)
        lost.writeBytes(bytes)
        assertTrue(vault.status(storage.archive).usable)
        // The same files under a new address: nothing needs copying.
        usb.root.copyRecursively(disk("new").root)
        usb.trouble = PlaceProblem.NO_ACCESS
        assertEquals(Choice.InUse, vault.choose(disk("new").place, storage.archive))
        assertTrue(vault.previous.isEmpty())
        check(storage)
        storage.close()
    }

    @Test
    fun twoWaysToOneFolderAreNotTwoCopies() {
        val vault = vault()
        val usb = disk("usb")
        val storage = filled(vault, usb)
        val alias = Place(PlaceKind.FOLDER, "alias", "alias")
        disks["alias"] = usb
        assertTrue(vault.choose(alias, storage.archive) is Choice.NeedsMove)
        assertTrue(vault.move(storage.archive))
        assertEquals(alias, vault.current)
        assertTrue("nothing to clear, it would be the only copy", vault.previous.isEmpty())
        check(storage)
        storage.close()
    }

    @Test
    fun anOldCopyStaysWhenTheNewOneHasGaps() {
        val vault = vault()
        val (usb, other) = disk("usb") to disk("other")
        val storage = filled(vault, usb)
        vault.choose(other.place, storage.archive)
        vault.move(storage.archive)
        val before = usb.packs().size
        other.packs().last().delete()
        assertEquals(PlaceProblem.INCOMPLETE, problem { vault.clearPrevious(usb.place, storage.archive) })
        assertEquals(before, usb.packs().size)
        assertEquals(listOf(usb.place), vault.previous)
        storage.close()
    }

    @Test
    fun aPlaceThatCannotContinueAFileIsRefused() {
        val storage = PhoneStorage(File(phone, "node"), vault(), plan)
        val unfit = ArchiveVault(File(phone, "other-vault")) { _, archive ->
            val inner = FolderStore(File(disk("cloud").root, archive))
            object : ManagedStore by inner {
                override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
                    if (offset > 0) throw UnsupportedOperationException("cannot append")
                    inner.upload(name, offset, bytes, total)
                }
            }
        }
        assertEquals(PlaceProblem.UNSUITABLE, problem { unfit.choose(disk("cloud").place, storage.archive) })
        assertNull(unfit.current)
        storage.close()
    }

    @Test
    fun aDamagedUploadIsSentAgain() {
        val vault = vault()
        val usb = disk("usb")
        val storage = PhoneStorage(File(phone, "node"), vault, plan)
        vault.choose(usb.place, storage.archive)
        fill(storage, chain.blocks)
        usb.corruptsNext = true
        assertEquals(PlaceProblem.DAMAGED, problem { storage.archive.upload() })
        storage.archive.upload()
        check(storage)
        storage.close()
    }

    @Test
    fun aPackSealedEarlyIsNeverReopened() {
        val storage = PhoneStorage(File(phone, "node"), vault().also { it.choose(disk("usb").place, CloudArchive(folder.newFolder(), it)) }, plan)
        for (part in chain.blocks.chunked(9)) {
            fill(storage, part)
            storage.archive.upload(all = true)
        }
        check(storage)
        storage.close()
    }

    @Test
    fun driveHoldsTheArchiveLikeADisk() {
        val drive = FakeDrive()
        val vault = ArchiveVault(File(phone, "vault")) { place, archive ->
            if (place.kind == PlaceKind.DRIVE) DriveStore(drive, drive, archive, File(phone, "sessions"), {}, "https://api.test") else disk(place.address).open(archive)
        }
        val storage = filled(vault, disk("usb"))
        val place = Place(PlaceKind.DRIVE, "drive", "Google Drive")
        assertTrue(vault.choose(place, storage.archive) is Choice.NeedsMove)
        assertTrue(vault.move(storage.archive))
        vault.clearPrevious(disk("usb").place, storage.archive)
        fill(storage, chain.blocks.drop(60))
        storage.archive.upload(all = true)
        check(storage)
        drive.revoked = true
        drive.expireToken()
        assertEquals(PlaceProblem.SIGN_IN, vault.status(storage.archive).problem)
        // The owner agrees again and everything is as before.
        drive.revoked = false
        vault.reopen()
        assertTrue(vault.status(storage.archive).usable)
        check(storage)
        storage.close()
    }

    @Test
    fun theFullTestUsesRealBlocksAndLeavesNothingBehind() {
        val sample = File("src/main/assets/blocks/mainnet-first-1000.packed")
        val root = folder.newFolder("checked")
        val store = FolderStore(root)
        val result = sample.inputStream().use { PlaceCheck.run(it, File(folder.root, "work"), store) }
        assertTrue(result.blocks > 900)
        assertTrue(result.storedBytes < result.originalBytes)
        assertTrue(result.fetchedBytes >= result.storedBytes)
        assertEquals(0, root.list()!!.size)
        assertFalse(File(folder.root, "work").exists())
        val broken = object : ManagedStore by store {
            override fun read(name: String, offset: Long, length: Int): ByteArray = throw IOException("gone")
            override fun readAll(parts: List<ObjectStore.Part>): List<ByteArray> = throw IOException("gone")
        }
        assertThrows(IOException::class.java) { sample.inputStream().use { PlaceCheck.run(it, File(folder.root, "work"), broken) } }
        assertEquals(0, root.list()!!.size)
    }
}
