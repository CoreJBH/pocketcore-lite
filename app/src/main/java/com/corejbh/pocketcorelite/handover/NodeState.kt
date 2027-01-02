package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.ObjectStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.archive.send
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Everything a second phone needs to go on where this one is, as files beside the
 * archive: Bitcoin Core's coins and block index, its newest blocks, and the
 * archiver's own lists.
 *
 * It is taken at a height whose coins Bitcoin Core knows by their hash, because
 * that is what lets the second phone find out by itself whether they are right
 * (see [StateCheck]). Nothing in here has to be believed.
 */
class StateList(
    val height: Long,
    /** As it is printed, highest byte first. */
    val blockHash: String,
    val files: List<Entry>,
    val partBytes: Int,
    /** SHA-256 of each part. A part is a slice of all files, one after another. */
    val parts: List<ByteArray>
) {
    class Entry(val path: String, val size: Long)

    val bytes: Long get() = files.sumOf { it.size }

    fun encode(): ByteArray {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).run {
            writeUTF(MAGIC)
            writeLong(height)
            writeUTF(blockHash)
            writeInt(partBytes)
            writeInt(files.size)
            files.forEach {
                writeUTF(it.path)
                writeLong(it.size)
            }
            writeInt(parts.size)
            parts.forEach(::write)
        }
        return body.toByteArray().let { it + sha256(it) }
    }

    companion object {
        private const val MAGIC = "PocketCore Archive state 1"
        private const val HASH = 32

        fun listName(height: Long) = "state-%07d.list".format(height)
        /** The hash is in the name, so that parts of two attempts are never mixed: Core rewrites its files whenever it runs. */
        fun partName(height: Long, part: Int, hash: ByteArray) =
            "state-%07d-%05d-%s.part".format(height, part, hash.take(8).joinToString("") { "%02x".format(it) })
        fun heightOf(name: String): Long? = Regex("state-([0-9]{7})\\.list").matchEntire(name)?.groupValues?.get(1)?.toLong()

        fun decode(bytes: ByteArray): StateList = try {
            require(bytes.size > HASH && sha256(bytes.copyOf(bytes.size - HASH)).contentEquals(bytes.copyOfRange(bytes.size - HASH, bytes.size)))
            DataInputStream(bytes.inputStream(0, bytes.size - HASH)).run {
                require(readUTF() == MAGIC)
                val height = readLong()
                val hash = readUTF()
                val partBytes = readInt()
                val files = List(count(readInt())) { Entry(safe(readUTF()), readLong().also { require(it >= 0) }) }
                val parts = List(count(readInt())) { ByteArray(HASH).also(::readFully) }
                require(available() == 0 && partBytes > 0 && files.distinctBy { it.path }.size == files.size)
                StateList(height, hash, files, partBytes, parts).also {
                    require(parts.size.toLong() == (it.bytes + partBytes - 1) / partBytes)
                }
            }
        } catch (error: IllegalArgumentException) {
            throw ArchiveFormatException("The list of the saved state is damaged")
        } catch (error: IOException) {
            throw ArchiveFormatException("The list of the saved state is damaged")
        }

        private fun count(value: Int) = value.also { require(it in 0..1_000_000) }

        /** Paths come from outside. None may lead out of the folder, and only known places may be filled. */
        internal fun safe(path: String): String {
            require(path.matches(Regex("(data/chainstate|data/blocks|data/blocks/index|archive|archive/flow|parents)/[A-Za-z0-9._-]+|archiver\\.properties")))
            require(path.split('/').none { it == "." || it == ".." })
            return path
        }
    }
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/** The files of a stopped node that belong to its state, by their path in the node's folder. */
internal fun stateFiles(node: File): List<StateList.Entry> {
    fun list(folder: String, wanted: (String) -> Boolean) = File(node, folder).listFiles().orEmpty()
        .filter { it.isFile && wanted(it.name) }.sortedBy { it.name }.map { StateList.Entry("$folder/${it.name}", it.length()) }
    val table: (String) -> Boolean = { it == "CURRENT" || it.startsWith("MANIFEST-") || it.endsWith(".ldb") || it.endsWith(".log") }
    return list("data/chainstate", table) + list("data/blocks/index", table) +
        list("data/blocks") { it == "xor.dat" || (it.endsWith(".dat") && (it.startsWith("blk") || it.startsWith("rev"))) } +
        list("archive") { it == "frames.index" || it == "packs.uploaded" || it.endsWith(".pack") } +
        // What these packs need. That of all others is too much for here; its copies lie beside the packs.
        list("archive/flow") { File(node, "archive/" + it.replace("flow-", "blocks-")).isFile } +
        list("parents") { true } +
        listOf("archiver.properties").filter { File(node, it).isFile }.map { StateList.Entry(it, File(node, it).length()) }
}

