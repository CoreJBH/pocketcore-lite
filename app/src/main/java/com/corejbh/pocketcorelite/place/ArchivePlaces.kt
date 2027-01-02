package com.corejbh.pocketcorelite.place

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import com.corejbh.pocketcorelite.archive.ArchiveVault
import com.corejbh.pocketcorelite.archive.Choice
import com.corejbh.pocketcorelite.archive.CloudArchive
import com.corejbh.pocketcorelite.archive.DriveStore
import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.ManagedStore
import com.corejbh.pocketcorelite.archive.MoveProgress
import com.corejbh.pocketcorelite.archive.PhoneBudget
import com.corejbh.pocketcorelite.archive.PhoneHistory
import com.corejbh.pocketcorelite.archive.PhonePlan
import com.corejbh.pocketcorelite.archive.Place
import com.corejbh.pocketcorelite.archive.PlaceCheck
import com.corejbh.pocketcorelite.archive.PlaceCheckResult
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceKind
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.archive.PlaceStatus
import com.corejbh.pocketcorelite.archive.UrlHttp
import com.corejbh.pocketcorelite.bitcoind.NodeController
import com.corejbh.pocketcorelite.handover.StateProgress
import com.corejbh.pocketcorelite.handover.StateTaker
import com.corejbh.pocketcorelite.handover.Writer
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

data class PlacesState(
    val status: PlaceStatus? = null,
    val target: Place? = null,
    val previous: List<Place> = emptyList(),
    val move: MoveProgress? = null,
    val moving: Boolean = false,
    /** What is being done right now, or null when nothing is. */
    val busy: String? = null,
    val message: String? = null,
    val error: String? = null,
    val check: PlaceCheckResult? = null,
    val phoneFreeBytes: Long? = null,
    /** What other phones left in this place, or null when nobody looked yet. */
    val others: List<OtherArchive>? = null,
    /** How far a state is that is being fetched, and what is done with it. */
    val taking: StateProgress? = null,
    /** Another phone adds to this phone's archive now. */
    val lost: Boolean = false,
    /** Google's page for the owner's consent, waiting to be opened. */
    val consent: Consent? = null,
    val history: PhoneHistory = PhoneHistory.WEEK,
    val limitBytes: Long = PhoneBudget.LIMITS.first(),
    /** What stays free in Google Drive, whatever the archive needs. */
    val driveReserve: Long = DRIVE_RESERVES[1]
)

/** What an owner can choose to keep free in Google Drive, which holds photos and mail as well. */
val DRIVE_RESERVES = listOf(5_000_000_000, 20_000_000_000, 50_000_000_000)

/** An archive of another phone. [offer] is the state of its node that this phone can check and use, or null when there is none yet. */
class OtherArchive(val folder: String, val offer: StateTaker.Offer?)

class Consent(val account: String, val page: PendingIntent)

/**
 * The chosen place of this app's archive, for the screen and for the node.
 *
 * There is one [CloudArchive] for the folder, and this object owns it. The node
 * appends to the one it gets from [openForNode], and a copy to another place that
 * is made meanwhile sees what was appended.
 */
object ArchivePlaces {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val _state = MutableStateFlow(PlacesState())
    val state: StateFlow<PlacesState> = _state.asStateFlow()

    private lateinit var context: Context
    lateinit var directory: File
        private set
    lateinit var vault: ArchiveVault
        private set
    private var archive: CloudArchive? = null

    @Volatile
    private var stopMoving = false

    /** Just picked and not looked at yet, so that the work before it does not give the permission back. */
    @Volatile
    private var picked: String? = null

    @Synchronized
    fun attach(anyContext: Context) {
        if (::context.isInitialized) return
        context = anyContext.applicationContext
        directory = File(context.filesDir, "node")
        vault = ArchiveVault(directory, { _state.value.driveReserve }, ::open)
        readBudget()
    }

    /**
     * Reads the archive from the disk again and returns it. Waits for what the
     * screen is doing, because a copy to another place holds the old object.
     */
    suspend fun openForNode(): CloudArchive = withContext(serial) {
        archive = null
        vault.reopen()
        archive()
    }

