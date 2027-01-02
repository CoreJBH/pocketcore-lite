package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.Properties

/** A kind of place the archive can be kept in. */
enum class PlaceKind { PHONE, FOLDER, DRIVE }

/** How the name of every archive's folder begins. */
const val ARCHIVE_PREFIX = "pocketcore-archive-"

/** A place the owner chose. [address] is what opens it again: a path, a folder's URI, an account. */
data class Place(val kind: PlaceKind, val address: String, val label: String)

/** What is known about the chosen place after looking. */
data class PlaceStatus(
    val place: Place?,
    /** Packs that exist only in the place. */
    val packs: Int,
    val bytes: Long,
    val freeBytes: Long?,
    /** Packs that should be there and are not, or not in full. */
    val missing: Int,
    val problem: PlaceProblem? = null,
    val message: String? = null,
    val gaps: CloudArchive.Gaps? = null
) {
    val usable: Boolean get() = place != null && problem == null
}

data class MoveProgress(val packs: Int, val totalPacks: Int, val bytes: Long, val totalBytes: Long)

/** What choosing a place led to. */
sealed interface Choice {
    /** The place is in use from now on. */
    data object InUse : Choice

    /** The archive already has packs elsewhere, so they have to be copied first. Nothing has changed yet. */
    data class NeedsMove(val packs: Int, val bytes: Long) : Choice
}

/**
 * The place the archive is kept in, and the way from one place to another.
 *
 * [CloudArchive] writes to this object and does not know where the bytes go. The
 * choice is kept in a small file next to the archive, together with a move that
 * is not finished and with the places that still hold an old copy.
 *
 * The rule behind all of it: the archive's data is deleted in one place only
 * after the same data was read back from another and matched the hashes on the
 * phone, and a place that was left is cleared only when the owner asks. A disk
 * that is unplugged, full or no longer permitted therefore stops work and loses
 * nothing.
 *
 * Every archive has a folder of its own, named after a random number, so two
 * phones can share a disk and the wrong disk is recognised.
 */
