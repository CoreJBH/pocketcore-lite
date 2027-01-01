package com.corejbh.pocketcorelite.archive

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * A part of the catalog as it lies beside the packs: where every block of the
 * packs [first] until [end] is, and the hash of every frame.
 */
internal class ArchiveList(val first: Int, val end: Int, val records: List<ByteArray>) {
    companion object {
        private val MAGIC = "PCALIST1".toByteArray()
        private const val HASH = 32

        fun name(first: Int) = "list-%06d.part".format(first)

        fun encode(first: Int, end: Int, records: List<ByteArray>): ByteArray {
            val size = records.firstOrNull()?.size ?: 0
            val body = ByteBuffer.allocate(MAGIC.size + 16 + records.size * size)
            body.put(MAGIC).putInt(first).putInt(end).putInt(records.size).putInt(size)
            records.forEach { body.put(it) }
            return body.array() + MessageDigest.getInstance("SHA-256").digest(body.array())
        }

        /** The hash finds a part that was cut off or went bad. It does not say who wrote it. */
        fun decode(bytes: ByteArray): ArchiveList {
            if (bytes.size < MAGIC.size + 16 + HASH) throw ArchiveFormatException("a part of the list is too short")
            val body = bytes.copyOf(bytes.size - HASH)
            if (!MessageDigest.getInstance("SHA-256").digest(body).contentEquals(bytes.copyOfRange(body.size, bytes.size))) {
                throw ArchiveFormatException("a part of the list is damaged")
            }
            val read = ByteBuffer.wrap(body)
            if (!ByteArray(MAGIC.size).also { read.get(it) }.contentEquals(MAGIC)) throw ArchiveFormatException("not a part of a list")
            val first = read.int
            val end = read.int
            val count = read.int
            val size = read.int
            if (first < 0 || end <= first || count < 0 || size <= 0 || read.remaining().toLong() != count.toLong() * size) {
                throw ArchiveFormatException("a part of the list does not add up")
            }
            return ArchiveList(first, end, List(count) { ByteArray(size).also { read.get(it) } })
        }
    }
}
