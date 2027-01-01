package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import java.io.File
import java.io.IOException

/**
 * Leaves the state of this phone's node in the place, so that another phone can go
 * on from it.
 *
 * It happens once, at the newest height whose coins Bitcoin Core knows by their
 * hash ([KnownState]), because only there can the other phone find out by itself
 * that they are right. Core stops at that height, steps back the few blocks it went
 * too far, and its files are sent while it is not running.
 */
class StateSaver(
    private val known: List<KnownState>,
    private val marks: NodeMarks,
    private val node: File,
    private val core: () -> OfflineCore
) {
    /** Where Core should stop next, or null when nothing is left to save. */
    val stopAt: Long? get() = newest?.takeIf { it.height > marks.savedTo }?.height

    private val newest get() = known.maxByOrNull { it.height }

    enum class Outcome {
        SAVED,
        /** Told to stop. It continues where it was. */
        LATER,
        /** This height cannot be saved any more, or not in this place. The node goes on without it. */
        LEFT_OUT
    }

    /** The node must not be running. What went wrong with the place is thrown and can be tried again. */
    fun save(store: ManagedStore, keepGoing: () -> Boolean, step: (String) -> Unit, progress: (StateProgress) -> Unit): Outcome {
        val goal = known.firstOrNull { it.height == marks.saving } ?: return leaveOut()
        if (!marks.ready) try {
            step("Going back to block ${goal.height}")
            core().use {
                it.start(keepGoing)
                if (it.tip() < goal.height) {
                    // It ended for another reason before it was there.
                    marks.saving = null
                    return Outcome.LATER
                }
                if (!it.hashAt(goal.height).equals(goal.blockHash, ignoreCase = true)) return leaveOut()
                // Core can take back only what it still has the undo data of.
                if (it.tip() > goal.height + MOST_BACK) return leaveOut()
                it.stepBack(goal.height)?.let { block -> marks.steppedBack = block }
            }
            marks.ready = true
        } catch (_: OfflineCore.Interrupted) {
            return Outcome.LATER
        }
        val needed = stateFiles(node).sumOf { it.size }
        val there = store.objects()
        val sent = there.filterKeys { it.startsWith("state-%07d-".format(goal.height)) }.values.sum()
        store.freeBytes()?.let { if (it < needed - sent + SPARE) throw PlaceException(PlaceProblem.FULL, "There is no room for the state of the node") }
        step("Saving the state at block ${goal.height} for another phone")
        if (!StateWriter(node, store).trySave(goal.height, goal.blockHash, keepGoing, progress)) return Outcome.LATER
        if (goal.height !in StateReader(store).heights()) throw IOException("the saved state is not complete")
        // An older one is of no use any more and takes up as much room, and so do parts of an attempt that was given up.
        val list = StateReader(store).list(goal.height)
        val used = list.parts.mapIndexed { part, hash -> StateList.partName(goal.height, part, hash) } + StateList.listName(goal.height)
        for (name in store.objects().keys - used.toSet()) if (name.startsWith("state-")) store.delete(name)
        marks.savedTo = goal.height
        finish()
        return Outcome.SAVED
    }

    /** Goes on without a state at this height. */
    fun leaveOut(): Outcome {
        marks.savedTo = maxOf(marks.savedTo, marks.saving ?: 0)
        finish()
        return Outcome.LEFT_OUT
    }

    private fun finish() {
        marks.ready = false
        marks.saving = null
    }

    private companion object {
        const val MOST_BACK = 200L
        const val SPARE = 200_000_000L
    }
}
