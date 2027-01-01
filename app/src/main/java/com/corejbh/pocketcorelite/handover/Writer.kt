package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.archive.send

/**
 * Who adds to an archive. Only one phone may, because two would write different
 * files under the same names.
 *
 * It stands in the archive's folder as the name of a small file with a number and
 * the phone that wrote it. The highest number counts, so a phone that takes over
 * leaves one with the next number, and the phone before it stops as soon as it
 * looks, which it does before every file it sends. [phone] is a random number
 * that this app made up. It says nothing about the phone.
 */
class Writer(private val phone: String) {
    init {
        require(phone.matches(Regex("[0-9a-f]{16}"))) { "not a phone's number" }
    }

    private data class Claim(val number: Int, val phone: String)

    private fun newest(names: Set<String>): Claim? = names.mapNotNull(NAME::matchEntire)
        .map { Claim(it.groupValues[1].toInt(), it.groupValues[2]) }.maxWithOrNull(compareBy({ it.number }, { it.phone }))

    /** False when another phone adds to this archive. True also when no phone does yet. */
    fun mayWrite(store: ManagedStore): Boolean = newest(store.names(PREFIX)).let { it == null || it.phone == phone }

    /** Throws when this phone must not send anything to [store]. The first phone to ask becomes the writer. */
    fun check(store: ManagedStore) {
        val newest = newest(store.names(PREFIX)) ?: return claim(store)
        if (newest.phone != phone) throw PlaceException(PlaceProblem.OTHER_PHONE, "Another phone goes on with this archive")
    }

    /** Makes this phone the one that adds to the archive from now on. */
    fun claim(store: ManagedStore) {
        val names = store.names(PREFIX)
        val newest = newest(names)
        if (newest?.phone == phone) return
        send(store, "writer-%06d-%s.claim".format((newest?.number ?: 0) + 1, phone), TEXT.size.toLong()) { TEXT.copyOfRange(it.toInt(), TEXT.size) }
        // Two phones can ask at the same moment. Both then see the same winner.
        if (!mayWrite(store)) throw PlaceException(PlaceProblem.OTHER_PHONE, "Another phone goes on with this archive")
    }

    private companion object {
        const val PREFIX = "writer-"
        val NAME = Regex("writer-([0-9]{6})-([0-9a-f]{16})\\.claim")
        val TEXT = "The phone named in this file adds to this archive. Others only read it.\n".toByteArray()
    }
}
