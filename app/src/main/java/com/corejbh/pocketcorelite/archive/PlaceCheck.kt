package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** What a full test of a place measured. */
data class PlaceCheckResult(
    val blocks: Int,
    val originalBytes: Long,
    val storedBytes: Long,
    val fetchedBytes: Long,
    val writeMillis: Long,
    val readMillis: Long
)

/**
 * Takes real blocks all the way: through [PhoneStorage], into the place, and back
 * out of it, and compares every block with the original. It uses files of its own
 * and removes them, so the real archive is not involved.
 */
object PlaceCheck {
    private val plan = PhonePlan(
        recentBlocks = 8, frameBytes = 16_000, blocksPerFlush = 256, packBytes = 40_000, knownItemBytes = 1L shl 20
    )

    /** [sample] is a compressed list of blocks from the first one on, each after its length. */
    fun run(sample: InputStream, work: File, store: ManagedStore, progress: (String) -> Unit = {}): PlaceCheckResult {
        work.deleteRecursively()
        val own = OwnFiles(store, "test-%08x-".format(System.nanoTime().toInt()))
        try {
            val storage = PhoneStorage(work, own, plan)
            storage.use {
                val hashes = ArrayList<ByteArray>()
                DataInputStream(GZIPInputStream(sample)).use { input ->
                    val count = input.readInt()
                    progress("Encoding $count blocks")
                    repeat(count) {
                        val bytes = ByteArray(input.readInt()).also(input::readFully)
                        hashes.add(Hashes.sha256(bytes))
                        storage.connect(Block.parse(bytes))
                        storage.archiveOldBlocks()
                    }
                }
                progress("Writing to this place")
                val start = System.nanoTime()
                storage.archive.upload(all = true)
                val written = System.nanoTime()
                check(storage.archive.uploadedPacks().isNotEmpty()) { "nothing was written" }
                progress("Rebuilding the blocks from this place")
                var blocks = 0
                ArchiveReplay(storage.archive).run { height, block ->
                    if (!Hashes.sha256(block.block.serialize()).contentEquals(hashes[height.toInt()])) {
                        throw PlaceException(PlaceProblem.DAMAGED, "Block $height came back different")
                    }
                    blocks++
                }
                return PlaceCheckResult(
                    blocks, storage.archive.originalBytes, storage.archive.archivedBytes, storage.archive.fetchedBytes,
                    (written - start) / 1_000_000, (System.nanoTime() - written) / 1_000_000
                )
            }
        } finally {
            own.clear()
            work.deleteRecursively()
        }
    }

    /** Keeps the test's files apart from the archive's by their names. */
    private class OwnFiles(private val store: ManagedStore, private val prefix: String) : ObjectStore {
        private val names = LinkedHashSet<String>()

        override fun uploaded(name: String) = store.uploaded(prefix + name)

        override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
            names.add(name)
            store.upload(prefix + name, offset, bytes, total)
        }

        override fun read(name: String, offset: Long, length: Int) = store.read(prefix + name, offset, length)

        override fun readAll(parts: List<ObjectStore.Part>) =
            store.readAll(parts.map { ObjectStore.Part(prefix + it.name, it.offset, it.length) })

        fun clear() = names.forEach { runCatching { store.delete(prefix + it) } }
    }
}