/** How far a transfer is. */
data class StateProgress(val bytes: Long, val total: Long)

/** Saves the state of a node that is stopped. Can be ended at any moment and continues where it was. */
class StateWriter(private val node: File, private val store: ObjectStore, private val partBytes: Int = 256 shl 20) {
    /**
     * Brings the files to the store. The node must not run until this has returned
     * true, because its files would change. Returns false when [keepGoing] said stop.
     */
    fun save(height: Long, blockHash: String, keepGoing: () -> Boolean = { true }, progress: (StateProgress) -> Unit = {}): Boolean {
        val files = stateFiles(node)
        require(files.any { it.path == "data/chainstate/CURRENT" } && files.any { it.path == "data/blocks/index/CURRENT" }) { "there is no node here" }
        val total = files.sumOf { it.size }
        val parts = ArrayList<ByteArray>()
        Joined(node, files).use { source ->
            var at = 0L
            while (at < total) {
                val size = minOf(partBytes.toLong(), total - at).toInt()
                progress(StateProgress(at, total))
                val hash = source.hash(at, size)
                val name = StateList.partName(height, parts.size, hash)
                parts.add(hash)
                send(store, name, size.toLong()) { offset ->
                    if (!keepGoing()) throw Stopped()
                    progress(StateProgress(at + offset, total))
                    source.read(at + offset, minOf(CHUNK.toLong(), size - offset).toInt())
                }
                at += size
            }
        }
        // Last, so that a list never names a part that is not there.
        val list = StateList(height, blockHash, files, partBytes, parts).encode()
        val name = StateList.listName(height)
        if (store.uploaded(name) > 0) store.discard(name)
        send(store, name, list.size.toLong()) { list.copyOfRange(it.toInt(), list.size) }
        progress(StateProgress(total, total))
        return true
    }

    /** As [save], but answers false when it was told to stop. */
    fun trySave(height: Long, blockHash: String, keepGoing: () -> Boolean, progress: (StateProgress) -> Unit = {}): Boolean = try {
        save(height, blockHash, keepGoing, progress)
    } catch (_: Stopped) {
        false
    }

    private class Stopped : RuntimeException(null, null, false, false)

    private companion object {
        const val CHUNK = 16 shl 20
    }
}

/** Several files as one long one. */
private class Joined(private val root: File, private val files: List<StateList.Entry>) : AutoCloseable {
    private var open: RandomAccessFile? = null
    private var index = -1

    fun read(from: Long, size: Int): ByteArray {
        val out = ByteArray(size)
        var start = 0L
        for ((i, entry) in files.withIndex()) {
            val end = start + entry.size
            if (end > from && start < from + size) {
                if (index != i) {
                    close()
                    open = RandomAccessFile(File(root, entry.path), "r")
                    index = i
                }
                val first = maxOf(start, from)
                open!!.seek(first - start)
                open!!.readFully(out, (first - from).toInt(), (minOf(end, from + size) - first).toInt())
            }
            start = end
        }
        return out
    }

    fun hash(from: Long, size: Int): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        var at = 0
        while (at < size) {
            val piece = read(from + at, minOf(4 shl 20, size - at))
            digest.update(piece)
            at += piece.size
        }
        return digest.digest()
    }

    override fun close() {
        open?.close()
        open = null
        index = -1
    }
}

/** Reads a saved state from the place, and never more than it has checked. */
class StateReader(private val store: ManagedStore) {
    /** Heights of the states that are complete, newest first. */
    fun heights(): List<Long> {
        val there = store.objects()
        return there.keys.mapNotNull(StateList::heightOf).sortedDescending().filter { height ->
            runCatching { list(height, there) }.getOrNull()?.let { list ->
                list.parts.indices.all { there[StateList.partName(height, it, list.parts[it])] == partSize(list, it) }
            } == true
        }
    }