    /** The place itself, for the state of the node. It is not the archive's own connection, so neither waits for the other. */
    fun storeForState(): ManagedStore = open(vault.current ?: throw PlaceException(PlaceProblem.MISSING, "No place has been chosen yet"), vault.folder, "-state")

    fun size(bytes: Long): String = formatSize(bytes)

    /** A number this app made up, so that two phones can tell which of them adds to an archive. */
    private val writer by lazy {
        val kept = preferences.getString("phone", null) ?: ByteArray(8).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
            .also { preferences.edit().putString("phone", it).commit() }
        Writer(kept)
    }

    val hasPlace: Boolean get() = vault.current != null

    private fun archive(): CloudArchive = archive ?: CloudArchive(File(directory, "archive"), vault, mayAdd = ::mayAdd).also { archive = it }

    /** Before every file. The phone that took an archive over tells the one before it here. */
    private fun mayAdd() = vault.inPlace {
        if (NodeController.marks.addNext) {
            writer.claim(it)
            NodeController.marks.addNext = false
        }
        writer.check(it)
    }

    private fun open(place: Place, folder: String): ManagedStore = open(place, folder, "")

    /** Two stores that send at the same time each need an own list of their unfinished uploads, hence [use]. */
    private fun open(place: Place, folder: String, use: String): ManagedStore = when (place.kind) {
        PlaceKind.PHONE -> FolderStore(File(context.filesDir, "places/$folder"))
        PlaceKind.FOLDER -> SafStore(context.contentResolver, Uri.parse(place.address), folder)
        PlaceKind.DRIVE -> DriveStore(
            UrlHttp(), GoogleAccess(context, place.address), folder,
            // Uploads in progress belong to one account.
            File(context.filesDir, "drive-${Integer.toHexString(place.address.hashCode())}$use.uploads")
        )
    }

    // ---------------------------------------------------------------- actions

