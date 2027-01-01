package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NodeStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(4)
    private val hash = "00000000000000000001595977e6000ce56129f5c9b4073e31ccc30b90b97da9"
    private val node by lazy { File(folder.root, "node").also(::fill) }
    private val place by lazy { File(folder.root, "place").apply { mkdirs() } }
    private val store by lazy { FolderStore(place) }
    private val incoming by lazy { File(folder.root, "incoming") }

    private fun fill(node: File) {
        fun put(path: String, size: Int) = File(node, path).let {
            it.parentFile!!.mkdirs()
            it.writeBytes(ByteArray(size).also(random::nextBytes))
        }
        for (folder in listOf("data/chainstate", "data/blocks/index")) {
            put("$folder/CURRENT", 16)
            put("$folder/MANIFEST-000012", 900)
            put("$folder/000013.log", 0)
            repeat(4) { put("$folder/00002$it.ldb", 20_000 + it * 777) }
            put("$folder/LOCK", 0)
            put("$folder/LOG", 50)
        }
        put("data/blocks/blk00007.dat", 70_000)
        put("data/blocks/rev00007.dat", 9_000)
        put("data/blocks/xor.dat", 8)
        put("data/debug.log", 500)
        put("data/peers.dat", 500)
        put("bitcoin.conf", 100)
        put("archive/frames.catalog", 8_400)
        put("archive/blocks-000003.pack", 31_000)
        put("archive/items.known", 5_000)
        put("parents/0000000", 4_000)
        put("archiver.properties", 40)
    }

    private fun contents(root: File) = stateFiles(root).associate { it.path to File(root, it.path).readBytes().toList() }

    @Test
    fun theOtherPhoneGetsTheSameFilesAndNothingPrivate() {
        assertTrue(StateWriter(node, store, 50_000).save(965_000, hash))
        val reader = StateReader(store)
        assertEquals(listOf(965_000L), reader.heights())
        val list = reader.list(965_000)
        assertEquals(hash, list.blockHash)
        assertTrue(list.files.none { it.path.contains("debug") || it.path.contains("peers") || it.path.contains("conf") || it.path.contains("LO") })
        assertTrue(reader.restore(list, incoming))
        assertEquals(contents(node), contents(incoming))
    }

    @Test
    fun savingAndFetchingGoOnWhereTheyStopped() {
        var left = 0
        var rounds = 0
        while (!StateWriter(node, store, 50_000).trySave(840_000, hash, { left-- > 0 })) {
            assertEquals("nothing half done is offered", emptyList<Long>(), StateReader(store).heights())
            left = 2
            rounds++
        }
        assertTrue(rounds > 1)
        val reader = StateReader(store)
        val list = reader.list(840_000)
        rounds = 0
        left = 0
        while (!reader.restore(list, incoming, { left-- > 0 })) {
            left = 2
            rounds++
        }
        assertTrue(rounds > 1)
        assertEquals(contents(node), contents(incoming))
        assertFalse(File(incoming, "parts.done").exists())
    }

    @Test
    fun whatWasChangedInThePlaceIsNotTaken() {
        StateWriter(node, store, 50_000).save(840_000, hash)
        val reader = StateReader(store)
        val list = reader.list(840_000)
        val part = File(place, StateList.partName(840_000, 2, list.parts[2]))
        part.writeBytes(part.readBytes().also { it[777]++ })
        val refused = assertThrows(PlaceException::class.java) { reader.restore(list, incoming) }
        assertEquals(PlaceProblem.DAMAGED, refused.problem)
        assertThrows(PlaceException::class.java) { reader.verify(list) }
        part.delete()
        assertEquals(emptyList<Long>(), reader.heights())
    }

    @Test
    fun aListCannotWriteOutsideItsFolder() {
        for (path in listOf("../evil", "data/chainstate/../../../evil", "/etc/passwd", "bitcoin.conf", "data/blocks/..", "data/chainstate/a/b", "place.properties")) {
            val list = StateList(1, hash, listOf(StateList.Entry(path, 1)), 10, listOf(ByteArray(32)))
            assertThrows(path, ArchiveFormatException::class.java) { StateList.decode(list.encode()) }
        }
        assertThrows(ArchiveFormatException::class.java) { StateList.decode(ByteArray(100)) }
    }
}
