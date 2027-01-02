package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.random.Random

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
 * Every frame is cut in two. What happened (when, how much, from which transaction to
 * which) is the flow. It is small and stays on the phone, in one file for each pack. All
 * the rest (signatures, addresses, pictures) is appended to a pack. A full pack is sealed,
 * uploaded to the [ObjectStore], read back once, and only then deleted here. Beside the
 * flow the catalog stays: 124 bytes for each frame, among them the hashes of both parts.
 * Packs are never rewritten, so adding blocks never touches what was uploaded before.
 *
 * Neither part is of use without the other. So while the place has plenty of room, a
 * copy of the flow lies there as well, in files of its own that can be deleted again.
 *
 * Old data is read in checked pieces. The hash in the catalog covers a list of
 * hashes of [LEAF]-sized pieces, which stands behind the frame in the pack, so
 * one transaction can be fetched and verified without fetching its whole frame.
 *
 * A store far away costs a trip for every request, whatever its size. So a read
 * first finds out everything it needs and then asks for it together: the
 * structure of the frame, then the rest of it and what older frames contribute.
 */
class CloudArchive(
    private val directory: File,
    private val store: ObjectStore,
    private val packBytes: Int = 64 shl 20,
    /** Throws when this phone may not add to the store, because another one does now. Asked before every file. */
    private val mayAdd: () -> Unit = {}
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
        val hash: ByteArray,
        /** Where the first part of the frame is in the flow file of the pack. Frames from before there was one have all in the pack. */
        val flowOffset: Long,
        val flowSize: Int,
        val flowHash: ByteArray
    )

    private val catalogFile = File(directory, "frames.index")
    private val layout = FrameLayout(File(directory, "frames.layout"))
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
    val archivedBytes: Long get() = entries.sumOf { it.size.toLong() + leaves(it.size) * HASH + it.flowSize }

    /** Size of the flow files on this phone. */
    @Volatile
    var flowBytes = 0L
        private set

    /** Packs whose flow is not on this phone, as after it took over the archive of another one. */
    private val flowAway = java.util.TreeSet<Int>()

    /** How many blocks cannot be read before their flow is here again. */
    val blocksWithoutFlow: Long
        @Synchronized get() = if (flowAway.isEmpty()) 0 else entries.sumOf { if (it.flowSize > 0 && it.pack in flowAway) it.blocks.toLong() else 0L }
    val originalBytes: Long get() = entries.sumOf { it.rawBytes }

    /** What the archive occupies on the phone: the catalog, the packs not yet uploaded and the copies kept of others. */
    val localBytes: Long
        @Synchronized get() = catalogFile.length() + layout.bytes + flowBytes + packs().sumOf { it.length() + nearFile(number(it)).length() }

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        if (uploadedFile.isFile) uploadedPacks = uploadedFile.readText().trim().toInt()
        convertCatalog()
        if (catalogFile.isFile) {
            val bytes = ByteBuffer.wrap(catalogFile.readBytes())
            // A record that was cut off by a crash belongs to a frame that was never acknowledged.
            while (bytes.remaining() >= RECORD) {
                val entry = Entry(
                    bytes.int.toLong(), bytes.int, bytes.int, bytes.int.toLong() and 0xffffffffL, bytes.int,
                    bytes.long, bytes.long, bytes.int, bytes.int, bytes.long, ByteArray(HASH).also { bytes.get(it) },
                    bytes.int.toLong() and 0xffffffffL, bytes.int, ByteArray(HASH).also { bytes.get(it) }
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
            val flow = flowFile(last.pack)
            if (flow.isFile) RandomAccessFile(flow, "rw").use { if (it.length() > flowEnd(last)) it.setLength(flowEnd(last)) }
        }
        val here = HashMap<String, Long>()
        flowDirectory.listFiles()?.forEach { here[it.name] = it.length() }
        flowBytes = here.values.sum()
        entries.forEachIndexed { index, entry ->
            val isLast = entries.getOrNull(index + 1)?.pack != entry.pack
            if (isLast && flowEnd(entry) > (here[flowName(entry.pack)] ?: 0)) flowAway.add(entry.pack)
        }
    }

    /** Archives that were begun before 0.3.2 have a catalog without a flow. */
    private fun convertCatalog() {
        val old = File(directory, "frames.catalog")
        if (catalogFile.isFile || !old.isFile) return
        val bytes = old.readBytes()
        val out = ByteBuffer.allocate(bytes.size / OLD_RECORD * RECORD)
        for (at in 0 until bytes.size / OLD_RECORD) {
            out.position(at * RECORD)
            out.put(bytes, at * OLD_RECORD, OLD_RECORD)
        }
        val temporary = File(directory, "frames.index.tmp")
        FileOutputStream(temporary).use {
            it.write(out.array())
            it.fd.sync()
        }
        check(temporary.renameTo(catalogFile)) { "cannot convert the catalog" }
        // The list in the place has records of the old size. It is written anew.
        File(directory, "packs.listed").delete()
        old.delete()
    }

    private val flowDirectory: File get() = File(directory, "flow")
    private fun flowName(pack: Int) = "flow-%06d.pack".format(pack)
    private fun flowFile(pack: Int) = File(flowDirectory, flowName(pack))
    private fun flowEnd(entry: Entry): Long = entry.flowOffset + entry.flowSize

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
        val offset = if (last != null && last.pack == pack) end(last) else 0
        // Otherwise the frame would not be where the catalog says it is.
        if (offset > 0 && file.length() != offset) throw IOException("${file.name} is not as long as the catalog says")
        val parts = LeanFrame.parts(frame)
        val marks = LeanFrame.marks(FrameSource.of(frame))
        val flow = frame.copyOf(marks.structureEnd)
        val rest = frame.copyOfRange(marks.structureEnd, frame.size)
        val flowFile = flowFile(pack)
        val flowOffset = if (last != null && last.pack == pack) flowEnd(last) else 0
        if (flowOffset > 0 && flowFile.length() != flowOffset) throw IOException("${flowFile.name} is not as long as the catalog says")
        if (!flowDirectory.isDirectory && !flowDirectory.mkdirs()) throw IOException("cannot create $flowDirectory")
        FileOutputStream(flowFile, flowOffset > 0).use {
            it.write(flow)
            it.fd.sync()
        }
        val list = leafHashes(rest)
        FileOutputStream(file, offset > 0).use {
            it.write(rest)
            it.write(list)
            it.fd.sync()
        }
        // A record left by a crash is followed by the right one for the same height.
        if (near != null && (offset == 0L || nearFile(pack).isFile)) FileOutputStream(nearFile(pack), offset > 0).use {
            it.write(ByteBuffer.allocate(8).putInt(firstHeight.toInt()).putInt(near.size).array())
            it.write(near)
            it.fd.sync()
        } else nearFile(pack).delete()
        val entry = Entry(
            firstHeight, blocks, pack, offset, rest.size, shortItems, longItems,
            parts.shortItems, parts.longItems, rawBytes, sha256(list), flowOffset, flow.size, sha256(flow)
        )
        val record = ByteBuffer.allocate(RECORD)
            .putInt(firstHeight.toInt()).putInt(blocks).putInt(pack).putInt(offset.toInt()).putInt(rest.size)
            .putLong(shortItems).putLong(longItems).putInt(entry.newShort).putInt(entry.newLong).putLong(rawBytes).put(entry.hash)
            .putInt(flowOffset.toInt()).putInt(flow.size).put(entry.flowHash)
        layout.put(entries.size, marks, entry.hash, durable = true)
        FileOutputStream(catalogFile, true).use {
            it.write(record.array())
            it.fd.sync()
        }
        entries.add(entry)
        flowBytes += flow.size
        shortItems += parts.shortItems
        longItems += parts.longItems
    }

    /** How many packs, counted from the first, exist only in the store. */
    val uploadedPackCount: Int @Synchronized get() = uploadedPacks

    /** Size of the packs that are only on the phone so far. */
    val waitingBytes: Long @Synchronized get() = packs().filter { number(it) >= uploadedPacks }.sumOf { it.length() + nearFile(number(it)).length() }

    /** True when a pack that is full is still on its way. The one being filled does not count. */
    val fullPackWaits: Boolean @Synchronized get() = isFinished(uploadedPacks)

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

    /** Where what belongs to a frame ends in its pack. */
    private fun end(entry: Entry): Long = entry.offset + entry.size + leaves(entry.size) * HASH

    /** The frames the catalog knows in a pack. They are next to each other, so only these are looked at. */
    private fun framesOf(pack: Int): List<Entry> {
        val first = entries.binarySearch { if (it.pack < pack) -1 else 1 }.inv()
        return ArrayList<Entry>().apply { for (index in first until entries.size) if (entries[index].pack == pack) add(entries[index]) else break }
    }

    /** Reads a whole pack from [source] and compares it with the hashes kept here. */
    fun verifyPack(number: Int, source: ObjectStore) {
        val name = packName(number)
        compare(synchronized(this) { framesOf(number) }, name, 8 shl 20, "on this phone") { offset, length -> source.read(name, offset, length) }
    }

    /**
     * Goes through every frame the catalog has for a pack, and with them through every
     * block, and looks whether [read] gives it. What the file holds does not matter
     * here, only what the catalog promises: a file that ends too early does not pass.
     * [whole] learns every byte of the file.
     */
    private fun compare(frames: List<Entry>, name: String, chunk: Int, whose: String, whole: MessageDigest? = null, read: (offset: Long, length: Int) -> ByteArray) {
        fun wrong(): Nothing = throw PlaceException(PlaceProblem.DAMAGED, "$name does not match the hashes $whose")
        var next = 0
        while (next < frames.size) {
            val from = frames[next].offset
            if (from != (if (next == 0) 0L else end(frames[next - 1]))) wrong()
            var last = next
            while (last + 1 < frames.size && end(frames[last + 1]) - from <= chunk) last++
            val bytes = read(from, (end(frames[last]) - from).toInt())
            if (bytes.size.toLong() != end(frames[last]) - from) wrong()
            whole?.update(bytes)
            for (entry in frames.subList(next, last + 1)) {
                val at = (entry.offset - from).toInt()
                val list = bytes.copyOfRange(at + entry.size, (end(entry) - from).toInt())
                if (!sha256(list).contentEquals(entry.hash) || !leafHashes(bytes.copyOfRange(at, at + entry.size)).contentEquals(list)) wrong()
            }
            next = last + 1
        }
    }

    /** Blocks that left the phone and are not in the place. [all] when none of them is there, as after the folder was deleted. */
    data class Gaps(val blocks: Long, val firstHeight: Long, val all: Boolean)

    /**
     * Looks for blocks that count as uploaded and are not among the files in the place,
     * whose names and sizes are in [sizes]. Versions 0.3.0 and 0.3.1 could end a file too
     * early, and the owner can delete one. Null when nothing is missing.
     */
    @Synchronized
    fun gaps(sizes: Map<String, Long>): Gaps? {
        val sent = entries.filter { it.pack < uploadedPacks }
        val missing = sent.filter { end(it) > (sizes[packName(it.pack)] ?: 0) }
        return if (missing.isEmpty()) null else Gaps(missing.sumOf { it.blocks.toLong() }, missing.first().firstHeight, missing.size == sent.size)
    }

    /**
     * Uploads sealed packs, continuing where an earlier attempt stopped, and
     * removes each from the phone once the store has given it back unchanged.
     * With [all], the pack still being filled is sealed and uploaded as well.
     * Whatever goes wrong, a pack that is not safely in the store stays here.
     * Packs with blocks from [keepFrom] on stay here as copies.
     */
    fun upload(all: Boolean = false, chunk: Int = 8 shl 20, keepFrom: Long = Long.MAX_VALUE): Int = synchronized(uploading) {
        var done = 0
        while (true) {
            val pack = uploadedPacks
            // Asked for every pack anew. While one is sent the next one is begun, and that one is not finished.
            val finished = synchronized(this) { isFinished(pack) }
            if (!finished && !all) break
            if (synchronized(this) { framesOf(pack) }.isEmpty()) break
            mayAdd()
            // Nothing may be added to a pack that is sent before it is full.
            if (finished) deliver(pack, chunk, keepFrom) else synchronized(this) { deliver(pack, chunk, keepFrom) }
            done++
            if (!finished) break
        }
        uploadList(all)
        return done
    }

    // ------------------------------------------------------------ the list of packs

    private val listedFile = File(directory, "packs.listed")

    /**
     * Puts a copy of the catalog into the store, a part at a time. The packs alone
     * do not say where a block is, so without this a lost phone would take the
     * archive with it. Each part covers the packs since the last one and is, like
     * them, written once and read back.
     */
    private fun uploadList(all: Boolean) {
        val first = if (listedFile.isFile) listedFile.readText().trim().toInt() else 0
        val end = uploadedPacks
        if (end - first < (if (all) 1 else LISTED_PACKS)) return
        mayAdd()
        val bytes = synchronized(this) { ArchiveList.encode(first, end, entries.indices.filter { entries[it].pack in first until end }.map(::record)) }
        val name = ArchiveList.name(first)
        // Another list under this name, for instance from before its records grew.
        if (store.uploaded(name) !in listOf(0L, bytes.size.toLong())) store.discard(name)
        for (attempt in 0..1) {
            send(store, name, bytes.size.toLong()) { bytes.copyOfRange(it.toInt(), bytes.size) }
            if (store.read(name, 0, bytes.size).contentEquals(bytes)) break
            // For instance one of another phone, or of this archive before it was moved.
            store.discard(name)
            if (attempt == 1) throw PlaceException(PlaceProblem.DAMAGED, "$name came back different from the store")
        }
        keepListed(end)
    }

    private fun keepListed(packs: Int) {
        val temporary = File(directory, "packs.listed.tmp")
        FileOutputStream(temporary).use {
            it.write(packs.toString().toByteArray())
            it.fd.sync()
        }
        check(temporary.renameTo(listedFile)) { "cannot record the upload" }
    }

    /** The archive has another place now. The next uploads put the whole list there, and the copies of the flow. */
    fun listAgain() {
        keepListed(0)
        flowCopiedFile.delete()
    }

    // ------------------------------------------------------------ copies of the flow

    private val flowCopiedFile = File(directory, "flow.copied")

    /** How many packs, counted from the first, have a copy of their flow in the place. */
    val flowCopies: Int get() = if (flowCopiedFile.isFile) flowCopiedFile.readText().trim().toInt() else 0

    /**
     * Puts copies of the flow of at most [most] packs into the place, in the order of the
     * packs and never ahead of them. Returns how many. A phone that is lost would otherwise
     * leave packs that nobody can read.
     */
    fun copyFlow(most: Int = Int.MAX_VALUE): Int = synchronized(uploading) {
        var done = 0
        var next = flowCopies
        while (done < most && next < uploadedPackCount) {
            val frames = synchronized(this) { framesOf(next) }
            if (frames.sumOf { it.flowSize } > 0 && next !in flowAway) {
                mayAdd()
                val name = flowName(next)
                val bytes = flowFile(next).readBytes()
                for (entry in frames) if (flowHere(entry) == null) throw IOException("$name is damaged on this phone")
                send(store, name, bytes.size.toLong()) { bytes.copyOfRange(it.toInt(), bytes.size) }
                if (!(store.sha256(name) ?: sha256(store.read(name, 0, bytes.size))).contentEquals(sha256(bytes))) {
                    store.discard(name)
                    throw PlaceException(PlaceProblem.DAMAGED, "$name came back different from the store")
                }
                done++
            }
            next++
            val temporary = File(directory, "flow.copied.tmp")
            FileOutputStream(temporary).use {
                it.write(next.toString().toByteArray())
                it.fd.sync()
            }
            check(temporary.renameTo(flowCopiedFile)) { "cannot record the copy" }
        }
        return done
    }

    /** Fetches the flow of packs that this phone has none of, from the copies in the place. Returns false when one is not there either. */
    fun bringFlow(keepGoing: () -> Boolean = { true }): Boolean {
        for (pack in synchronized(this) { flowAway.toList() }) {
            if (!keepGoing()) return true
            val frames = synchronized(this) { framesOf(pack) }
            val parts = frames.filter { it.flowSize > 0 }.map { flowHere(it) ?: flowThere(it) ?: return false }
            val temporary = File(flowDirectory.apply { mkdirs() }, flowName(pack) + ".tmp")
            FileOutputStream(temporary).use { out ->
                parts.forEach(out::write)
                out.fd.sync()
            }
            synchronized(this) {
                val before = flowFile(pack).length()
                check(temporary.renameTo(flowFile(pack))) { "cannot keep the flow" }
                flowBytes += flowFile(pack).length() - before
                flowAway.remove(pack)
            }
        }
        return true
    }

    private fun record(index: Int): ByteArray = ByteArray(RECORD).also { bytes ->
        RandomAccessFile(catalogFile, "r").use {
            it.seek(index * RECORD.toLong())
            it.readFully(bytes)
        }
    }

    /**
     * Sends one pack, makes sure that it arrived and only then lets it leave the phone.
     *
     * The file is compared with the catalog first, frame by frame, because the catalog is
     * what decides which blocks Core may delete. Then the place has to hold that same
     * file. Where it can say the SHA-256 of what it holds, that settles it, and only a
     * piece is read to see that reading works. Everywhere else the whole file is read back.
     */
    private fun deliver(pack: Int, chunk: Int, keepFrom: Long) {
        val file = packFile(pack)
        val name = file.name
        val frames = synchronized(this) { framesOf(pack) }
        val total = end(frames.last())
        val whole = MessageDigest.getInstance("SHA-256")
        val probe = Random.nextLong(maxOf(1, total - LEAF))
        var here = ByteArray(0)
        RandomAccessFile(file, "r").use { source ->
            fun piece(offset: Long, length: Int): ByteArray {
                source.seek(offset)
                return ByteArray(length).also(source::readFully)
            }
            if (source.length() != total) throw IOException("$name is not as long as the catalog says; it stays on the phone")
            compare(frames, "$name on this phone", chunk, "in the catalog", whole, ::piece)
            // Afterwards the pack is of no use without it, and Core may delete the blocks.
            for (entry in frames) if (entry.flowSize > 0 && flowHere(entry) == null) throw IOException("the flow of $name is damaged on this phone; the pack stays here")
            here = piece(probe, minOf(LEAF.toLong(), total - probe).toInt())
            send(store, name, total) { offset -> piece(offset, minOf(chunk.toLong(), total - offset).toInt()) }
        }
        try {
            val theirs = store.sha256(name)
            if (theirs == null) compare(frames, name, chunk, "on this phone") { offset, length -> store.read(name, offset, length) }
            else if (!theirs.contentEquals(whole.digest()) || !store.read(name, probe, here.size).contentEquals(here)) {
                throw PlaceException(PlaceProblem.DAMAGED, "$name is not the same in the store; it stays on the phone")
            }
        } catch (error: PlaceException) {
            // Without this the next attempt would find a finished file and fail the same way again.
            if (error.problem == PlaceProblem.DAMAGED) store.discard(name)
            throw error
        }
        synchronized(this) {
            if (framesOf(pack).size != frames.size || file.length() != total) throw IOException("$name has grown while it was sent; it stays on the phone")
            val temporary = File(directory, "packs.uploaded.tmp")
            FileOutputStream(temporary).use {
                it.write((pack + 1).toString().toByteArray())
                it.fd.sync()
            }
            check(temporary.renameTo(uploadedFile)) { "cannot record the upload" }
            uploadedPacks = pack + 1
            if (topOf(pack) < keepFrom) drop(file)
        }
    }

    /** Nothing is added to this pack any more: it is full, or a later one has been begun. */
    private fun isFinished(pack: Int): Boolean = entries.lastOrNull()?.let { it.pack > pack || (it.pack == pack && it.offset + it.size >= packBytes) } ?: false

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

    /** The flow of a frame as it is on this phone, or null when it is not there or went bad. */
    private fun flowHere(entry: Entry): ByteArray? {
        val file = flowFile(entry.pack)
        if (file.length() < flowEnd(entry)) return null
        return RandomAccessFile(file, "r").use {
            it.seek(entry.flowOffset)
            ByteArray(entry.flowSize).also(it::readFully)
        }.takeIf { sha256(it).contentEquals(entry.flowHash) }
    }

    /** The copy of it in the place, when there is one. */
    private fun flowThere(entry: Entry): ByteArray? = try {
        fetches++
        fetchedBytes += entry.flowSize
        store.read(flowName(entry.pack), entry.flowOffset, entry.flowSize).takeIf { sha256(it).contentEquals(entry.flowHash) }
    } catch (error: PlaceException) {
        // Everything else is a place that cannot be asked just now, and that is what the owner has to know.
        if (error.problem == PlaceProblem.INCOMPLETE || error.problem == PlaceProblem.DAMAGED) null else throw error
    }

    /** A frame as [LeanFrame] made it: the flow, and behind it what is in the pack. */
    private inner class Frame(private val index: Int) : FrameSource {
        val entry = entries[index]
        override val size = entry.flowSize + entry.size
        private val flow: ByteArray by lazy {
            if (entry.flowSize == 0) ByteArray(0) else flowHere(entry) ?: flowThere(entry) ?: throw ArchiveFormatException(NO_FLOW)
        }
        private val pieces = HashMap<Int, ByteArray>()
        private var hashes: ByteArray? = null

        val isHere: Boolean get() = packFile(entry.pack).isFile
        val allPieces: IntRange get() = 0 until leaves(entry.size)

        /** The pieces in the pack that hold this part of the frame. */
        fun piecesOf(offset: Int, length: Int): IntRange {
            val from = maxOf(offset - entry.flowSize, 0)
            val to = offset + length - entry.flowSize
            return if (length == 0 || to <= 0) IntRange.EMPTY else from / LEAF..(to - 1) / LEAF
        }

        private val saved: FrameMarks?
            get() = layout.get(index, entry.hash)?.takeIf {
                it.structureEnd in 1..it.shortStart && it.shortStart + entry.newShort * 20L + entry.newLong * 32L <= size
            }
        /** True when it takes no trip to find out. */
        val isMarked: Boolean get() = entry.flowSize > 0 || saved != null

        /** From the phone, or from the start of the frame when the phone does not know. */
        val marks: FrameMarks
            get() = saved ?: LeanFrame.marks(this).also {
                try {
                    layout.put(index, it, entry.hash, durable = false)
                } catch (_: IOException) {
                    // The next reader learns it again.
                }
            }

        fun placeOf(number: Long, size: Int): Int {
            val at = number - (if (size == 20) entry.shortBase else entry.longBase)
            if (at !in 0 until (if (size == 20) entry.newShort else entry.newLong).toLong()) {
                throw ArchiveFormatException("item $number is not in this frame")
            }
            return marks.shortStart + at.toInt() * size + (if (size == 20) 0 else entry.newShort * 20)
        }

        /** What is not here yet of [wanted], and of the hashes it is checked against. */
        fun gaps(wanted: Iterable<Int>): List<Piece> {
            if (wanted.none()) return emptyList()
            val gaps = wanted.filter { it !in pieces }.mapTo(ArrayList()) { piece ->
                Piece(this, piece, entry.offset + piece * LEAF.toLong(), minOf(LEAF, entry.size - piece * LEAF))
            }
            if (hashes == null) gaps.add(Piece(this, HASHES, entry.offset + entry.size, leaves(entry.size) * HASH))
            return gaps
        }

        /** Keeps what has arrived once it is known to be right. */
        fun take(arrived: Map<Int, ByteArray>) {
            val list = hashes ?: arrived.getValue(HASHES).also {
                if (!sha256(it).contentEquals(entry.hash)) throw ArchiveFormatException(DAMAGED)
                hashes = it
            }
            for ((piece, bytes) in arrived) {
                if (piece == HASHES) continue
                if (!sha256(bytes).contentEquals(list.copyOfRange(piece * HASH, (piece + 1) * HASH))) throw ArchiveFormatException(DAMAGED)
                pieces[piece] = bytes
            }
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

        override fun read(offset: Int, length: Int): ByteArray {
            require(offset >= 0 && length >= 0 && offset + length <= size) { "read outside the frame" }
            val needed = piecesOf(offset, length)
            if (needed.any { it !in pieces }) bring(mapOf(this to needed))
            val out = ByteArray(length)
            if (offset < entry.flowSize) System.arraycopy(flow, offset, out, 0, minOf(length, entry.flowSize - offset))
            for (piece in needed) {
                val start = entry.flowSize + piece * LEAF
                val a = maxOf(offset, start)
                val b = minOf(offset + length, start + LEAF)
                System.arraycopy(pieces[piece]!!, a - start, out, a - offset, b - a)
            }
            return out
        }
    }

    /** A piece of a frame, or its list of hashes, and where that is in the pack. */
    private class Piece(val frame: Frame, val piece: Int, val at: Long, val length: Int)

    /** Neighbouring gaps that come in one request. */
    private class Span(val pack: Int, val start: Long, var end: Long, val gaps: ArrayList<Piece>)

    /** Makes sure that these pieces are here, with as few requests as is sensible and all of them at once. */
    private fun bring(wanted: Map<Frame, Iterable<Int>>) {
        val gaps = wanted.flatMap { (frame, pieces) -> frame.gaps(pieces) }.sortedWith(compareBy({ it.frame.entry.pack }, { it.at }))
        val spans = ArrayList<Span>()
        for (gap in gaps) {
            val last = spans.lastOrNull()
            val end = gap.at + gap.length
            if (last != null && last.pack == gap.frame.entry.pack && gap.at - last.end <= BRIDGE && end - last.start <= LONGEST) {
                last.end = end
                last.gaps.add(gap)
            } else spans.add(Span(gap.frame.entry.pack, gap.at, end, arrayListOf(gap)))
        }
        val (here, away) = spans.partition { packFile(it.pack).isFile }
        val read = here.map { span ->
            RandomAccessFile(packFile(span.pack), "r").use {
                it.seek(span.start)
                ByteArray((span.end - span.start).toInt()).also(it::readFully)
            }
        } + if (away.isEmpty()) emptyList() else {
            fetches += away.size
            fetchedBytes += away.sumOf { it.end - it.start }
            store.readAll(away.map { ObjectStore.Part(packName(it.pack), it.start, (it.end - it.start).toInt()) })
        }
        val arrived = LinkedHashMap<Frame, HashMap<Int, ByteArray>>()
        (here + away).forEachIndexed { index, span ->
            if (read[index].size.toLong() != span.end - span.start) throw ArchiveFormatException(DAMAGED)
            for (gap in span.gaps) {
                val from = (gap.at - span.start).toInt()
                arrived.getOrPut(gap.frame) { HashMap() }[gap.piece] = read[index].copyOfRange(from, from + gap.length)
            }
        }
        arrived.forEach { (frame, pieces) -> frame.take(pieces) }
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

    private fun ownerOf(number: Long, size: Int): Int = last { (if (size == 20) it.shortBase else it.longBase) <= number }

    /** The item with a chain-wide number; reads one piece of the frame that introduced it. */
    @Synchronized
    fun item(number: Long, size: Int): ByteArray = frame(ownerOf(number, size)).let { it.read(it.placeOf(number, size), size) }

    /**
     * Many items of older frames, a few dozen frames at a time. Only the items are
     * kept, because one block can need something from thousands of frames. [along]
     * are pieces of the frames in [open] that come with the first of them.
     */
    private fun items(numbers: Set<Pair<Long, Int>>, open: Map<Int, Frame>, along: Map<Frame, Set<Int>>): Map<Pair<Long, Int>, ByteArray> {
        val found = HashMap<Pair<Long, Int>, ByteArray>()
        val owners = numbers.groupBy { (number, size) -> ownerOf(number, size) }
            .map { (index, list) -> Pair(open[index] ?: cache[index] ?: Frame(index), list) }
        if (owners.isEmpty()) bring(along)
        owners.chunked(OWNERS_AT_ONCE).forEachIndexed { round, group ->
            learn(group.map { it.first })
            val wanted = HashMap<Frame, MutableSet<Int>>()
            if (round == 0) along.forEach { (frame, pieces) -> wanted.getOrPut(frame) { HashSet() }.addAll(pieces) }
            for ((frame, list) in group) {
                val pieces = wanted.getOrPut(frame) { HashSet() }
                for ((number, size) in list) pieces.addAll(frame.piecesOf(frame.placeOf(number, size), size))
            }
            bring(wanted)
            for ((frame, list) in group) for (item in list) found[item] = frame.read(frame.placeOf(item.first, item.second), item.second)
        }
        return found
    }

    /** Fetches the starts of those frames whose layout this phone does not know. */
    private fun learn(frames: List<Frame>) = bring(frames.filter { !it.isMarked }.associateWith { listOf(0) })

    private class Want(val frame: Int, val chosen: ((Long, Int) -> Boolean)?)

    /** Decodes frames; of each only what is wanted is complete, see [LeanFrame.decode]. No frame may be given twice. */
    private fun load(wants: List<Want>): List<List<StoredBlock>> {
        val frames = wants.map { frame(it.frame) }
        val open = wants.indices.associate { Pair(wants[it].frame, frames[it]) }
        learn(frames.filterIndexed { index, _ -> wants[index].chosen != null })
        bring(frames.indices.associate { index ->
            val frame = frames[index]
            Pair(frame, if (wants[index].chosen == null) frame.allPieces else frame.piecesOf(0, frame.marks.structureEnd))
        })
        val pieces = HashMap<Frame, MutableSet<Int>>()
        val numbers = LinkedHashSet<Pair<Long, Int>>()
        frames.forEachIndexed { index, frame ->
            // A copy with its record beside it has everything here already.
            if (frame.isHere && frame.near != null) return@forEachIndexed
            val own = pieces.getOrPut(frame) { HashSet() }
            LeanFrame.needs(
                frame, wants[index].chosen,
                { offset, length -> own.addAll(frame.piecesOf(offset, length)) },
                { number, size -> if (frame.near?.knownItem(number, size) == null) numbers.add(Pair(number, size)) }
            )
        }
        val found = items(numbers, open, pieces)
        return frames.mapIndexed { index, frame ->
            LeanFrame.decode(frame, wants[index].chosen) { number, size ->
                frame.near?.knownItem(number, size) ?: found[Pair(number, size)] ?: item(number, size)
            }
        }
    }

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

    /**
     * A whole old block. Most of its addresses are stored in the frames they first
     * appeared in, so this can take thousands of requests; for a screen there is [transactions].
     */
    @Synchronized
    fun block(height: Long): StoredBlock {
        val index = frameOf(height)
        return load(listOf(Want(index) { h, _ -> h == height }))[0][(height - entries[index].firstHeight).toInt()]
    }

    /** All blocks of one frame, for reading the archive from end to end. The frames behind it come along. */
    @Synchronized
    fun frameBlocks(index: Int): List<StoredBlock> {
        if (!frame(index).isHere && frame(index).gaps(frame(index).allPieces).isNotEmpty()) {
            val ahead = ArrayList<Frame>()
            var bytes = 0L
            for (next in index until minOf(index + FRAMES_AHEAD, entries.size)) {
                bytes += entries[next].size
                if (next > index && bytes > LONGEST) break
                ahead.add(frame(next))
            }
            bring(ahead.filter { !it.isHere }.associateWith { it.allPieces })
        }
        return load(listOf(Want(index, null)))[0]
    }

    /** One old transaction, without reading the hashes and signatures of its neighbours. */
    @Synchronized
    fun transaction(height: Long, txIndex: Int): StoredTransaction = transactions(height, txIndex..txIndex).firstOrNull()
        ?: throw IllegalArgumentException("block $height has no transaction $txIndex")

    /** Those transactions of an old block that a screen shows; [range] may reach past the last one. */
    @Synchronized
    fun transactions(height: Long, range: IntRange): List<StoredTransaction> {
        val index = frameOf(height)
        val all = load(listOf(Want(index) { h, i -> h == height && i in range }))[0][(height - entries[index].firstHeight).toInt()].transactions
        return all.filterIndexed { i, _ -> i in range }
    }

    /** The coins a stored transaction spent: the amounts and addresses it was funded from. */
    @Synchronized
    fun spentCoins(transaction: StoredTransaction): List<TxOutput?> {
        val outputs = HashMap<TxRef, List<TxOutput>>()
        val frames = transaction.inputs.mapNotNull { it.parent }.distinct().groupBy { frameOf(it.height) }.toList()
        for (group in frames.chunked(PARENTS_AT_ONCE)) {
            val blocks = load(group.map { (index, refs) ->
                val wanted = refs.toHashSet()
                Want(index) { h, i -> TxRef(h, i) in wanted }
            })
            group.forEachIndexed { at, (index, refs) ->
                for (ref in refs) {
                    val parent = blocks[at][(ref.height - entries[index].firstHeight).toInt()].transactions.getOrNull(ref.txIndex)
                    outputs[ref] = parent?.outputs ?: throw IllegalArgumentException("block ${ref.height} has no transaction ${ref.txIndex}")
                }
            }
        }
        return transaction.inputs.map { input -> input.parent?.let { outputs.getValue(it)[input.vout] } }
    }

    companion object {
        /** Size of the separately verified pieces of a frame. */
        const val LEAF = 32 shl 10
        private const val HASH = 32
        private const val OLD_RECORD = 7 * 4 + 3 * 8 + HASH
        private const val RECORD = OLD_RECORD + 2 * 4 + HASH
        /** A part of the list goes to the store after this many packs, about half a gigabyte. */
        private const val LISTED_PACKS = 8
        private const val CACHED_FRAMES = 16
        private const val HASHES = -1

        /** Bytes that are fetched for nothing when that saves a request. */
        private const val BRIDGE = 128 shl 10
        private const val LONGEST = 8 shl 20
        private const val FRAMES_AHEAD = 8
        private const val OWNERS_AT_ONCE = 64
        private const val PARENTS_AT_ONCE = 8
        private const val NO_FLOW = "the part of the archive that stays on the phone is missing for this block"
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
