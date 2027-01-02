package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * The outlines of all frames, one file for each pack, see [BlockOutline].
 *
 * A file holds the outlines of its pack's frames in their order, each behind its
 * size and a checksum that includes the frame's hash. It is either written together with the pack, or made later
 * from what the store holds of it, and then it appears at once and complete. So a
 * file that exists knows every frame of its pack, except for the pack that is
 * being filled, where [keep] cuts off what the catalog does not confirm.
 *
 * Nothing depends on these files. One that is lost or damaged is made again.
 */
internal class Outlines(private val directory: File) {
    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        directory.listFiles { file -> file.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    private val lengths = HashMap<Int, Long>()

    init {
        directory.listFiles { file -> file.name.endsWith(END) }?.forEach { file ->
            file.name.removeSuffix(END).toIntOrNull()?.let { lengths[it] = file.length() }
        }
    }

    private fun file(pack: Int) = File(directory, "%06d%s".format(pack, END))

    val bytes: Long @Synchronized get() = lengths.values.sum()

    @Synchronized
    fun has(pack: Int): Boolean = pack in lengths

    /** Of the pack that is being filled only the first [frames] count. With fewer than that the file is useless. */
    @Synchronized
    fun keep(pack: Int, frames: Int) {
        if (pack !in lengths) return
        val end = RandomAccessFile(file(pack), "r").use { seek(it, frames) }
        if (end < 0) return drop(pack)
        if (end < lengths.getValue(pack)) {
            RandomAccessFile(file(pack), "rw").use { it.setLength(end) }
            lengths[pack] = end
        }
    }

    /**
     * Adds the outline of the frame that is number [frame] in its pack; durable on
     * return. Does nothing when those of earlier frames are not here, because then
     * the whole file is made later.
     */
    @Synchronized
    fun append(pack: Int, frame: Int, hash: ByteArray, outline: ByteArray) {
        // One left by a crash or by an archive that was here before.
        if (frame == 0) drop(pack)
        if (frame > 0 && pack !in lengths) return
        keep(pack, frame)
        if (frame > 0 && pack !in lengths) return
        FileOutputStream(file(pack), true).use {
            it.write(record(hash, outline))
            it.fd.sync()
        }
        lengths[pack] = file(pack).length()
    }

    /** All outlines of a pack at once, each with the hash of its frame. */
    @Synchronized
    fun write(pack: Int, outlines: List<Pair<ByteArray, ByteArray>>) {
        val temporary = File(file(pack).path + ".tmp")
        FileOutputStream(temporary).use { out ->
            outlines.forEach { (hash, outline) -> out.write(record(hash, outline)) }
            out.fd.sync()
        }
        if (!temporary.renameTo(file(pack))) throw IOException("cannot write ${file(pack)}")
        lengths[pack] = file(pack).length()
    }

    /** The outline of a frame, or null when it is not here. */
    @Synchronized
    fun read(pack: Int, frame: Int, hash: ByteArray): ByteArray? {
        if (pack !in lengths) return null
        try {
            RandomAccessFile(file(pack), "r").use { source ->
                val at = seek(source, frame)
                if (at >= 0 && at + HEAD <= source.length()) {
                    source.seek(at)
                    val size = source.readInt()
                    val sum = source.readInt()
                    if (size in 0..(source.length() - at - HEAD)) {
                        val bytes = ByteArray(size).also(source::readFully)
                        if (crc(hash, bytes) == sum) return bytes
                    }
                }
            }
        } catch (_: IOException) {
            // Gone, which is the same as never having been here.
        }
        drop(pack)
        return null
    }

    @Synchronized
    fun drop(pack: Int) {
        file(pack).delete()
        lengths.remove(pack)
    }

    @Synchronized
    fun clear() = lengths.keys.toList().forEach(::drop)

    /** Where the record of [frame] begins, or -1 when the file ends before. */
    private fun seek(source: RandomAccessFile, frame: Int): Long {
        var at = 0L
        repeat(frame) {
            if (at + HEAD > source.length()) return -1
            source.seek(at)
            val size = source.readInt()
            if (size < 0) return -1
            at += HEAD + size
        }
        return if (at <= source.length()) at else -1
    }

    private fun record(hash: ByteArray, outline: ByteArray): ByteArray =
        ByteBuffer.allocate(HEAD + outline.size).putInt(outline.size).putInt(crc(hash, outline)).put(outline).array()

    private fun crc(hash: ByteArray, bytes: ByteArray) = CRC32().apply {
        update(hash)
        update(bytes)
    }.value.toInt()

    private companion object {
        const val END = ".outline"
        const val HEAD = 8
    }
}
