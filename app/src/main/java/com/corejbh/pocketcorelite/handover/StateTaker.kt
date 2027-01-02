package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import java.io.File
import java.io.IOException

/**
 * Fetches the state another phone left in the place and puts it in the place of
 * this phone's node, but only after Core has found out that it is right.
 *
 * Until then it lies in [incoming], a folder nothing else looks at. There is no way
 * past the check: what does not pass is deleted.
 */
class StateTaker(
    private val known: List<KnownState>,
    private val marks: NodeMarks,
    /** The node's own folder. */
    private val node: File,
    private val incoming: File,
    private val core: (data: File) -> OfflineCore
) {
    class Offer(val height: Long, val bytes: Long)

    sealed interface Outcome {
        data object Taken : Outcome
        /** Told to stop. What was fetched stays and need not be fetched again. */
        data object Stopped : Outcome
        /** It is not right, and it was deleted from this phone. */
        class Refused(val problem: String) : Outcome
    }

    /** The newest complete state in [store] that this Core can check, or null. */
    fun offer(store: ManagedStore): Offer? {
        val reader = StateReader(store)
        return reader.heights().firstOrNull { height -> known.any { it.height == height } }?.let { Offer(it, reader.list(it).bytes) }
    }

    /** The node must not be running. What goes wrong on the way is thrown and can be tried again. */
    fun take(
        store: ManagedStore, folder: String, adds: Boolean, height: Long, keepGoing: () -> Boolean, step: (String) -> Unit, progress: (StateProgress) -> Unit
    ): Outcome {
        val goal = known.first { it.height == height }
        val reader = StateReader(store)
        val list = try {
            reader.list(height)
        } catch (error: ArchiveFormatException) {
            return refuse(error.message.orEmpty())
        }
        require(incoming.isDirectory || incoming.mkdirs()) { "cannot create $incoming" }
        val here = incoming.walk().filter { it.isFile }.sumOf { it.length() }
        if (incoming.usableSpace < list.bytes - here + SPARE) throw IOException("This phone has too little room: ${list.bytes / 1_000_000_000 + 2} GB are needed")
        step("Fetching the state at block $height")
        try {
            if (!reader.restore(list, incoming, keepGoing, progress)) return Outcome.Stopped
        } catch (error: PlaceException) {
            if (error.problem == PlaceProblem.DAMAGED) return refuse(error.message.orEmpty())
            throw error
        }
        step("Bitcoin Core checks every coin in it")
        val checker = core(File(incoming, "data"))
        val problem = try {
            checker.use {
                it.start(keepGoing)
                StateCheck.problem(goal, it).also { problem -> if (problem == null) it.takeUpAll() }
            }
        } catch (_: OfflineCore.Interrupted) {
            return Outcome.Stopped
        } catch (error: IOException) {
            error.message ?: "Bitcoin Core does not open it"
        }
        if (problem != null) return refuse(problem)
        step("Putting it in place")
        // From here on it is this phone's node, also when the phone is switched off in between.
        DIRECTORIES.forEach { File(incoming, it).mkdirs() }
        File(incoming, PROPERTIES).createNewFile()
        marks.takenToAdd = adds
        // The place has this state already.
        marks.savedTo = height
        marks.steppedBack = null
        marks.takenFrom = folder
        finish()
        return Outcome.Taken
    }

    private fun refuse(problem: String): Outcome {
        incoming.deleteRecursively()
        return Outcome.Refused(problem)
    }

    /** Puts a checked state in place. Repeated after the phone was switched off on the way, it ends the same. */
    fun finish() {
        if (marks.takenFrom == null) return
        for (name in DIRECTORIES + PROPERTIES) {
            val new = File(incoming, name)
            if (!new.exists()) continue
            val old = File(node, name)
            if (old.exists() && !old.deleteRecursively()) throw IOException("cannot replace $name")
            if (!new.renameTo(old)) throw IOException("cannot move $name")
        }
        incoming.deleteRecursively()
    }

    internal companion object {
        /** All that a node and its archive have on the phone, apart from what the owner chose. */
        val DIRECTORIES = listOf("data", "archive", "parents")
        const val PROPERTIES = "archiver.properties"
        const val SPARE = 2_000_000_000L
    }
}
