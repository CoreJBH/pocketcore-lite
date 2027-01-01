package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

/** A sealed pack: its place in the sequence, its name in a store and its finished size. */
data class PackInfo(val number: Int, val name: String, val bytes: Long)

/** Sends an object from where it stopped last time. [piece] gives the bytes that start at an offset. */
internal fun send(store: ObjectStore, name: String, total: Long, piece: (Long) -> ByteArray) {
    var offset = store.uploaded(name)
    if (offset > total) {
        store.discard(name)
        offset = store.uploaded(name)
    }
    while (offset < total) {
        store.upload(name, offset, piece(offset), total)
        val next = store.uploaded(name)
        if (next <= offset) throw IOException("the store took no data for $name")
        offset = next
    }
    if (offset != total) throw PlaceException(PlaceProblem.DAMAGED, "$name has the wrong size in the store")
}

/**
 * The full history, most of it somewhere else.
 *
 * Frames are appended to a pack file on the phone. A full pack is sealed,
 * uploaded to the [ObjectStore], read back once, and only then deleted here. What
 * stays is the catalog: 84 bytes for each frame, among them its hash. Packs are
 * never rewritten, so adding blocks never touches what was uploaded before.
 *
 * Old data is read in checked pieces. The hash in the catalog covers a list of
 * hashes of [LEAF]-sized pieces, which stands behind the frame in the pack, so
 * one transaction can be fetched and verified without fetching its whole frame.
 */
