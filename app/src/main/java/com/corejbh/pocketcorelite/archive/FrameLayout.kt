package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * Where the parts of every frame begin: 12 bytes a frame, kept on the phone.
 *
 * It saves the trip to a store for the start of a frame that only says where the
 * rest is. Nothing depends on it. An archive from before this file existed, or
 * one that lost it, learns each place from the frame itself and writes it down.
 */
internal class FrameLayout(private val file: File) {
    private var places = if (file.isFile) file.readBytes() else ByteArray(0)
    private var used = places.size / RECORD * RECORD

    val bytes: Long get() = file.length()

    operator fun get(frame: Int): FrameMarks? {
        val at = frame * RECORD
        if (at + RECORD > used) return null
        val record = ByteBuffer.wrap(places, at, RECORD)
        val marks = FrameMarks(record.int, record.int)
        return marks.takeIf { record.int == check(frame, it) }
    }

    /** [durable] makes it wait for the disk, as for everything that is written before the catalog. */
    fun put(frame: Int, marks: FrameMarks, durable: Boolean) {
        val at = frame * RECORD
        if (at + RECORD > places.size) places = places.copyOf(maxOf(at + RECORD, places.size * 3 / 2))
        ByteBuffer.wrap(places, at, RECORD).putInt(marks.structureEnd).putInt(marks.shortStart).putInt(check(frame, marks))
        used = maxOf(used, at + RECORD)
        RandomAccessFile(file, "rw").use {
            it.seek(at.toLong())
            it.write(places, at, RECORD)
            if (durable) it.fd.sync()
        }
    }

    private fun check(frame: Int, marks: FrameMarks): Int {
        val bytes = ByteBuffer.allocate(12).putInt(frame).putInt(marks.structureEnd).putInt(marks.shortStart).array()
        return CRC32().apply { update(bytes) }.value.toInt()
    }

    private companion object {
        const val RECORD = 12
    }
}
