package com.corejbh.pocketcorelite.handover

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/**
 * What this phone is doing with a state, beside the files it is about. It is on
 * the disk before the work begins, so a phone that was switched off in between
 * goes on with it and never uses a state that was not checked.
 */
class NodeMarks(directory: File) {
    private val file = File(directory, "handover.properties")
    private val saved = Properties().also { if (file.isFile) file.inputStream().use(it::load) }

    /** The node stands at this height and waits until its state is in the place. */
    var saving: Long? by Mark("saving", "", String::toLongOrNull)
    /** Newest height whose state this phone has saved or given up saving. */
    var savedTo: Long by Mark("saved-to", "0", String::toLong)
    /** Core has stepped back to [saving] and has not run since. */
    var ready: Boolean by Mark("ready", "false", String::toBoolean)
    /** Core was told to take back this block. It holds it for bad until it is told otherwise. */
    var steppedBack: String? by Mark("stepped-back", "") { it.ifEmpty { null } }
    /** The archive's folder a checked state came from, until this phone's node is the one from there. */
    var takenFrom: String? by Mark("taken-from", "") { it.ifEmpty { null } }

    /** Whether this phone also goes on with the archive it took over. */
    var takenToAdd: Boolean by Mark("taken-to-add", "false", String::toBoolean)

    /** This phone has still to say in the place that it adds to the archive from now on. */
    var addNext: Boolean by Mark("add-next", "false", String::toBoolean)

    /** Blocks are missing in the archive's place. The owner knows and goes on without them. */
    var goesOnWithGaps: Boolean by Mark("goes-on-with-gaps", "false", String::toBoolean)

    /** The folder of the new archive, while the old one is being cleared from this phone. */
    var startingOver: String? by Mark("starting-over", "") { it.ifEmpty { null } }

    private inner class Mark<T>(private val name: String, private val empty: String, private val read: (String) -> T) {
        operator fun getValue(owner: Any?, property: Any?): T = synchronized(saved) { read(saved.getProperty(name, empty)) }
        operator fun setValue(owner: Any?, property: Any?, value: T) = synchronized(saved) {
            saved.setProperty(name, value?.toString().orEmpty())
            val temporary = File(file.path + ".tmp")
            FileOutputStream(temporary).use {
                saved.store(it, null)
                it.fd.sync()
            }
            check(temporary.renameTo(file)) { "cannot write $file" }
        }
    }
}