class ArchiveVault(
    private val directory: File,
    /** Room that the owner wants to keep free in an account that is used for other things as well. */
    private val reserve: () -> Long = { 0 },
    private val opener: (place: Place, folder: String) -> ManagedStore
) : ObjectStore {
    private val file = File(directory, "place.properties")
    private val lock = Any()
    private var openPlace: Place? = null
    private var openStore: ManagedStore? = null

    /** Name of the archive's own folder inside any place. */
    var folder: String
        private set
    var current: Place? = null
        private set

    /** Where an unfinished move is going. */
    var target: Place? = null
        private set

    /** Places that were left and still hold a copy. */
    var previous: List<Place> = emptyList()
        private set

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        val saved = Properties()
        if (file.isFile) file.inputStream().use(saved::load)
        folder = saved.getProperty("folder") ?: (ARCHIVE_PREFIX + randomHex(4))
        current = place(saved, "current")
        target = place(saved, "target")
        previous = generateSequence(0) { it + 1 }.map { place(saved, "previous.$it") }.takeWhile { it != null }.filterNotNull().toList()
        if (!file.isFile) save()
    }

    private fun place(saved: Properties, key: String): Place? {
        val kind = PlaceKind.entries.firstOrNull { it.name == saved.getProperty("$key.kind") } ?: return null
        return Place(kind, saved.getProperty("$key.address") ?: return null, saved.getProperty("$key.label").orEmpty())
    }

    private fun save(current: Place? = this.current, target: Place? = this.target, previous: List<Place> = this.previous) {
        val saved = Properties()
        saved["folder"] = folder
        fun put(key: String, place: Place?) {
            if (place == null) return
            saved["$key.kind"] = place.kind.name
            saved["$key.address"] = place.address
            saved["$key.label"] = place.label
        }
        put("current", current)
        put("target", target)
        previous.forEachIndexed { index, place -> put("previous.$index", place) }
        val temporary = File(directory, "place.properties.tmp")
        FileOutputStream(temporary).use {
            saved.store(it, null)
            it.fd.sync()
        }
        if (!temporary.renameTo(file)) throw IOException("cannot remember the chosen place")
        this.current = current
        this.target = target
        this.previous = previous
    }

    private fun open(place: Place): ManagedStore = opener(place, folder)

    private fun store(): ManagedStore = synchronized(lock) {
        val place = current ?: throw PlaceException(PlaceProblem.MISSING, "No place has been chosen yet")
        openStore?.takeIf { openPlace == place } ?: open(place).also {
            openPlace = place
            openStore = it
        }
    }

    /** This phone has the lists of the archive in [folder] now and leaves its own, which nobody needs any more. */
    fun adopt(folder: String) {
        require(folder.startsWith(ARCHIVE_PREFIX) && target == null) { "cannot take over $folder" }
        // An empty folder is of no use to anyone. One with files stays: they may be an archive the owner wants.
        if (folder != this.folder && current != null) runCatching { store().removeIfEmpty() }
        this.folder = folder
        save(previous = emptyList())
        reopen()
    }

    /** A name for the folder of another archive. */
    fun newFolder(): String = ARCHIVE_PREFIX + randomHex(4)

    /** The archive begins again in [folder]. What is in the one before stays there, untouched. */
    fun startOver(folder: String) {
        require(folder.startsWith(ARCHIVE_PREFIX)) { "not a folder of an archive" }
        this.folder = folder
        save(target = null, previous = emptyList())
        reopen()
    }

    /** The chosen place as what it is, for questions that are not about one file. */
    fun <T> inPlace(block: (ManagedStore) -> T): T = block(store())

    /** Forgets open connections, for instance after a disk was plugged in again or an account connected. */
    fun reopen() = synchronized(lock) {
        openPlace = null
        openStore = null
    }

    override fun uploaded(name: String): Long = store().uploaded(name)

    override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
        val store = store()
        requireRoom(store, total - offset)
        store.upload(name, offset, bytes, total)
    }

    override fun read(name: String, offset: Long, length: Int): ByteArray = store().read(name, offset, length)

    override fun readAll(parts: List<ObjectStore.Part>): List<ByteArray> = store().readAll(parts)

    override fun sha256(name: String): ByteArray? = store().sha256(name)

    override fun discard(name: String) = store().delete(name)

    private fun requireRoom(store: ManagedStore, bytes: Long, kind: PlaceKind? = current?.kind) {
        val free = store.freeBytes() ?: return
        if (free < bytes + SPARE) throw PlaceException(PlaceProblem.FULL, "There is not enough room left")
        if (kind == PlaceKind.DRIVE && free < bytes + reserve()) {
            throw PlaceException(PlaceProblem.FULL, "Only the room is left that you want to keep free")
        }
    }

    /**
     * Whether there is so much room that copies of the flow can lie there as well. They must
     * not take the room that the packs need until the chain's end.
     */
    fun hasRoomForCopies(): Boolean {
        val free = store().freeBytes() ?: return true
        return free > ROOM_FOR_COPIES + (if (current?.kind == PlaceKind.DRIVE) reserve() else 0)
    }

    // ---------------------------------------------------------------- looking

    /** Looks at the chosen place: is it there, how much room is left, is everything in it. */
    fun status(archive: CloudArchive): PlaceStatus {
        val packs = archive.uploadedPacks()
        val bytes = packs.sumOf { it.bytes }
        val place = current ?: return PlaceStatus(null, packs.size, bytes, null, 0)
        return try {
            val store = store()
            val there = if (packs.isEmpty()) emptyMap() else store.objects()
            val missing = packs.count { there[it.name] != it.bytes }
            val free = store.freeBytes()
            if (missing == 0) PlaceStatus(place, packs.size, bytes, free, 0)
            else PlaceStatus(
                place, packs.size, bytes, free, missing, PlaceProblem.INCOMPLETE,
                "$missing of ${packs.size} archive files are not in this place", archive.gaps(there)
            )
        } catch (error: IOException) {
            val problem = (error as? PlaceException)?.problem
                ?: if (place.kind == PlaceKind.DRIVE) PlaceProblem.OFFLINE else PlaceProblem.MISSING
            PlaceStatus(place, packs.size, bytes, null, 0, problem, error.message)
        }
    }

    /**
     * Writes a small file in two steps, reads it back and removes it. A place
     * that fails here cannot hold the archive, whatever its name promises.
     */
    fun test(place: Place) = test(open(place), place.kind)

    private fun test(store: ManagedStore, kind: PlaceKind) {
        val name = "check-" + randomHex(6)
        val bytes = ByteArray(TEST_PIECE + 1000).also(SecureRandom()::nextBytes)
        requireRoom(store, bytes.size.toLong(), kind)
        var failure: Throwable? = null
        try {
            send(store, name, bytes.size.toLong()) { offset ->
                bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + TEST_PIECE))
            }
            val middle = store.read(name, TEST_PIECE - 500L, 1500)
            val whole = store.read(name, 0, bytes.size)
            if (!whole.contentEquals(bytes) || !middle.contentEquals(bytes.copyOfRange(TEST_PIECE - 500, bytes.size))) {
                throw PlaceException(PlaceProblem.UNSUITABLE, "This place did not give back what was written to it")
            }
        } catch (error: Exception) {
            failure = error
        }
        try {
            store.delete(name)
        } catch (error: Exception) {
            if (failure == null) failure = error
        }
        failure?.let {
            throw it as? IOException ?: PlaceException(PlaceProblem.UNSUITABLE, "This place cannot continue or reread a file", it)
        }
    }

    /** True when a file written through one store shows up in the other: two ways to the same folder. */
    private fun same(a: ManagedStore, b: ManagedStore): Boolean {
        val name = "check-" + randomHex(6)
        val bytes = ByteArray(64).also(SecureRandom()::nextBytes)
        a.upload(name, 0, bytes, 64)
        return try {
            b.objects().containsKey(name)
        } finally {
            a.delete(name)
        }
    }

    // --------------------------------------------------------------- choosing

    /**
     * Uses [place] for the archive. When packs already live somewhere else this
     * only tests the place and answers [Choice.NeedsMove]; [move] does the rest.
     */
    fun choose(place: Place, archive: CloudArchive): Choice {
        val store = open(place)
        test(store, place.kind)
        return archive.still {
            val packs = archive.uploadedPacks()
            val there = if (packs.isEmpty()) emptyMap() else store.objects()
            // The same folder picked again, or a disk that came back under a new address.
            val complete = packs.all { there[it.name] == it.bytes }
            when {
                place == current -> {
                    reopen()
                    save(target = null)
                    Choice.InUse
                }
                packs.isEmpty() -> use(place)
                complete && !reachable(packs) -> {
                    archive.verifyPack(packs.first().number, store)
                    archive.verifyPack(packs.last().number, store)
                    use(place).also { archive.listAgain() }
                }
                !reachable(packs) -> throw PlaceException(
                    PlaceProblem.INCOMPLETE,
                    "The archive is in \"${current?.label}\", which cannot be read right now. Make it available first, or pick the folder that holds it."
                )
                else -> {
                    save(target = place)
                    val left = packs.filter { there[it.name] != it.bytes }
                    Choice.NeedsMove(packs.size, left.sumOf { it.bytes })
                }
            }
        }
    }

    private fun use(place: Place): Choice {
        save(current = place, target = null, previous = previous - place)
        reopen()
        return Choice.InUse
    }

    /** True when the chosen place answers and holds every pack. */
    private fun reachable(packs: List<PackInfo>): Boolean = try {
        val there = store().objects()
        packs.all { there[it.name] == it.bytes }
    } catch (error: IOException) {
        false
    }

    /** Gives up an unfinished move. The archive stays where it is; what was copied so far is not deleted. */
    fun cancelMove() = save(target = null)

    /**
     * Copies every pack to [target] and uses it from then on. Each copy is read
     * back and compared with the hashes on the phone. Stopping is safe at any
     * moment: the old place stays in use until the last pack is verified, and the
     * next call continues. Returns false when [keepGoing] said stop.
     */
    fun move(archive: CloudArchive, keepGoing: () -> Boolean = { true }, progress: (MoveProgress) -> Unit = {}): Boolean {
        val place = target ?: throw IllegalStateException("there is no move to continue")
        val from = store()
        val to = open(place)
        if (same(to, from)) {
            // Copying would do nothing, and clearing the old place later would delete the only copy.
            archive.still { use(place).also { archive.listAgain() } }
            return true
        }
        val first = archive.uploadedPacks()
        val there = to.objects()
        requireRoom(to, first.sumOf { maxOf(0, it.bytes - (there[it.name] ?: 0)) }, place.kind)
        var done = 0
        var bytes = 0L
        while (true) {
            val packs = archive.uploadedPacks()
            val total = packs.sumOf { it.bytes }
            if (done == packs.size) {
                // New blocks may have been uploaded to the old place meanwhile.
                val finished = archive.still {
                    (archive.uploadedPackCount == done).also {
                        if (!it) return@also
                        leave(place)
                        archive.listAgain()
                    }
                }
                if (finished) return true
                continue
            }
            progress(MoveProgress(done, packs.size, bytes, total))
            if (!keepGoing()) return false
            val pack = packs[done]
            copy(archive, pack, from, to)
            done++
            bytes += pack.bytes
            progress(MoveProgress(done, packs.size, bytes, total))
        }
    }

    private fun copy(archive: CloudArchive, pack: PackInfo, from: ManagedStore, to: ManagedStore) {
        repeat(2) { attempt ->
            send(to, pack.name, pack.bytes) { offset ->
                from.read(pack.name, offset, minOf(PIECE.toLong(), pack.bytes - offset).toInt())
            }
            try {
                archive.verifyPack(pack.number, to)
                return
            } catch (error: PlaceException) {
                if (error.problem != PlaceProblem.DAMAGED) throw error
                // A half-written copy from an earlier attempt can look finished. The original is untouched.
                to.delete(pack.name)
                if (attempt == 1) throw PlaceException(
                    PlaceProblem.DAMAGED, "${pack.name} cannot be copied intact. The archive stays where it is.", error
                )
            }
        }
    }

    private fun leave(place: Place) {
        val old = current
        save(current = place, target = null, previous = (previous + listOfNotNull(old) - place).distinct())
        reopen()
    }

    /**
     * Deletes this archive's packs from a place that was left. A pack goes only
     * when the chosen place has it in full or the phone still holds it. Returns
     * the number of bytes freed.
     */
    fun clearPrevious(place: Place, archive: CloudArchive): Long {
        require(place in previous && place != current) { "this place is in use" }
        val here = store()
        val old = open(place)
        if (same(here, old)) {
            save(previous = previous - place)
            return 0
        }
        val packs = archive.uploadedPacks().associateBy { it.name }
        val there = here.objects()
        val copies = old.objects().filterKeys { it.matches(PACK_NAME) }
        for (name in copies.keys) {
            val pack = packs[name] ?: continue
            if (there[name] != pack.bytes) {
                throw PlaceException(PlaceProblem.INCOMPLETE, "$name is missing from the chosen place, so the old copy stays")
            }
        }
        var freed = 0L
        for ((name, size) in copies) {
            old.delete(name)
            freed += size
        }
        old.objects().keys.filter { name -> OWN.any(name::startsWith) }.forEach(old::delete)
        old.removeIfEmpty()
        save(previous = previous - place)
        return freed
    }

    private companion object {
        /** Room that is never used, so that a disk does not run completely full. */
        const val SPARE = 32L shl 20
        const val ROOM_FOR_COPIES = 110_000_000_000L
        /** What lies beside the packs. */
        val OWN = listOf("list-", "state-", "writer-", "flow-")
        const val TEST_PIECE = 1 shl 20
        const val PIECE = 8 shl 20
        val PACK_NAME = Regex("blocks-[0-9]{6}\\.pack")

        fun randomHex(bytes: Int) =
            ByteArray(bytes).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
