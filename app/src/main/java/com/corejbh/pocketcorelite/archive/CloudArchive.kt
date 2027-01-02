package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import java.io.FileNotFoundException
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
 *
 * A store far away costs a trip for every request, whatever its size. So a read
 * first finds out everything it needs and then asks for it together: the
 * structure of the frame, then the rest of it and what older frames contribute.
 *
 * Beside all this stays the outline of every frame, see [BlockOutline]: what can be
 * seen of an old block while the store cannot be reached. [fillOutline] makes those
 * that are missing from what the store has.
 *
 * Reading has a lock of its own, so somebody who looks at an old block does not keep
 * new ones from being added. The list of frames only ever grows.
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
        val hash: ByteArray
    )

    private val catalogFile = File(directory, "frames.catalog")
    private val layout = FrameLayout(File(directory, "frames.layout"))
    private val entries = Growing<Entry>()
    private val outlines = Outlines(File(directory, "outlines"))
    private val reading = Any()
    private val uploadedFile = File(directory, "packs.uploaded")
    @Volatile
    private var uploadedPacks = 0
    /** Frames of which a part is at hand. Guarded by [reading]. */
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
        @Synchronized get() = catalogFile.length() + layout.bytes + outlines.bytes + packs().sumOf { it.length() + nearFile(number(it)).length() }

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
            outlines.keep(last.pack, entries.size - firstOf(last.pack))
        }
    }

    private fun packName(pack: Int) = "blocks-%06d.pack".format(pack)
    private fun packFile(pack: Int) = File(directory, packName(pack))
    private fun packs() = directory.listFiles { file -> file.name.endsWith(".pack") }?.sortedBy { it.name }.orEmpty()

    // --------------------------------------------------------------- appending

    /** Adds a frame that [LeanFrame.encode] made with this archive's item counts. Durable on return. */
    @Synchronized
    fun append(frame: ByteArray, firstHeight: Long, blocks: Int, rawBytes: Long, near: ByteArray? = null, outline: ByteArray? = null) {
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
        layout.put(entries.size, LeanFrame.marks(FrameSource.of(frame)), entry.hash, durable = true)
        if (outline != null) outlines.append(pack, if (last != null && last.pack == pack) entries.size - firstOf(pack) else 0, entry.hash, outline)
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

    /** True when a pack that is full is still on its way. The one being filled does not count. */
    val fullPackWaits: Boolean @Synchronized get() = entries.lastOrNull()?.let { it.pack > uploadedPacks || (it.pack == uploadedPacks && it.offset + it.size >= packBytes) } ?: false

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

    fun packSize(number: Int): Long = pack(number).bytes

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
            mayAdd()
            // With [all] the last pack is not sealed, so nothing may be added to it meanwhile.
            val sent = if (all) synchronized(this) { deliver(file, name, chunk, keepFrom) } else deliver(file, name, chunk, keepFrom)
            if (!sent) break
            done++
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

    /** The archive has another place now. The next upload puts the whole list there. */
    fun listAgain() = keepListed(0)

    private fun record(index: Int): ByteArray = ByteArray(RECORD).also { bytes ->
        RandomAccessFile(catalogFile, "r").use {
            it.seek(index * RECORD.toLong())
            it.readFully(bytes)
        }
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

    private inner class Frame(private val index: Int) : FrameSource {
        val entry = entries[index]
        override val size = entry.size
        private val pieces = HashMap<Int, ByteArray>()
        private var hashes: ByteArray? = null

        val isHere: Boolean get() = packFile(entry.pack).isFile
        val allPieces: IntRange get() = 0 until leaves(size)
        fun piecesOf(offset: Int, length: Int): IntRange = if (length == 0) IntRange.EMPTY else offset / LEAF..(offset + length - 1) / LEAF

        private val saved: FrameMarks?
            get() = layout.get(index, entry.hash)?.takeIf {
                it.structureEnd in 1..it.shortStart && it.shortStart + entry.newShort * 20L + entry.newLong * 32L <= size
            }
        val isMarked: Boolean get() = saved != null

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
        fun gaps(wanted: Iterable<Int>): List<Gap> {
            val gaps = wanted.filter { it !in pieces }.mapTo(ArrayList()) { piece ->
                Gap(this, piece, entry.offset + piece * LEAF.toLong(), minOf(LEAF, size - piece * LEAF))
            }
            if (hashes == null) gaps.add(Gap(this, HASHES, entry.offset + size, leaves(size) * HASH))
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
            for (piece in needed) {
                val start = piece * LEAF
                val a = maxOf(offset, start)
                val b = minOf(offset + length, start + LEAF)
                System.arraycopy(pieces[piece]!!, a - start, out, a - offset, b - a)
            }
            return out
        }
    }

    /** A piece of a frame, or its list of hashes, and where that is in the pack. */
    private class Gap(val frame: Frame, val piece: Int, val at: Long, val length: Int)

    /** Neighbouring gaps that come in one request. */
    private class Span(val pack: Int, val start: Long, var end: Long, val gaps: ArrayList<Gap>)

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
        val fromHere = ArrayList<ByteArray>()
        val (here, away) = spans.partition { span -> fromPhone(span)?.also(fromHere::add) != null }
        val read = fromHere + if (away.isEmpty()) emptyList() else {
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

    /** A pack can be deleted here at any time, because the store has it. Then it is read from there. */
    private fun fromPhone(span: Span): ByteArray? = try {
        RandomAccessFile(packFile(span.pack), "r").use {
            it.seek(span.start)
            ByteArray((span.end - span.start).toInt()).also(it::readFully)
        }
    } catch (_: FileNotFoundException) {
        null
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
    fun item(number: Long, size: Int): ByteArray = synchronized(reading) { frame(ownerOf(number, size)).let { it.read(it.placeOf(number, size), size) } }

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
    fun nearTransaction(height: Long, txIndex: Int): Transaction? = synchronized(reading) {
        val index = frameOf(height)
        if (!packFile(entries[index].pack).isFile) return@synchronized null
        transaction(height, txIndex).restore(frame(index).near ?: return@synchronized null)
    }

    /** The coins such a transaction spent. */
    fun nearSpentCoins(height: Long, txIndex: Int): List<TxOutput?>? = synchronized(reading) {
        val near = frame(frameOf(height)).near ?: return@synchronized null
        transaction(height, txIndex).inputs.map { input -> input.parent?.let { near.output(it, input.vout) } }
    }

    /**
     * A whole old block. Most of its addresses are stored in the frames they first
     * appeared in, so this can take thousands of requests; for a screen there is [transactions].
     */
    fun block(height: Long): StoredBlock = synchronized(reading) {
        val index = frameOf(height)
        load(listOf(Want(index) { h, _ -> h == height }))[0][(height - entries[index].firstHeight).toInt()]
    }

    /** All blocks of one frame, for reading the archive from end to end. The frames behind it come along. */
    fun frameBlocks(index: Int): List<StoredBlock> = synchronized(reading) {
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
        load(listOf(Want(index, null)))[0]
    }

    /** One old transaction, without reading the hashes and signatures of its neighbours. */
    fun transaction(height: Long, txIndex: Int): StoredTransaction = transactions(height, txIndex..txIndex).firstOrNull()
        ?: throw IllegalArgumentException("block $height has no transaction $txIndex")

    /** Those transactions of an old block that a screen shows; [range] may reach past the last one. */
    fun transactions(height: Long, range: IntRange): List<StoredTransaction> = synchronized(reading) {
        val index = frameOf(height)
        val all = load(listOf(Want(index) { h, i -> h == height && i in range }))[0][(height - entries[index].firstHeight).toInt()].transactions
        all.filterIndexed { i, _ -> i in range }
    }

    /** The coins a stored transaction spent: the amounts and addresses it was funded from. */
    fun spentCoins(transaction: StoredTransaction): List<TxOutput?> = synchronized(reading) {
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
        transaction.inputs.map { input -> input.parent?.let { outputs.getValue(it)[input.vout] } }
    }

    // --------------------------------------------------------------- outlines

    private val outlined = object : LinkedHashMap<Int, List<OutlineBlock>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<OutlineBlock>>?) = size > OUTLINED_FRAMES
    }

    /** Index of the first frame in [pack]. */
    private fun firstOf(pack: Int): Int = if (entries[0].pack >= pack) 0 else last { it.pack < pack } + 1

    /** What this phone knows by itself of an archived block, without the store. Null when that is not here yet. */
    fun outline(height: Long): OutlineBlock? = synchronized(outlined) {
        val index = frameOf(height)
        val entry = entries[index]
        val blocks = outlined[index] ?: run {
            val bytes = outlines.read(entry.pack, index - firstOf(entry.pack), entry.hash) ?: return@synchronized null
            try {
                BlockOutline.decode(bytes, entry.firstHeight, entry.blocks).also { outlined[index] = it }
            } catch (_: ArchiveFormatException) {
                outlines.drop(entry.pack)
                return@synchronized null
            }
        }
        blocks[(height - entry.firstHeight).toInt()]
    }

    /** The coins a transaction spent, as far as their outlines are here. */
    fun outlineCoins(transaction: OutlineTransaction): List<OutlineOutput?> {
        val found = HashMap<OutlineInput, OutlineOutput?>()
        // In the order of the chain, so that each frame is opened once.
        for (input in transaction.inputs.filter { it.parent != null }.sortedBy { it.parent!!.height }) {
            found.getOrPut(input) { outline(input.parent!!.height)?.transactions?.getOrNull(input.parent.txIndex)?.outputs?.getOrNull(input.vout) }
        }
        return transaction.inputs.map(found::get)
    }

    /** Packs whose outlines are not on this phone, the newest first. */
    fun packsWithoutOutlines(): List<Int> = ((entries.lastOrNull()?.pack ?: -1) downTo 0).filter { !outlines.has(it) }

    /** Deletes the outlines of the oldest pack that has any; false when only the newest pack has. They can be made again. */
    fun dropOldestOutlines(): Boolean {
        val pack = (0 until (entries.lastOrNull()?.pack ?: 0)).firstOrNull { outlines.has(it) } ?: return false
        outlines.drop(pack)
        return true
    }

    /** Archived blocks whose outline is on this phone. */
    val outlinedBlocks: Long
        get() {
            val missing = packsWithoutOutlines()
            val all = nextHeight - firstHeight
            return all - missing.sumOf { pack -> (firstOf(pack) until endOf(pack)).sumOf { entries[it].blocks.toLong() } }
        }

    /** Index after the last frame in [pack]. */
    private fun endOf(pack: Int): Int = last { it.pack <= pack } + 1

    /** What the outlines take on the phone. */
    val outlineBytes: Long get() = outlines.bytes

    /**
     * Makes the outlines of a pack that was archived without them, or that another
     * phone archived. They follow from the structure of its frames, which is the first
     * part of each. So a tenth of the pack is fetched, and checked like everything
     * else that comes from the store.
     */
    fun fillOutlines(pack: Int, keepGoing: () -> Boolean = { true }): Boolean {
        // New frames are still added to the last one. All of it is here, so that is quick.
        val filling = synchronized(this) { (entries[entries.size - 1].pack == pack && pack >= uploadedPacks).also { if (it) fill(pack, keepGoing) } }
        return if (filling) outlines.has(pack) else fill(pack, keepGoing)
    }

    private fun fill(pack: Int, keepGoing: () -> Boolean): Boolean {
        val done = ArrayList<Pair<ByteArray, ByteArray>>()
        val left = ArrayDeque((firstOf(pack) until endOf(pack)).map(::Frame))
        while (left.isNotEmpty()) {
            if (!keepGoing()) return false
            val group = ArrayList<Frame>()
            var bytes = 0L
            learn(left.take(OWNERS_AT_ONCE))
            while (left.isNotEmpty() && group.size < OWNERS_AT_ONCE) {
                val frame = left.first()
                val end = frame.marks.structureEnd
                // What lies between two structures comes along when it is short.
                bytes += if (frame.size - end < BRIDGE) frame.size else end
                if (group.isNotEmpty() && bytes > LONGEST) break
                group.add(left.removeFirst())
            }
            bring(group.associateWith { it.piecesOf(0, it.marks.structureEnd) })
            for (frame in group) {
                val blocks = LeanFrame.outline(frame)
                val outline = BlockOutline.encode(blocks)
                check(BlockOutline.decode(outline, blocks[0].height, blocks.size) == blocks) { "the outline of block ${blocks[0].height} did not survive encoding" }
                done.add(Pair(frame.entry.hash, outline))
            }
        }
        outlines.write(pack, done)
        return true
    }

    /** A list that is only ever added to. It can be read while that happens. */
    private class Growing<T : Any> : AbstractList<T>() {
        @Volatile
        private var items = arrayOfNulls<Any>(1024)

        @Volatile
        override var size = 0
            private set

        @Suppress("UNCHECKED_CAST")
        override fun get(index: Int): T {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            return items[index] as T
        }

        fun add(item: T) {
            if (size == items.size) items = items.copyOf(size * 2)
            items[size] = item
            size++
        }
    }

    companion object {
        /** Size of the separately verified pieces of a frame. */
        const val LEAF = 32 shl 10
        private const val HASH = 32
        private const val RECORD = 7 * 4 + 3 * 8 + HASH
        /** A part of the list goes to the store after this many packs, about half a gigabyte. */
        private const val LISTED_PACKS = 8
        private const val CACHED_FRAMES = 16
        private const val OUTLINED_FRAMES = 4
        private const val HASHES = -1

        /** Bytes that are fetched for nothing when that saves a request. */
        private const val BRIDGE = 128 shl 10
        private const val LONGEST = 8 shl 20
        private const val FRAMES_AHEAD = 8
        private const val OWNERS_AT_ONCE = 64
        private const val PARENTS_AT_ONCE = 8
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