    fun list(height: Long): StateList = list(height, store.objects())

    private fun list(height: Long, there: Map<String, Long>): StateList {
        val name = StateList.listName(height)
        val size = there[name] ?: throw PlaceException(PlaceProblem.INCOMPLETE, "$name is not there")
        if (size > 64 shl 20) throw ArchiveFormatException("The list of the saved state is damaged")
        return StateList.decode(store.read(name, 0, size.toInt())).also {
            if (it.height != height) throw ArchiveFormatException("The list of the saved state is of another height")
        }
    }

    private fun partSize(list: StateList, part: Int) = minOf(list.partBytes.toLong(), list.bytes - part.toLong() * list.partBytes)

    /** Compares everything in the store with the list. Needs none of the files it was made from. */
    fun verify(list: StateList, keepGoing: () -> Boolean = { true }, progress: (StateProgress) -> Unit = {}): Boolean =
        list.parts.indices.all { fetch(list, it, keepGoing, progress) { _, _ -> } }

    /**
     * Writes the files into [folder], which belongs to this transfer alone. Parts
     * that an earlier attempt finished are not fetched again. Returns false when
     * [keepGoing] said stop.
     */
    fun restore(list: StateList, folder: File, keepGoing: () -> Boolean = { true }, progress: (StateProgress) -> Unit = {}): Boolean {
        require(folder.isDirectory || folder.mkdirs()) { "cannot create $folder" }
        val mark = File(folder, "parts.done")
        val id = sha256(list.encode()).joinToString("") { "%02x".format(it) }
        val done = if (mark.isFile) mark.readText().trim().split(' ').takeIf { it.size == 2 && it[0] == id }?.get(1)?.toInt() else null
        if (done == null) folder.listFiles().orEmpty().forEach { it.deleteRecursively() }
        list.files.forEach {
            val file = File(folder, it.path)
            require(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            if (!file.exists()) file.createNewFile()
        }
        for (part in (done ?: 0) until list.parts.size) {
            if (!fetch(list, part, keepGoing, progress) { at, bytes -> write(list, folder, at, bytes) }) return false
            sync(list, folder, part)
            FileOutputStream(mark).use {
                it.write("$id ${part + 1}".toByteArray())
                it.fd.sync()
            }
        }
        list.files.forEach { if (File(folder, it.path).length() != it.size) throw IOException("${it.path} has the wrong size") }
        mark.delete()
        return true
    }

    private fun fetch(list: StateList, part: Int, keepGoing: () -> Boolean, progress: (StateProgress) -> Unit, take: (Long, ByteArray) -> Unit): Boolean {
        val name = StateList.partName(list.height, part, list.parts[part])
        val start = part.toLong() * list.partBytes
        val size = partSize(list, part)
        val digest = MessageDigest.getInstance("SHA-256")
        var at = 0L
        while (at < size) {
            if (!keepGoing()) return false
            progress(StateProgress(start + at, list.bytes))
            val bytes = store.read(name, at, minOf(CHUNK.toLong(), size - at).toInt())
            digest.update(bytes)
            take(start + at, bytes)
            at += bytes.size
        }
        if (!digest.digest().contentEquals(list.parts[part])) {
            throw PlaceException(PlaceProblem.DAMAGED, "$name is not what was saved")
        }
        return true
    }

    private fun each(list: StateList, from: Long, size: Long, visit: (StateList.Entry, Long, Long, Long) -> Unit) {
        var start = 0L
        for (entry in list.files) {
            val end = start + entry.size
            if (end > from && start < from + size) {
                val first = maxOf(start, from)
                visit(entry, first - start, first - from, minOf(end, from + size) - first)
            }
            start = end
        }
    }

    private fun write(list: StateList, folder: File, at: Long, bytes: ByteArray) = each(list, at, bytes.size.toLong()) { entry, inFile, inBytes, length ->
        RandomAccessFile(File(folder, entry.path), "rw").use {
            it.seek(inFile)
            it.write(bytes, inBytes.toInt(), length.toInt())
        }
    }

    private fun sync(list: StateList, folder: File, part: Int) = each(list, part.toLong() * list.partBytes, partSize(list, part)) { entry, _, _, _ ->
        RandomAccessFile(File(folder, entry.path), "rw").use { it.fd.sync() }
    }

    private companion object {
        const val CHUNK = 8 shl 20
    }
}
