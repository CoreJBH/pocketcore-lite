package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The place the archive is kept: a cloud drive, a disk at home, a second phone.
 *
 * It is storage and nothing more. The phone keeps a hash of every frame it
 * uploads and checks whatever comes back, so a store that loses, truncates or
 * changes data can make a block unavailable but cannot make a wrong one appear.
 *
 * Objects are written once and never changed. An implementation for a cloud
 * drive maps [uploaded] and [upload] to the drive's resumable upload.
 */
interface ObjectStore {
    /** Part of a finished object. */
    class Part(val name: String, val offset: Long, val length: Int)

    /** How many bytes of an unfinished or finished object have safely arrived; 0 when there is none. */
    fun uploaded(name: String): Long

    /** Appends [bytes] at [offset], which equals [uploaded]. [total] is the finished size. */
    fun upload(name: String, offset: Long, bytes: ByteArray, total: Long)

    /** Reads part of a finished object. */
    fun read(name: String, offset: Long, length: Int): ByteArray

    /**
     * Reads several parts, in the order they are given. Where every request is a
     * trip, a store asks for them at the same time. A store that passes calls on to
     * another one has to pass this one on as well.
     */
    fun readAll(parts: List<Part>): List<ByteArray> = parts.map { read(it.name, it.offset, it.length) }

    /**
     * The SHA-256 of a finished object as the store worked it out from what it holds,
     * or null where it does not do that. With it, a file need not come all the way back
     * to be compared. A store that passes calls on has to pass this one on as well.
     */
    fun sha256(name: String): ByteArray? = null

    /** Throws away an upload that went wrong, so that it starts again. Used only while the phone has the data. */
    fun discard(name: String) {}
}

/** Why a place cannot be used right now. None of these loses anything; the data waits where it is. */
enum class PlaceProblem {
    /** The disk is unplugged or the folder is gone. */
    MISSING,
    /** Android no longer lets the app into the folder. */
    NO_ACCESS,
    FULL,
    OFFLINE,
    /** The account has to be connected again. */
    SIGN_IN,
    /** The place answers, but files of this archive are not in it. */
    INCOMPLETE,
    /** The place cannot do what the archive needs, such as continuing a file. */
    UNSUITABLE,
    /** What came back is not what was stored. */
    DAMAGED,
    /** Another phone took over adding to this archive. */
    OTHER_PHONE
}

class PlaceException(val problem: PlaceProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/** A store the owner can choose, look into and move away from. */
interface ManagedStore : ObjectStore {
    /** Names and sizes of everything here. An unfinished upload may be missing or listed with its size so far. */
    fun objects(): Map<String, Long>

    /** Names that begin with [prefix]. Looks for them alone where that is faster. */
    fun names(prefix: String): Set<String> = objects().keys.filterTo(HashSet()) { it.startsWith(prefix) }

    fun delete(name: String)

    override fun discard(name: String) = delete(name)

    /** Room left, or null when the place does not tell. */
    fun freeBytes(): Long?

    /** Removes the archive's own folder when nothing is left in it. */
    fun removeIfEmpty()
}

internal fun requireObjectName(name: String) =
    require(name.matches(Regex("[a-z0-9.-]+")) && !name.startsWith(".")) { "bad object name $name" }

/** An object store in a folder that the app can reach by its path. */
class FolderStore(private val directory: File) : ManagedStore {
    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
    }

    private fun file(name: String): File {
        requireObjectName(name)
        if (!directory.isDirectory) throw PlaceException(PlaceProblem.MISSING, "The folder is not there")
        return File(directory, name)
    }

    override fun uploaded(name: String): Long = file(name).length()

    override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
        val file = file(name)
        try {
            RandomAccessFile(file, "rw").use {
                require(it.length() == offset && offset + bytes.size <= total) { "upload of $name does not continue at $offset" }
                it.seek(offset)
                it.write(bytes)
                // The phone deletes its copy on the strength of this, so it has to be on the disk.
                it.fd.sync()
            }
        } catch (error: IOException) {
            if (directory.usableSpace < bytes.size) throw PlaceException(PlaceProblem.FULL, "There is no room left", error)
            throw error
        }
    }

    override fun read(name: String, offset: Long, length: Int): ByteArray {
        val file = file(name)
        if (!file.isFile) throw PlaceException(PlaceProblem.INCOMPLETE, "$name is not there")
        return RandomAccessFile(file, "r").use {
            it.seek(offset)
            ByteArray(length).also(it::readFully)
        }
    }

    override fun objects(): Map<String, Long> {
        val files = directory.listFiles() ?: throw PlaceException(PlaceProblem.MISSING, "The folder is not there")
        return files.filter { it.isFile }.associate { it.name to it.length() }
    }

    override fun delete(name: String) {
        val file = file(name)
        if (!file.delete() && file.exists()) throw IOException("cannot delete $name")
    }

    override fun freeBytes(): Long? = directory.usableSpace

    override fun removeIfEmpty() {
        directory.delete()
    }
}
