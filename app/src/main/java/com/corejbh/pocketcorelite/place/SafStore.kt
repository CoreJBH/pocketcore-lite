package com.corejbh.pocketcorelite.place

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.corejbh.pocketcorelite.archive.ARCHIVE_PREFIX
import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.archive.requireObjectName
import java.io.FileDescriptor
import java.io.IOException

/**
 * The archive in a folder that the owner picked with Android's folder picker: on
 * the phone, on a card, or on a disk at the USB port.
 *
 * The app holds no storage permission. It can reach this one folder, and only as
 * long as Android keeps the grant. Everything here goes through file descriptors,
 * because the archive continues files and reads from the middle of them, and is
 * flushed to the disk before the phone may delete its own copy.
 */
internal class SafStore(
    private val resolver: ContentResolver,
    private val tree: Uri,
    private val folder: String
) : ManagedStore {
    private class Entry(val uri: Uri, val size: Long)

    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private var directory: Uri? = null
    private val known = HashMap<String, Uri>()

    private fun children(parent: Uri): Map<String, Entry> {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE)
        val cursor = resolver.query(list, columns, null, null, null) ?: throw IOException("the folder does not answer")
        return cursor.use {
            val found = HashMap<String, Entry>()
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                found[name] = Entry(DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)), if (it.isNull(2)) 0 else it.getLong(2))
            }
            found
        }
    }

    /** Names of all archives in the picked folder, also from another phone. */
    fun archives(): List<String> = guarded { children(root).keys.filter { it.startsWith(ARCHIVE_PREFIX) } }

    private fun directory(create: Boolean): Uri? {
        directory?.let { return it }
        directory = children(root)[folder]?.uri
        if (directory == null && create) directory = create(root, Document.MIME_TYPE_DIR, folder)
        return directory
    }

    private fun create(parent: Uri, type: String, name: String): Uri {
        val made = DocumentsContract.createDocument(resolver, parent, type, name) ?: throw IOException("cannot create $name")
        val given = resolver.query(made, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (given != name) {
            // Some providers rename what they create. Such a file would never be found again.
            runCatching { DocumentsContract.deleteDocument(resolver, made) }
            throw PlaceException(PlaceProblem.UNSUITABLE, "This place changes the names of files")
        }
        return made
    }

    private fun file(name: String): Uri? {
        requireObjectName(name)
        known[name]?.let { return it }
        return directory(create = false)?.let { children(it)[name]?.uri }?.also { known[name] = it }
    }

    private fun <T> opened(uri: Uri, mode: String, block: (FileDescriptor) -> T): T {
        val file: ParcelFileDescriptor = resolver.openFileDescriptor(uri, mode) ?: throw IOException("the file cannot be opened")
        return file.use { block(it.fileDescriptor) }
    }

    /** Turns whatever a provider throws into a reason the owner can act on. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (error: PlaceException) {
        throw error
    } catch (error: Exception) {
        // A cached address may belong to a file that is gone.
        known.clear()
        directory = null
        val number = generateSequence<Throwable>(error) { it.cause }.take(8).filterIsInstance<ErrnoException>().firstOrNull()?.errno
        throw when {
            number == OsConstants.ENOSPC || number == OsConstants.EDQUOT -> PlaceException(PlaceProblem.FULL, "There is no room left", error)
            number == OsConstants.ESPIPE || error is UnsupportedOperationException ->
                PlaceException(PlaceProblem.UNSUITABLE, "This place cannot continue a file", error)
            error is SecurityException || !permitted() ->
                PlaceException(PlaceProblem.NO_ACCESS, "Android no longer lets the app into this folder", error)
            !present() -> PlaceException(PlaceProblem.MISSING, "The folder or the disk is not there", error)
            error is IOException -> error
            else -> IOException(error.message ?: "the folder does not answer", error)
        }
    }

    private fun permitted() = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    private fun present(): Boolean = try {
        resolver.query(root, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (error: Exception) {
        false
    }

    @Synchronized
    override fun uploaded(name: String): Long = guarded {
        file(name)?.let { uri -> opened(uri, "r") { Os.fstat(it).st_size } } ?: 0L
    }

    @Synchronized
    override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long): Unit = guarded {
        val uri = file(name) ?: create(directory(create = true)!!, "application/octet-stream", name).also { known[name] = it }
        opened(uri, "rw") { file ->
            require(Os.fstat(file).st_size == offset && offset + bytes.size <= total) { "upload of $name does not continue at $offset" }
            var done = 0
            while (done < bytes.size) {
                val count = Os.pwrite(file, bytes, done, bytes.size - done, offset + done)
                if (count <= 0) throw IOException("the disk took no data")
                done += count
            }
            Os.fsync(file)
        }
    }

    @Synchronized
    override fun read(name: String, offset: Long, length: Int): ByteArray = guarded {
        val uri = file(name)
            ?: throw if (present()) PlaceException(PlaceProblem.INCOMPLETE, "$name is not there") else IOException("nothing answers")
        opened(uri, "r") { file ->
            val bytes = ByteArray(length)
            var done = 0
            while (done < length) {
                val count = Os.pread(file, bytes, done, length - done, offset + done)
                if (count <= 0) throw PlaceException(PlaceProblem.DAMAGED, "$name is shorter than it should be")
                done += count
            }
            bytes
        }
    }

    @Synchronized
    override fun objects(): Map<String, Long> = guarded {
        directory = null
        known.clear()
        val files = directory(create = false)?.let(::children).orEmpty()
        files.forEach { (name, entry) -> known[name] = entry.uri }
        files.mapValues { it.value.size }
    }

    @Synchronized
    override fun delete(name: String): Unit = guarded {
        val uri = file(name) ?: return
        known.remove(name)
        if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException("cannot delete $name")
    }

    /** Null when the provider is not Android's own storage and nothing of the archive is there to ask. */
    @Synchronized
    override fun freeBytes(): Long? = guarded {
        if (!permitted()) throw PlaceException(PlaceProblem.NO_ACCESS, "Android no longer lets the app into this folder")
        if (!present()) throw PlaceException(PlaceProblem.MISSING, "The folder or the disk is not there")
        volumePath(tree)?.let { path -> runCatching { StatFs(path).availableBytes }.getOrNull() }?.let { return it }
        val uri = known.values.firstOrNull() ?: return null
        val space = opened(uri, "r") { Os.fstatvfs(it) }
        (space.f_bavail * space.f_frsize).takeIf { it > 0 }
    }

    @Synchronized
    override fun removeIfEmpty(): Unit = guarded {
        val own = directory(create = false) ?: return
        if (children(own).isEmpty()) DocumentsContract.deleteDocument(resolver, own)
        directory = null
    }

    companion object {
        private const val STORAGE = "com.android.externalstorage.documents"

        /** The volume part of an address in Android's own storage: "primary", or the disk's number. */
        fun volume(tree: Uri): String? =
            if (tree.authority == STORAGE) DocumentsContract.getTreeDocumentId(tree).substringBefore(':') else null

        private fun volumePath(tree: Uri): String? = when (val volume = volume(tree)) {
            null -> null
            "primary" -> Environment.getExternalStorageDirectory().path
            else -> "/storage/$volume"
        }
    }
}