    /**
     * Runs things one after another and turns a failure into a sentence. With
     * [quiet] the sentence on the screen stays unless there is a new one.
     */
    private fun run(what: String, quiet: Boolean = false, block: suspend () -> String?) {
        _state.update { if (quiet) it.copy(busy = what) else it.copy(busy = what, message = null, error = null) }
        scope.launch {
            _state.update { it.copy(busy = what) }
            var message: String? = null
            var error: String? = null
            try {
                message = block()
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (failure: Exception) {
                error = explain(failure)
            }
            val status = runCatching { vault.status(archive()) }.getOrNull()
            releaseUnusedFolders()
            val lost = if (status?.usable == true) runCatching { vault.inPlace { !writer.mayWrite(it) } }.getOrDefault(false) else _state.value.lost
            _state.update {
                it.copy(
                    busy = null, message = message ?: it.message, error = error ?: it.error, status = status,
                    target = vault.target, previous = vault.previous, moving = false, taking = null, lost = lost,
                    phoneFreeBytes = context.filesDir.usableSpace
                )
            }
        }
    }

    private fun explain(failure: Exception): String {
        val text = failure.message ?: "Something went wrong"
        val advice = (failure as? PlaceException)?.problem?.let(::adviceFor)?.ifEmpty { null }
        return if (advice == null) text else "$text. $advice"
    }

    fun complain(text: String) = _state.update { it.copy(error = text) }

    fun refresh() = run("Looking", quiet = true) {
        vault.reopen()
        null
    }

    fun choosePhone() = choose(Place(PlaceKind.PHONE, "app", "This phone, inside the app"))

    /** Takes a folder that the owner picked in Android's folder picker. */
    fun chooseFolder(tree: Uri) {
        picked = tree.toString()
        try {
            val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(tree, both)
        } catch (error: SecurityException) {
            _state.update { it.copy(error = "This folder cannot be used after the app is closed. Pick another one.") }
            return
        }
        run("Testing the place") {
            try {
                use(Place(PlaceKind.FOLDER, tree.toString(), label(tree)))
            } finally {
                if (picked == tree.toString()) picked = null
            }
        }
    }

    private fun label(tree: Uri): String {
        val path = DocumentsContract.getTreeDocumentId(tree)
        val volume = SafStore.volume(tree) ?: return path.substringAfterLast('/').substringAfterLast(':').ifEmpty { "Picked folder" }
        val name = if (volume == "primary") "Phone storage" else {
            val manager = context.getSystemService(StorageManager::class.java)
            manager.storageVolumes.firstOrNull { it.uuid.equals(volume, ignoreCase = true) }?.getDescription(context) ?: "Disk $volume"
        }
        return path.substringAfter(':').let { if (it.isEmpty()) name else "$name / $it" }
    }

    private fun choose(place: Place) = run("Testing the place") { use(place) }

    private fun use(place: Place): String = when (val choice = vault.choose(place, archive())) {
        Choice.InUse -> "The archive is kept here from now on: ${place.label}"
        is Choice.NeedsMove -> "${place.label} works. Copy ${formatSize(choice.bytes)} there to use it."
    }

    fun move() {
        stopMoving = false
        run("Copying the archive") {
            _state.update { it.copy(moving = true) }
            val finished = vault.move(archive(), { !stopMoving }) { progress -> _state.update { it.copy(move = progress) } }
            if (finished) "The archive was copied and checked. The old copy is still there." else "Stopped. It continues where it was."
        }
    }

    /** Takes effect after the file that is being copied. */
    fun stopMoving() {
        stopMoving = true
    }

    fun cancelMove() = run("Cancelling") {
        vault.cancelMove()
        "The archive stays where it is. Files that were already copied were not deleted."
    }

    fun clearPrevious(place: Place) = run("Deleting the old copy") {
        "Freed ${formatSize(vault.clearPrevious(place, archive()))}"
    }

    // --------------------------------------------------------- from another phone

    private val taker by lazy { StateTaker(NodeController.knownStates, NodeController.marks, directory, File(context.filesDir, "node.incoming"), NodeController::offlineCore) }

    @Volatile
    private var stopTaking = false

    /** Looks for archives that another phone made in this place. */
    fun lookForOthers() = run("Looking for archives") {
        val place = vault.current ?: throw IOException("No place has been chosen yet")
        val folders = when (val store = open(place, vault.folder, "-other")) {
            is DriveStore -> store.archives()
            is SafStore -> store.archives()
            else -> emptyList()
        }
        val others = (folders - vault.folder).map { OtherArchive(it, taker.offer(open(place, it, "-other"))) }
        _state.update { it.copy(others = others) }
        if (others.isEmpty()) "No other phone has an archive in this place" else null
    }

    /**
     * Fetches the state of another phone's node, has Bitcoin Core check it, and only
     * then puts it where this phone's node was. With [adds] this phone also goes on
     * with the archive, and the other one stops.
     */
    fun takeOver(other: OtherArchive, adds: Boolean) {
        stopTaking = false
        run("Stopping the node") {
            val offer = requireNotNull(other.offer)
            val place = vault.current ?: throw IOException("No place has been chosen yet")
            if (vault.target != null) throw IOException("Finish or cancel the move of the archive first")
            _state.update { it.copy(taking = StateProgress(0, offer.bytes)) }
            val store = open(place, other.folder, "-other")
            val outcome = NodeController.whileStopped {
                runInterruptible {
                    taker.take(store, other.folder, adds, offer.height, { !stopTaking }, { step -> _state.update { it.copy(busy = step) } }) { progress ->
                        _state.update { it.copy(taking = progress) }
                    }
                }.also { if (it == StateTaker.Outcome.Taken) finishTaking() }
            }
            when (outcome) {
                StateTaker.Outcome.Taken -> {
                    _state.update { it.copy(others = null) }
                    // The other phone stops as soon as it looks. Without a connection this is done before the first file is sent.
                    if (adds) runCatching { mayAdd() }
                    "Bitcoin Core checked it, and it is right. Press START on the NODE tab to go on from block ${offer.height}."
                }
                StateTaker.Outcome.Stopped -> "Stopped. It continues where it was."
                is StateTaker.Outcome.Refused -> throw IOException("It was not used and was deleted from this phone: ${outcome.problem}")
            }
        }
    }

    /** Takes effect after the piece that is being fetched. */
    fun stopTaking() {
        stopTaking = true
    }

    /** Also after the app was closed in between. Called while the node does not run. */
    internal suspend fun finishTaking() {
        val marks = NodeController.marks
        val folder = marks.takenFrom ?: return
        taker.finish()
        vault.adopt(folder)
        archive = null
        NodeController.setFollows(!marks.takenToAdd)
        marks.addNext = marks.takenToAdd
        marks.takenFrom = null
    }

    /** Whether copies of what stays on the phone may lie in the place as well. */
    fun hasRoomForCopies(): Boolean = vault.hasRoomForCopies()

    /** Names and sizes of the files in the chosen place. */
    fun sizesInPlace(): Map<String, Long> = vault.inPlace { it.objects() }

    /** Blocks are missing in the place, and the owner goes on without them. */
    fun goOnWithGaps() {
        NodeController.marks.goesOnWithGaps = true
    }

    /**
     * Begins a new archive at the first block, in a folder of its own. The old folder
     * and everything in it stay in the place; only this phone forgets them.
     */
    fun startOver() = run("Stopping the node") {
        NodeController.whileStopped {
            _state.update { it.copy(busy = "Clearing this phone") }
            NodeController.marks.startingOver = vault.newFolder()
            finishStartingOver()
        }
        NodeController.start()
        "The node begins at the first block, and the archive in a new folder. The old folder was not touched."
    }

    /** Also after the app was closed in between. Called while the node does not run. */
    internal suspend fun finishStartingOver() {
        val marks = NodeController.marks
        val folder = marks.startingOver ?: return
        for (name in StateTaker.DIRECTORIES + StateTaker.PROPERTIES) {
            val old = File(directory, name)
            if (old.exists() && !old.deleteRecursively()) throw IOException("cannot clear $name")
        }
        // An upload that was not finished would go on in the old folder, under the name of a new file.
        context.filesDir.listFiles { file -> file.name.startsWith("drive-") && file.name.endsWith(".uploads") }?.forEach { it.delete() }
        vault.startOver(folder)
        archive = null
        marks.saving = null
        marks.savedTo = 0
        marks.ready = false
        marks.steppedBack = null
        marks.addNext = false
        marks.goesOnWithGaps = false
        NodeController.forgetArchive()
        marks.startingOver = null
    }

    /** Another phone has this archive now. The node here goes on without adding to it. */
    fun onlyUse() = run("Changing") {
        NodeController.setFollows(true)
        NodeController.applySettingsAndMaybeRestart()
        "The node here goes on and keeps only its newest blocks."
    }

    /** Sends 960 real blocks to the chosen place and rebuilds them from there. */
    fun check() = run("Testing with real blocks") {
        _state.update { it.copy(check = null) }
        val place = vault.current ?: throw IOException("No place has been chosen yet")
        val result = context.assets.open(SAMPLE).use { sample ->
            PlaceCheck.run(sample, File(context.cacheDir, "place-check"), open(place, vault.folder)) { step ->
                _state.update { it.copy(busy = step) }
            }
        }
        _state.update { it.copy(check = result) }
        null
    }

    private fun releaseUnusedFolders() {
        // In this order, so that a folder picked meanwhile is either not in the list or known to be in use.
        val grants = context.contentResolver.persistedUriPermissions
        val used = (listOfNotNull(vault.current, vault.target) + vault.previous).map { it.address }.toSet() + setOfNotNull(picked)
        for (grant in grants) {
            if (grant.uri.toString() in used) continue
            val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { context.contentResolver.releasePersistableUriPermission(grant.uri, flags) }
        }
    }

    // ----------------------------------------------------------- Google Drive

    /**
     * Asks Google for access with an account of this phone. Google either agrees
     * at once, because the owner did so before, or wants to show its page, which
     * the screen then opens from [PlacesState.consent].
     */
    fun connectDrive(account: String) = run("Asking Google") {
        val consent = GoogleAccess(context, account).ask()
        if (consent == null) connected(account) else {
            _state.update { it.copy(consent = Consent(account, consent)) }
            null
        }
    }

    /** The screen has opened Google's page. */
    fun consentShown() = _state.update { it.copy(consent = null) }

    /** What came back from Google's page. */
    fun consentGiven(account: String, answer: Intent?) = run("Asking Google") {
        GoogleAccess(context, account).finish(answer)
        connected(account)
    }

    private fun connected(account: String): String {
        vault.reopen()
        // The same account again: everything is where it was.
        if (vault.current?.kind == PlaceKind.DRIVE && vault.current?.address == account) return "Google Drive is connected again"
        if (vault.previous.any { it.kind == PlaceKind.DRIVE && it.address == account }) return "Google Drive is connected again"
        return use(Place(PlaceKind.DRIVE, account, "Google Drive, $account"))
    }

    // ------------------------------------------------------------ this phone

    private val preferences by lazy { context.getSharedPreferences("archive-phone", Context.MODE_PRIVATE) }

    private fun readBudget() {
        val history = PhoneHistory.entries.firstOrNull { it.name == preferences.getString("history", null) } ?: PhoneHistory.WEEK
        val limit = preferences.getLong("limit", 0).takeIf { it in PhoneBudget.LIMITS } ?: PhoneBudget.LIMITS.first()
        val reserve = preferences.getLong("drive-reserve", 0).takeIf { it in DRIVE_RESERVES } ?: DRIVE_RESERVES[1]
        _state.update { it.copy(history = history, limitBytes = limit, driveReserve = reserve) }
    }

    fun chooseDriveReserve(bytes: Long) {
        require(bytes in DRIVE_RESERVES)
        preferences.edit().putLong("drive-reserve", bytes).apply()
        _state.update { it.copy(driveReserve = bytes) }
    }

    /** What a node gives to its [com.corejbh.pocketcorelite.archive.PhoneStorage]. */
    fun plan(): PhonePlan = _state.value.let { PhoneBudget.plan(it.history, it.limitBytes) }

    /** How much recent history stays on the phone. A month raises the limit when it would not fit below it. */
    fun chooseHistory(history: PhoneHistory) =
        keep(history, if (history == PhoneHistory.MONTH) PhoneBudget.LIMITS.first { it >= maxOf(_state.value.limitBytes, PhoneBudget.most(history)) } else _state.value.limitBytes)

    fun chooseLimit(bytes: Long) = keep(_state.value.history, bytes)

    private fun keep(history: PhoneHistory, limit: Long) {
        require(limit in PhoneBudget.LIMITS)
        preferences.edit().putString("history", history.name).putLong("limit", limit).apply()
        _state.update { it.copy(history = history, limitBytes = limit) }
    }

    private const val SAMPLE = "blocks/mainnet-first-1000.packed"
}

/** Sizes as Android's own settings show them, in steps of 1,000, so that a limit of 10 GB reads as 10 GB. */
internal fun formatSize(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    var value = bytes / 1000.0
    var unit = 0
    while (value >= 999.5 && unit < 3) {
        value /= 1000
        unit++
    }
    return String.format(Locale.US, if (value >= 99.95) "%.0f %s" else "%.1f %s", value, listOf("KB", "MB", "GB", "TB")[unit])
}

/** What the owner can do about it, or an empty text. */
internal fun adviceFor(problem: PlaceProblem): String = when (problem) {
    PlaceProblem.MISSING -> "Plug the disk in again. Nothing was lost."
    PlaceProblem.NO_ACCESS -> "Pick the folder once more to allow access. Nothing was lost."
    PlaceProblem.FULL -> "Make room there or pick another place. What is not stored yet stays on the phone."
    PlaceProblem.OFFLINE -> "Try again when there is a connection. Nothing was lost."
    PlaceProblem.SIGN_IN -> "Nothing was lost."
    PlaceProblem.UNSUITABLE -> "Pick another place."
    PlaceProblem.OTHER_PHONE -> "This phone adds nothing to it any more. Nothing was lost."
    else -> ""
}