class CloudArchive(
    private val directory: File,
    private val store: ObjectStore,
    private val packBytes: Int = 64 shl 20
) {
    private class Entry(
        val firstHeight: Long,
        val blocks: Int,
        val pack: Int,
        val offset: Long,
        val size: Int,
        val shortBase: Long,
        val longBase: Long,
        val newShort: Int,
        val newLong: Int,
        val rawBytes: Long,
        val hash: ByteArray
    )

    private val catalogFile = File(directory, "frames.catalog")
    private val entries = ArrayList<Entry>()
    private val uploadedFile = File(directory, "packs.uploaded")
    @Volatile
    private var uploadedPacks = 0
    private val cache = object : LinkedHashMap<Int, Frame>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Frame>?) = size > CACHED_FRAMES
    }

    /** Bytes fetched from the store since this object was made. */
    var fetchedBytes = 0L
        private set
    var fetches = 0L
        private set

    val firstHeight: Long get() = entries.firstOrNull()?.firstHeight ?: 0
    val nextHeight: Long get() = entries.lastOrNull()?.let { it.firstHeight + it.blocks } ?: 0
    val frameCount: Int get() = entries.size
    var shortItems = 0L
        private set
    var longItems = 0L
        private set

    /** Size of everything archived, wherever it is. */
    val archivedBytes: Long get() = entries.sumOf { it.size.toLong() + leaves(it.size) * HASH }
    val originalBytes: Long get() = entries.sumOf { it.rawBytes }

    /** What the archive occupies on the phone: the catalog, the packs not yet uploaded and the copies kept of others. */
    val localBytes: Long
        @Synchronized get() = catalogFile.length() + packs().sumOf { it.length() + nearFile(number(it)).length() }

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        if (uploadedFile.isFile) uploadedPacks = uploadedFile.readText().trim().toInt()
        if (catalogFile.isFile) {
            val bytes = ByteBuffer.wrap(catalogFile.readBytes())
            // A record that was cut off by a crash belongs to a frame that was never acknowledged.
            while (bytes.remaining() >= RECORD) {
                val entry = Entry(
                    bytes.int.toLong(), bytes.int, bytes.int, bytes.int.toLong() and 0xffffffffL, bytes.int,
                    bytes.long, bytes.long, bytes.int, bytes.int, bytes.long, ByteArray(HASH).also { bytes.get(it) }
                )
                entries.add(entry)
            }
            if (bytes.hasRemaining()) RandomAccessFile(catalogFile, "rw").use { it.setLength(entries.size.toLong() * RECORD) }
        }
        entries.lastOrNull()?.let { last ->
            shortItems = last.shortBase + last.newShort
            longItems = last.longBase + last.newLong
            val file = packFile(last.pack)
            if (file.isFile) {
                val end = last.offset + last.size + leaves(last.size) * HASH
                RandomAccessFile(file, "rw").use { if (it.length() > end) it.setLength(end) }
            }
        }
    }

    private fun packName(pack: Int) = "blocks-%06d.pack".format(pack)
    private fun packFile(pack: Int) = File(directory, packName(pack))
    private fun packs() = directory.listFiles { file -> file.name.endsWith(".pack") }?.sortedBy { it.name }.orEmpty()

    // --------------------------------------------------------------- appending

    /** Adds a frame that [LeanFrame.encode] made with this archive's item counts. Durable on return. */
    @Synchronized
    fun append(frame: ByteArray, firstHeight: Long, blocks: Int, rawBytes: Long, near: ByteArray? = null) {
        require(entries.isEmpty() || firstHeight == nextHeight) { "expected height $nextHeight, got $firstHeight" }
        val last = entries.lastOrNull()
        var pack = last?.pack ?: 0
        // A pack that was uploaded is finished, even if it was sealed before it was full.
        if (last != null && (last.offset + last.size >= packBytes || pack < uploadedPacks)) pack++
        val file = packFile(pack)
        val offset = if (last != null && last.pack == pack) file.length() else 0
        val list = leafHashes(frame)
        FileOutputStream(file, offset > 0).use {
            it.write(frame)
            it.write(list)
            it.fd.sync()
        }
        // A record left by a crash is followed by the right one for the same height.
        if (near != null && (offset == 0L || nearFile(pack).isFile)) FileOutputStream(nearFile(pack), offset > 0).use {
            it.write(ByteBuffer.allocate(8).putInt(firstHeight.toInt()).putInt(near.size).array())
            it.write(near)
            it.fd.sync()
        } else nearFile(pack).delete()
        val parts = LeanFrame.parts(frame)
        val entry = Entry(
            firstHeight, blocks, pack, offset, frame.size, shortItems, longItems,
            parts.shortItems, parts.longItems, rawBytes, sha256(list)
        )
        val record = ByteBuffer.allocate(RECORD)
            .putInt(firstHeight.toInt()).putInt(blocks).putInt(pack).putInt(offset.toInt()).putInt(frame.size)
            .putLong(shortItems).putLong(longItems).putInt(entry.newShort).putInt(entry.newLong).putLong(rawBytes).put(entry.hash)
        FileOutputStream(catalogFile, true).use {
            it.write(record.array())
            it.fd.sync()
        }
        entries.add(entry)
        shortItems += parts.shortItems
        longItems += parts.longItems
    }

    /** How many packs, counted from the first, exist only in the store. */
    val uploadedPackCount: Int @Synchronized get() = uploadedPacks

    /** Size of the packs that are only on the phone so far. */
    val waitingBytes: Long @Synchronized get() = packs().filter { number(it) >= uploadedPacks }.sumOf { it.length() + nearFile(number(it)).length() }

    /** Size of the packs that are in the store and are kept here as well. */
    val copyBytes: Long @Synchronized get() = copies().sumOf { it.length() + nearFile(number(it)).length() }

    /** Beside a pack: what its frames need from older ones. Exists only for packs that stay as copies. */
    private fun nearFile(pack: Int) = File(directory, "blocks-%06d.near".format(pack))

    private fun number(file: File) = file.name.removePrefix("blocks-").removeSuffix(".pack").toInt()
    private fun copies() = packs().filter { number(it) < uploadedPacks }

    /** The newest block in a pack. */
    private fun topOf(pack: Int) = entries.last { it.pack == pack }.let { it.firstHeight + it.blocks - 1 }

    /** Deletes copies that hold nothing from [height] on. The store has given each of them back unchanged. */
    @Synchronized
    fun dropCopiesBelow(height: Long) = copies().forEach { if (topOf(number(it)) < height) drop(it) }

    private fun drop(copy: File): Boolean {
        nearFile(number(copy)).delete()
        return copy.delete()
    }

    /** Deletes the copy with the oldest blocks; false when there is none. */
    @Synchronized
    fun dropOldestCopy(): Boolean = copies().firstOrNull()?.let(::drop) ?: false

    /** The first height from which every archived transaction can be read with [nearTransaction]. */
    val readableFrom: Long
        @Synchronized get() {
            val here = packs().map(::number).filter { nearFile(it).isFile }.toSet()
            return entries.lastOrNull { it.pack !in here }?.let { it.firstHeight + it.blocks } ?: firstHeight
        }

    /** Name and size of a sealed pack. */
    @Synchronized
    fun pack(number: Int): PackInfo {
        val last = entries.last { it.pack == number }
        return PackInfo(number, packName(number), last.offset + last.size + leaves(last.size) * HASH)
    }

    /** Names and sizes of the packs that exist only in the store. */
    @Synchronized
    fun uploadedPacks(): List<PackInfo> {
        val sizes = LongArray(uploadedPacks)
        for (entry in entries) if (entry.pack < uploadedPacks) sizes[entry.pack] = entry.offset + entry.size + leaves(entry.size) * HASH
        return sizes.mapIndexed { number, size -> PackInfo(number, packName(number), size) }
    }

    /** Reads a whole pack from [source] and compares it with the hashes kept here. */
    fun verifyPack(number: Int, source: ObjectStore) {
        val frames = synchronized(this) { entries.filter { it.pack == number } }
        val name = packName(number)
        for (entry in frames) {
            val bytes = source.read(name, entry.offset, entry.size + leaves(entry.size) * HASH)
            val list = bytes.copyOfRange(minOf(entry.size, bytes.size), bytes.size)
            val good = sha256(list).contentEquals(entry.hash) && leafHashes(bytes.copyOf(entry.size)).contentEquals(list)
            if (!good) throw PlaceException(PlaceProblem.DAMAGED, "$name does not match the hashes on this phone")
        }
    }

    /**
     * Uploads sealed packs, continuing where an earlier attempt stopped, and
     * removes each from the phone once the store has given it back unchanged.
     * With [all], the pack still being filled is sealed and uploaded as well.
     * Whatever goes wrong, a pack that is not safely in the store stays here.
     * Packs with blocks from [keepFrom] on stay here as copies.
     */
    fun upload(all: Boolean = false, chunk: Int = 8 shl 20, keepFrom: Long = Long.MAX_VALUE): Int = synchronized(uploading) {
        val open = synchronized(this) { entries.lastOrNull()?.takeIf { !all && it.offset + it.size < packBytes }?.pack ?: Int.MAX_VALUE }
        var done = 0
        while (uploadedPacks < open) {
            val file = packFile(uploadedPacks)
            if (!file.isFile) break
            val name = packName(uploadedPacks)
            // With [all] the last pack is not sealed, so nothing may be added to it meanwhile.
            val sent = if (all) synchronized(this) { deliver(file, name, chunk, keepFrom) } else deliver(file, name, chunk, keepFrom)
            if (!sent) break
            done++
        }
        return done
    }

    /** Sends one pack and reads it back. New frames can be added meanwhile, because a sealed pack does not change any more. */
    private fun deliver(file: File, name: String, chunk: Int, keepFrom: Long): Boolean {
        val total = file.length()
        RandomAccessFile(file, "r").use { source ->
            fun piece(offset: Long): ByteArray {
                source.seek(offset)
                return ByteArray(minOf(chunk.toLong(), total - offset).toInt()).also(source::readFully)
            }
            send(store, name, total, ::piece)
            var checked = 0L
            while (checked < total) {
                val here = piece(checked)
                if (!store.read(name, checked, here.size).contentEquals(here)) {
                    // Without this the next attempt would find a finished file and fail the same way again.
                    store.discard(name)
                    throw PlaceException(PlaceProblem.DAMAGED, "$name came back different from the store; it stays on the phone")
                }
                checked += here.size
            }
        }
        synchronized(this) {
            val temporary = File(directory, "packs.uploaded.tmp")
            FileOutputStream(temporary).use {
                it.write((uploadedPacks + 1).toString().toByteArray())
                it.fd.sync()
            }
            check(temporary.renameTo(uploadedFile)) { "cannot record the upload" }
            uploadedPacks++
            if (topOf(uploadedPacks - 1) < keepFrom) drop(file)
        }
        return true
    }

    private val uploading = Any()

    /** Runs [block] while nothing is uploaded or added. Waits for a pack that is on its way. */
    fun <T> still(block: () -> T): T = synchronized(uploading) { synchronized(this) { block() } }

    /** The first height that is not in the store yet, or is only in a pack that has not been read back. */
    val storedHeight: Long
        @Synchronized get() = entries.getOrNull(last { it.pack < uploadedPacks })?.takeIf { it.pack < uploadedPacks }?.let { it.firstHeight + it.blocks } ?: firstHeight

    /** Size of everything that is in the store. */
    val storedBytes: Long
        @Synchronized get() = entries.sumOf { if (it.pack < uploadedPacks) it.size.toLong() + leaves(it.size) * HASH else 0L }

    // ----------------------------------------------------------------- reading

    private inner class Frame(index: Int) : FrameSource {
        private val entry = entries[index]
        override val size = entry.size
        private val pieces = HashMap<Int, ByteArray>()
        private val hashes: ByteArray by lazy {
            val list = fetch(entry.size.toLong(), leaves(entry.size) * HASH)
            if (!sha256(list).contentEquals(entry.hash)) throw ArchiveFormatException(DAMAGED)
            list
        }

        /** The newest record for this frame, or null when there is none. */
        val near: NearData? by lazy {
            val file = nearFile(entry.pack)
            if (!file.isFile) null else RandomAccessFile(file, "r").use {
                var at = 0L
                var found: NearData? = null
                while (at + 8 <= it.length()) {
                    it.seek(at)
                    val height = it.readInt()
                    val size = it.readInt()
                    at += 8L + size
                    if (size < 0 || at > it.length()) break
                    if (height.toLong() == entry.firstHeight) found = NearData.decode(ByteArray(size).also(it::readFully))
                }
                found
            }
        }

        private fun fetch(offset: Long, length: Int): ByteArray {
            val local = packFile(entry.pack)
            if (local.isFile) return RandomAccessFile(local, "r").use {
                it.seek(entry.offset + offset)
                ByteArray(length).also(it::readFully)
            }
            fetches++
            fetchedBytes += length
            return store.read(packName(entry.pack), entry.offset + offset, length).also {
                if (it.size != length) throw ArchiveFormatException(DAMAGED)
            }
        }

        override fun read(offset: Int, length: Int): ByteArray {
            require(offset >= 0 && length >= 0 && offset + length <= size) { "read outside the frame" }
            if (length == 0) return ByteArray(0)
            val first = offset / LEAF
            val last = (offset + length - 1) / LEAF
            var from = first
            while (from <= last) {
                if (pieces.containsKey(from)) {
                    from++
                    continue
                }
                // Neighbouring pieces come in one request.
                var to = from
                while (to < last && !pieces.containsKey(to + 1)) to++
                val start = from * LEAF
                val bytes = fetch(start.toLong(), minOf((to + 1) * LEAF, size) - start)
                for (piece in from..to) {
                    val part = bytes.copyOfRange((piece - from) * LEAF, minOf((piece - from + 1) * LEAF, bytes.size))
                    if (!sha256(part).contentEquals(hashes.copyOfRange(piece * HASH, (piece + 1) * HASH))) {
                        throw ArchiveFormatException(DAMAGED)
                    }
                    pieces[piece] = part
                }
                from = to + 1
            }
            val out = ByteArray(length)
            for (piece in first..last) {
                val start = piece * LEAF
                val a = maxOf(offset, start)
                val b = minOf(offset + length, start + LEAF)
                System.arraycopy(pieces[piece]!!, a - start, out, a - offset, b - a)
            }
            return out
        }
    }

    private fun frame(index: Int): Frame = cache.getOrPut(index) { Frame(index) }

    private fun frameOf(height: Long): Int {
        require(entries.isNotEmpty() && height in firstHeight until nextHeight) { "height $height is not archived" }
        return last { it.firstHeight <= height }
    }

    private inline fun last(matches: (Entry) -> Boolean): Int {
        var low = 0
        var high = entries.size - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (matches(entries[middle])) low = middle else high = middle - 1
        }
        return low
    }

    /** The item with a chain-wide number; reads one piece of the frame that introduced it. */
    @Synchronized
    fun item(number: Long, size: Int): ByteArray {
        val index = last { (if (size == 20) it.shortBase else it.longBase) <= number }
        return LeanFrame.item(frame(index), number, size)
    }

    /** Items for decoding a frame: from beside it when they are there, or from wherever they were stored first. */
    private fun items(index: Int): (Long, Int) -> ByteArray =
        { number, size -> frame(index).near?.knownItem(number, size) ?: item(number, size) }

    /**
     * A transaction of the recent history as it was sent, except for embedded
     * data that was left out, without using the store. Null when this phone has no
     * copy of it, or only one from before copies were wanted.
     */
    @Synchronized
    fun nearTransaction(height: Long, txIndex: Int): Transaction? {
        val index = frameOf(height)
        if (!packFile(entries[index].pack).isFile) return null
        return transaction(height, txIndex).restore(frame(index).near ?: return null)
    }

    /** The coins such a transaction spent. */
    @Synchronized
    fun nearSpentCoins(height: Long, txIndex: Int): List<TxOutput?>? {
        val near = frame(frameOf(height)).near ?: return null
        return transaction(height, txIndex).inputs.map { input -> input.parent?.let { near.output(it, input.vout) } }
    }

    @Synchronized
    fun block(height: Long): StoredBlock {
        val index = frameOf(height)
        return LeanFrame.decode(frame(index), { h, _ -> h == height }, items(index))[(height - entries[index].firstHeight).toInt()]
    }

    /** All blocks of one frame, for reading the archive from end to end. */
    @Synchronized
    fun frameBlocks(index: Int): List<StoredBlock> = LeanFrame.decode(frame(index), null, items(index))

    /** One old transaction, without reading the hashes and signatures of its neighbours. */
    @Synchronized
    fun transaction(height: Long, txIndex: Int): StoredTransaction {
        val index = frameOf(height)
        val blocks = LeanFrame.decode(frame(index), { h, i -> h == height && i == txIndex }, items(index))
        return blocks[(height - entries[index].firstHeight).toInt()].transactions.getOrNull(txIndex)
            ?: throw IllegalArgumentException("block $height has no transaction $txIndex")
    }

    /** The coins a stored transaction spent: the amounts and addresses it was funded from. */
    fun spentCoins(transaction: StoredTransaction): List<TxOutput?> = transaction.inputs.map { input ->
        input.parent?.let { transaction(it.height, it.txIndex).outputs[input.vout] }
    }

    companion object {
        /** Size of the separately verified pieces of a frame. */
        const val LEAF = 32 shl 10
        private const val HASH = 32
        private const val RECORD = 7 * 4 + 3 * 8 + HASH
        private const val CACHED_FRAMES = 16
        private const val DAMAGED = "the stored data does not match the hash this phone kept"

        private fun leaves(size: Int) = (size + LEAF - 1) / LEAF

        private fun leafHashes(frame: ByteArray): ByteArray {
            val out = ByteArray(leaves(frame.size) * HASH)
            for (piece in 0 until leaves(frame.size)) {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(frame, piece * LEAF, minOf(LEAF, frame.size - piece * LEAF))
                digest.digest(out, piece * HASH, HASH)
            }
            return out
        }
    }
}
