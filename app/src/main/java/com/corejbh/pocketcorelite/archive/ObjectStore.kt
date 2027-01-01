package com.corejbh.pocketcorelite.archive

import java.io.File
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
    /** How many bytes of an unfinished or finished object have safely arrived; 0 when there is none. */
    fun uploaded(name: String): Long

    /** Appends [bytes] at [offset], which equals [uploaded]. [total] is the finished size. */
    fun upload(name: String, offset: Long, bytes: ByteArray, total: Long)

    /** Reads part of a finished object. */
    fun read(name: String, offset: Long, length: Int): ByteArray
}

/** An object store in a folder, for a disk at home and for tests. */
class FolderStore(private val directory: File) : ObjectStore {
    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
    }

    private fun file(name: String): File {
        require(name.matches(Regex("[a-z0-9.-]+")) && !name.startsWith(".")) { "bad object name $name" }
        return File(directory, name)
    }

    override fun uploaded(name: String): Long = file(name).length()

    override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
        RandomAccessFile(file(name), "rw").use {
            require(it.length() == offset && offset + bytes.size <= total) { "upload of $name does not continue at $offset" }
            it.seek(offset)
            it.write(bytes)
        }
    }

    override fun read(name: String, offset: Long, length: Int): ByteArray = RandomAccessFile(file(name), "r").use {
        it.seek(offset)
        ByteArray(length).also(it::readFully)
    }
}
