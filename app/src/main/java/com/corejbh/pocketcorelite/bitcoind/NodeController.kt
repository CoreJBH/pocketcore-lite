package com.corejbh.pocketcorelite.bitcoind

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.corejbh.pocketcorelite.chain.ArchiveRunner
import com.corejbh.pocketcorelite.chain.ArchiverPlan
import com.corejbh.pocketcorelite.chain.ArchiverState
import com.corejbh.pocketcorelite.chain.ChainArchiver
import com.corejbh.pocketcorelite.chain.CoreBlockFiles
import com.corejbh.pocketcorelite.chain.Hold
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.handover.KnownState
import com.corejbh.pocketcorelite.handover.NodeMarks
import com.corejbh.pocketcorelite.handover.OfflineCore
import com.corejbh.pocketcorelite.handover.StateSaver
import com.corejbh.pocketcorelite.place.ArchivePlaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class NodeStatus { STOPPED, WAITING, STARTING, RUNNING, STOPPING, ERROR }

/**
 * Whether the RPC credentials may be handed to a socket with owner [owner].
 *
 * Fail-closed, and the single place the rule is written down: only the listener
 * the daemon of this app itself holds receives them. [SocketOwner.FOREIGN] is
 * another process, [SocketOwner.NOT_LISTENING] cannot reach the daemon anyway,
 * and [SocketOwner.UNKNOWN] - a /proc entry that could not be read - leaves the
 * owner unproven, which is not a reason to hand out a password.
 */
internal fun credentialsAllowed(owner: SocketOwner): Boolean = owner == SocketOwner.OURS

/**
 * Whether an RPC request may be sent at all, before it is even built.
 *
 * Fail-closed like [credentialsAllowed], and for the same reason: the credential
 * pair exists only inside this process, so the only endpoint that may see it is
 * a listening socket this app proved is its own daemon's ([listenerVerified])
 * while that daemon is alive. [NodeStatus.RUNNING] is reached by the poll loop
 * only after that proof, so a state that is still starting, stopping, waiting or
 * failed has no client: work asked for in those states is refused rather than
 * queued against a port that could be somebody else's.
 */
internal fun clientAllowed(
    status: NodeStatus,
    listenerVerified: Boolean,
    alive: Boolean
): Boolean = status == NodeStatus.RUNNING && listenerVerified && alive

/**
 * Whether a closed gate may describe the node as WAITING.
 *
 * WAITING means "meant to be running, held back by the Wi-Fi / charger gate".
 * A node the user stopped (nothing alive, [shouldRun] false) stays STOPPED
 * when a settings edit or an environment change re-evaluates the policy - the
 * fifth review found a STOPPED node turning WAITING just because the settings
 * were edited while the phone was off Wi-Fi.
 */
internal fun gateMayWait(nodeAlive: Boolean, shouldRun: Boolean): Boolean =
    nodeAlive || shouldRun

/**
 * The START NOW bypass after a gate check.
 *
 * START NOW (`force`) starts the node although the Wi-Fi / charger gate is
 * closed; that is the point of it. The flag is not the setting, though: once
 * the real condition is met there is nothing left to bypass, and keeping the
 * flag would silently disable the gate for the rest of the run - the sixth
 * review found the node staying off Wi-Fi after a manual start because the
 * override was never dropped.
 */
internal fun forceOverrideAfterGate(forceOverride: Boolean, gateOpen: Boolean): Boolean =
    forceOverride && !gateOpen

/**
 * The state a transient RPC failure leaves behind.
 *
 * A reply that never came ([RpcCode.TRANSPORT]) or a "still loading" answer
 * ([RpcCode.IN_WARMUP]) says nothing about the daemon: a phone busy with the
 * chainstate misses one poll's timeout while the node is perfectly healthy.
 * Only the steps before RUNNING may be described as a warm-up, so a single slow
 * answer cannot walk a RUNNING node back to STARTING (the sixth review's
 * finding). A node before RUNNING keeps the existing behaviour: within the
 * startup grace the failure is the warm-up, after it the status stays as it is
 * and only the detail line changes.
 */
internal fun statusAfterTransientRpcFailure(status: NodeStatus, withinStartupGrace: Boolean): NodeStatus =
    when {
        status == NodeStatus.RUNNING -> NodeStatus.RUNNING
        withinStartupGrace -> NodeStatus.STARTING
        else -> status
    }

/**
 * The sentence the NODE tab shows when the foreground service could not be
 * started (versionCode 22).
 *
 * The foreground service is what keeps the daemon alive while the screen is
 * off; without it Android may reclaim the process and the node stops without
 * anyone having touched it. The refusal used to be a log line only, so the app
 * looked protected while it was not. The exception is named in the text on
 * purpose: it is what tells a later reader whether the start was refused for
 * background execution (`ForegroundServiceStartNotAllowedException`, Android
 * 12 and newer) or for a service that could not be created at all.
 */
internal fun serviceErrorMessage(error: Throwable): String {
    val reason = error.message?.takeIf { it.isNotBlank() } ?: "no reason was given"
    return "Android did not start the service that keeps the node running " +
        "(${error.javaClass.simpleName}: $reason). The node can be stopped while this app is " +
        "in the background: keep PocketCore Archive open, allow its notifications, then press START again."
}

/**
 * Whether a node in [status] is one the foreground service belongs to.
 *
 * STARTING and RUNNING are a daemon that must not be reclaimed while the screen
 * is off, and WAITING is a node the user asked for that the Wi-Fi / charger gate
 * is holding back - all three are states the ongoing card explains. A node that
 * was stopped, is being stopped or has failed has nothing to keep alive and no
 * card to show (versionCode 25).
 */
internal fun serviceShouldBeRunning(status: NodeStatus): Boolean = when (status) {
    NodeStatus.STARTING, NodeStatus.RUNNING, NodeStatus.WAITING -> true
    NodeStatus.STOPPED, NodeStatus.STOPPING, NodeStatus.ERROR -> false
}

/** How far the archive is, for the screens and the notification. */
data class ArchiveProgress(
    val running: Boolean = false,
    val state: ArchiverState? = null,
    /** What went wrong last. The archiver tries again by itself. */
    val failure: String? = null
) {
    /** Why no new blocks are asked for just now, and with them no peers. Null when they are. */
    val pause: String?
        get() = when {
            !running -> null
            state?.hold == Hold.BEHIND ->
                "New blocks are paused, and the peers with them, until the blocks on the phone have reached the archive. They go on by themselves." +
                    String.format(Locale.US, " Now at block %,d of %,d.", state.archived, state.tip)
            state?.hold == Hold.PLACE ->
                "New blocks are paused, and the peers with them, until the archive's place can be reached again. It is tried again by itself."
            state?.hold == Hold.LIMIT ->
                "New blocks are paused, and the peers with them, because the phone's limit is reached. Raise it in ARCHIVE LOCATION to go on."
            else -> null
        }
}

data class NodeUiState(
    val status: NodeStatus = NodeStatus.STOPPED,
    val detail: String? = null,
    val config: NodeSettingsState = NodeSettingsState(),
    val blockchain: BlockchainInfo? = null,
    /** Header progress from debug.log while RPC still reports headers = 0. */
    val headerSync: HeaderSync? = null,
    val network: NetworkInfo? = null,
    val mempool: MempoolInfo? = null,
    val peers: List<PeerInfo> = emptyList(),
    val chainStates: List<ChainStateInfo> = emptyList(),
    val uptimeSeconds: Long? = null,
    val binaryVersion: String = "",
    val rpcReachable: Boolean = false,
    val pid: Int? = null,
    val lastUpdated: Long = 0L,
    val message: String? = null,
    val networkLabel: String = "",
    /** Port actually handed to bitcoind; 0 means "the network default". */
    val effectiveRpcPort: Int = 0,
    val effectiveP2pPort: Int = 0,
    /** Set when a port was moved because something else held it. */
    val portNote: String? = null,
    /**
     * Set when the foreground service could not be started: the node then runs
     * without the thing that keeps Android from reclaiming it (versionCode 22).
     * Cleared by a start that works and by a stop.
     */
    val serviceError: String? = null,
    /**
     * What the NODE tab's pulse card draws: this daemon's own P2P traffic and
     * its message log (see [PulseEngine]). Empty until the node runs.
     */
    val pulse: LivePulse = LivePulse(),

    /**
     * The phone's temperature and what the thermal guard is doing about it
     * ([ThermalGuard]). Read by the NODE tab, the SETTINGS card and the
     * foreground notification.
     */
    val thermal: ThermalStatus = ThermalStatus()
) {
    val blocks: Long get() = blockchain?.blocks ?: 0L
    val headers: Long get() = blockchain?.headers ?: 0L
    val progress: Double get() = blockchain?.verificationProgress ?: 0.0
    val isRunning: Boolean get() = status == NodeStatus.RUNNING
    val isSyncing: Boolean get() = blockchain?.initialBlockDownload == true || status == NodeStatus.STARTING
    val snapshotActive: Boolean get() = chainStates.any { it.snapshot }
    val messageId: Long get() = lastUpdated

    /** True while the thermal guard is holding the network off or duty cycling it. */
    val thermalActive: Boolean get() = thermal.enabled && thermal.state.phase != ThermalPhase.NORMAL
    val rpcPort: Int get() = if (effectiveRpcPort > 0) effectiveRpcPort else config.network.rpcPort
    val p2pPort: Int get() = if (effectiveP2pPort > 0) effectiveP2pPort else config.network.p2pPort
    val customRpcPort: Boolean get() = rpcPort != config.network.rpcPort
}

/**
 * Single owner of the node: process lifecycle, RPC polling, port selection,
 * snapshot loading and the Wi-Fi / charging policy. The UI and the foreground
 * service both read [state] and call the functions here.
 */
object NodeController {

    private const val TAG = "PocketCoreArchive"

    private const val ARCHIVER_END_SECONDS = 60L
    private const val EXIT_WAIT_SECONDS = 180L
    private const val RAN_WELL_MS = 10 * 60_000L
    private const val MOST_RESTARTS = 3
    private const val FOLLOWER_PRUNE_MB = 2_000
    private const val MOST_SAVING_FAILURES = 8
    private const val RECONSIDER_TIMEOUT_MS = 10 * 60_000

    /** HTTP status Core answers when the credentials are not accepted. */
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_FORBIDDEN = 403

    private const val STARTUP_GRACE_MS = 120_000L

    /** debug.log is read for header progress at most this often. */
    private const val HEADER_LOG_INTERVAL_MS = 4_000L

    /** One pulse sample a second while the NODE tab is on screen. */
    private const val PULSE_INTERVAL_MS = 1_000L

    /** One sample every few seconds while that tab is not: enough to keep a shape. */
    private const val PULSE_BACKGROUND_INTERVAL_MS = 5_000L

    /** A step that took longer than its interval still yields to the next one. */
    private const val MIN_PULSE_DELAY_MS = 50L

    /**
     * The log categories the pulse card reads: one line per P2P message, and one
     * per transaction Core accepts. Both are off by default in Core 32.1.
     */
    private val PULSE_LOG_CATEGORIES = listOf("net", "mempool")

    /** How long a failed log-category change waits before it is asked again. */
    private const val PULSE_LOG_RETRY_MS = 15_000L

    /** Tail of debug.log searched for the newest header progress line. */
    private const val HEADER_LOG_LINES = 80

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    /** One RPC poll pass at a time (see [RefreshGate]). */
    private val refreshGate = RefreshGate()
    /**
     * Coalesces the connectivity callbacks that trigger a policy pass (see
     * [EnvironmentGate]).
     */
    private val environmentGate = EnvironmentGate()
    private val portResolver = PortResolver.live()

    /**
     * Completed once [NodeSettings.load] has read the stored settings.
     *
     * Every action that reads the settings waits on it first: until the read is
     * done the flow still holds the defaults, and a START built from those would
     * run the wrong network or the wrong policy. The read itself runs on
     * [Dispatchers.IO] (see [init]), which is what keeps the Keystore and the
     * preference file off the main thread.
     */
    private val settingsReady = CompletableDeferred<Unit>()

    private suspend fun awaitSettings() {
        if (!settings.loaded) settingsReady.await()
    }

    private lateinit var appContext: Context
    private lateinit var node: BitcoindNode
    lateinit var settings: NodeSettings
        private set

    private val _state = MutableStateFlow(NodeUiState())
    val state: StateFlow<NodeUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    /**
     * The one-second sampler behind the NODE tab's pulse card.
     *
     * It is separate from [pollJob] on purpose: the status cards change every
     * couple of seconds and the pulse is a pulse, so the two loops have
     * different cadences and neither should slow the other down.
     */
    private var pulseJob: Job? = null
    private val pulseEngine = PulseEngine()
    private val pulseParser = PulseLogParser()

    /**
     * The thermal guard's own timer, and what it remembers between ticks.
     *
     * It runs for the life of the process rather than for the life of a daemon:
     * the phone's temperature is worth showing before a node is started, and the
     * guard's decision is taken only while one runs ([ThermalFacts.nodeRunning]),
     * so an idle screen costs one cached sensor read every five seconds and no
     * RPC at all.
     */
    private var thermalJob: Job? = null
    private var thermalState = ThermalState()

    /**
     * Serializes the thermal guard's state machine.
     *
     * [thermalTick] is called from the guard's own timer and from
     * [setThermalGuard] when the user flips the switch, and [stopProcess] resets
     * the state a start inherits. Two of those running at once read the same
     * [thermalState] and the later writer's step decides what the guard does -
     * including sending `setnetworkactive` twice or undoing a pause the other pass
     * just made (versionCode 29). The lock covers only the read-step-write of the
     * state machine; the RPC the step asks for runs outside it, so a slow daemon
     * cannot hold the guard's lock.
     */
    private val thermalLock = Mutex()
    private var pulseTail: DebugLogTail? = null
    /** When the log-category change was last asked for, monotonic. */
    private var pulseLogAttemptAt = 0L
    /**
     * Whether the NODE tab is on screen. A hidden card does not need one sample
     * a second, so the sampler slows down rather than stops: the window keeps a
     * coarse shape while the user is in another tab.
     */
    @Volatile private var pulseVisible = false
    /**
     * Whether the daemon's `net` / `mempool` log categories are on for this run.
     *
     * They are what the pulse card's event lines come from and they are only
     * asked for while the card is on screen (see [syncPulseLog]); a new start
     * begins with them off, because the daemon they belonged to is gone.
     */
    private var pulseLogOn = false
    // Read from the poll loop, the UI-side actions and the service, so a write
    // from one coroutine is visible to the next reader without a lock.
    @Volatile private var rpc: RpcClient? = null
    private var startedAt = 0L
    private var lastPeerRefresh = 0L
    private var lastHeaderLogRead = 0L
    private var policyPaused = false
    private var forceOverride = false

    /** One automatic restart per start attempt, used when an RPC port is busy. */
    private var autoRetried = false
    /** Starts in a row after the daemon was ended from outside. */
    private var restarts = 0
    @Volatile private var ready = false

    /**
     * True once the listening socket on the RPC port was seen to belong to the
     * daemon this app started (see [BitcoindNode.listenerOwner]). Reset for
     * every start.
     *
     * Read from the poll loop that sets it and from every coroutine that asks
     * [client] whether a request may go out, so a write here is visible to the
     * next reader without a lock.
     */
    @Volatile private var listenerVerified = false

    /**
     * The start and stop edges of the daemon's lifecycle.
     *
     * Every start ([beginStartLocked]) and every stop ([stopProcess]) takes the
     * next number. [refresh] remembers the number it began with and drops its
     * reply when the number has moved on: an RPC answer that arrives after the
     * node it describes was stopped (or started again) is a fact about a daemon
     * that no longer owns the state, and writing it back would turn a node the
     * user just stopped into a RUNNING one.
     */
    private val lifecycle = LifecycleGeneration()

    /** Archives what this daemon validated. Exists from the first answer of the daemon until it is stopped. */
    private var runner: ArchiveRunner? = null

    /** The one before it. It may still be sending, and the next one waits for it. */
    private var ended: ArchiveRunner? = null

    /** The archiver wants no more blocks for now, so the thermal guard must not switch the network on. */
    @Volatile private var archiveHold = false

    private val _archive = MutableStateFlow(ArchiveProgress())

    /** How far the archive is. Keeps the last figures when the node stops. */
    val archive: StateFlow<ArchiveProgress> = _archive.asStateFlow()

    /**
     * Starts archiving next to a daemon that has just answered for the first time.
     *
     * Called with [mutex] held, like [endArchiving], so there is never a second
     * runner beside one that is still ending.
     */
    private fun beginArchiving(client: RpcClient) {
        if (runner != null || !settings.state.value.archives) return
        archiveHold = false
        val data = NodePaths.networkDataDir(appContext, BitcoinNetwork.MAINNET)
        val plan = {
            val chosen = ArchivePlaces.plan()
            ArchiverPlan(recentBlocks = chosen.recentBlocks, copiedBlocks = chosen.copiedBlocks, limitBytes = chosen.limitBytes)
        }
        runner = ArchiveRunner(
            after = ended,
            plan = plan,
            open = { now ->
                val cloud = runBlocking { ArchivePlaces.openForNode() }
                ChainArchiver(
                    ArchivePlaces.directory, cloud, CoreBlockFiles(File(data, "blocks")),
                    ArchiveLink(client, data) { active -> archiveNetwork(client, active) }, now, ArchivePlaces.own
                )
            },
            publish = { state ->
                _archive.value = ArchiveProgress(running = true, state = state, failure = _archive.value.failure)
                ExplorerController.refreshOwn()
            },
            failed = { failure ->
                if (failure != null) Log.w(TAG, "Archiving stopped and starts again: ${failure.message}", failure)
                _archive.update { it.copy(running = true, failure = failure?.let { f -> f.message ?: f.javaClass.simpleName }) }
            },
            missed = { failure -> Log.w(TAG, "Old blocks could not be fetched for this phone: ${failure.message}", failure) }
        ).also { it.start() }
        // A descriptor that was saved before the app kept its transactions.
        val saved = settings.state.value
        saved.descriptorNormalized?.takeIf { it.isNotBlank() }?.let { descriptor ->
            scope.launch {
                runCatching { OwnWallet.register(client, ArchivePlaces.own, saved.descriptorInput, descriptor) }
                    .onFailure { Log.w(TAG, "The saved descriptor is not registered yet: ${it.message}") }
            }
        }
    }

    /** Ends the archiver before the daemon it asks. A pack that is being sent is given time to arrive. */
    private fun endArchiving() {
        val ending = runner ?: return
        if (!ending.stop(ARCHIVER_END_SECONDS)) Log.w(TAG, "The archiver is still busy; what it did last is repeated at the next start.")
        runner = null
        ended = ending
        archiveHold = false
        _archive.update { it.copy(running = false) }
    }

    /** The archiver's hold on the network, next to the thermal guard's. It is on only when neither wants it off. */
    private suspend fun archiveNetwork(client: RpcClient, active: Boolean) {
        archiveHold = !active
        val cooling = thermalLock.withLock { thermalState.phase != ThermalPhase.NORMAL }
        if (active && (cooling || _state.value.network?.networkActive == true)) return
        if (!active && _state.value.network?.networkActive == false) return
        val applied = client.setNetworkActive(active) ?: return
        _state.update { state -> state.network?.let { state.copy(network = it.copy(networkActive = applied)) } ?: state }
    }

    // --- The state for another phone ---------------------------------------

    internal val marks by lazy { NodeMarks(NodePaths.root(appContext)) }

    /** The heights whose coins are known by their hash, for whoever asks Core about a state. */
    internal val knownStates: List<KnownState> = AssumeUtxo.checkpoints(BitcoinNetwork.MAINNET).map { KnownState(it.height, it.blockHash, it.utxoSetHash) }

    /** What Core needs to run on a folder of its own, or a reason why it must not. */
    internal fun offlineCore(data: File): OfflineCore {
        node.prepareBinary()?.let { throw java.io.IOException(it) }
        return OfflineCore(NodePaths.processBinaryPath(appContext), data)
    }

    /**
     * Runs [block] while the node is stopped and nothing can start it. It stays
     * stopped afterwards, until the owner presses START.
     */
    internal suspend fun <T> whileStopped(block: suspend () -> T): T {
        awaitSettings()
        return mutex.withLock {
            settings.setShouldRun(false)
            stopProcess(graceful = true)
            NodeService.stopService(appContext)
            ended?.stop(ARCHIVER_END_SECONDS)
            _state.update { it.copy(status = NodeStatus.STOPPED, detail = null, blockchain = null, rpcReachable = false, pid = null) }
            block()
        }
    }

    /** This phone only reads the archive from now on, or adds to it. Takes effect at the next start. */
    internal suspend fun setFollows(value: Boolean) {
        awaitSettings()
        settings.setNetwork(BitcoinNetwork.MAINNET)
        settings.setFollows(value)
        if (value) settings.setPruneMb(maxOf(FOLLOWER_PRUNE_MB, settings.state.value.pruneMb))
        _state.update { it.copy(config = settings.state.value) }
    }

    private val saver by lazy {
        StateSaver(
            known = knownStates,
            marks = marks, node = NodePaths.root(appContext),
            core = { offlineCore(NodePaths.dataDir(appContext)) }
        )
    }

    /** Sends the state while the daemon is not running. Nothing else may start it meanwhile. */
    private var savingJob: Job? = null
    @Volatile private var savingWanted = false

    /** The height this start of the daemon ends at by itself, so that its state can be saved. */
    private var stopAt: Long? = null

    /**
     * Saves the state at [NodeMarks.saving] and then starts the daemon again. Called
     * with [mutex] held and no daemon. The gate that holds the daemon back holds this
     * back as well, and a stop ends it; it continues where it was.
     */
    private fun beginSaving() {
        if (savingJob?.isActive == true) return
        savingWanted = true
        val generation = lifecycle.next()
        fun show(detail: String) = updateIfCurrent(generation) { it.copy(status = NodeStatus.STARTING, detail = detail) }
        show("Saving the state for another phone")
        savingJob = scope.launch {
            val goOn = { savingWanted && gateReason() == null }
            var failures = 0
            while (marks.saving != null && goOn()) {
                try {
                    ended?.stop(ARCHIVER_END_SECONDS)
                    val store = ArchivePlaces.storeForState()
                    val outcome = runInterruptible {
                        saver.save(store, goOn, ::show) { show("Saving the state for another phone: ${ArchivePlaces.size(it.bytes)} of ${ArchivePlaces.size(it.total)}") }
                    }
                    Log.i(TAG, "The state for another phone: $outcome")
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "The state was not saved: ${error.message}", error)
                    // The node has waited long enough. The archive goes on without it.
                    if (++failures >= MOST_SAVING_FAILURES || (error as? PlaceException)?.problem == PlaceProblem.FULL) saver.leaveOut()
                    else {
                        show("The state for another phone waits: ${error.message}")
                        var rest = 30L shl failures
                        while (rest-- > 0 && goOn()) delay(1_000)
                    }
                }
            }
        }.also { work ->
            scope.launch {
                work.join()
                mutex.withLock {
                    if (savingJob === work) savingJob = null
                    if (!isCurrent(generation) || !settings.state.value.shouldRun) return@withLock
                    val gate = gateReason()
                    if (gate == null) beginStartLocked(settings.state.value)
                    else {
                        policyPaused = true
                        _state.update { it.copy(status = NodeStatus.WAITING, detail = gate) }
                    }
                }
            }
        }
    }

    /** Called with [mutex] held, which the saving itself never asks for. What is on its way is given the time to arrive. */
    private suspend fun endSaving() {
        savingWanted = false
        savingJob?.join()
        savingJob = null
    }

    private fun isCurrent(generation: Long): Boolean = lifecycle.isCurrent(generation)

    /**
     * Applies [transform] only while [generation] is still the current one.
     *
     * Everything [refresh] learns through RPC belongs to the daemon that was
     * started in [generation]; a reply that arrives after a stop or a new start
     * is dropped instead of written over the newer state.
     */
    private fun updateIfCurrent(generation: Long, transform: (NodeUiState) -> NodeUiState) {
        if (!isCurrent(generation)) return
        _state.update(transform)
    }

    /**
     * Prepares the controller. Called from the activity and the service, on the
     * main thread, so this does nothing that blocks: it builds the two objects
     * and publishes a first state, and [startup] does the reading.
     *
     * The eighth review found the Keystore decryption of the stored secrets and a
     * filesystem call on the snapshot path sitting here, on the frame that opens
     * the activity or restarts the service - a cold-start stall on a phone that
     * is already busy unpacking the daemon. They moved to [startup] on
     * [Dispatchers.IO]; [settingsReady] keeps every action from running on the
     * defaults in the meantime.
     */
    fun init(context: Context) {
        synchronized(this) {
            if (ready) return
            appContext = context.applicationContext
            settings = NodeSettings(appContext)
            node = BitcoindNode(appContext)
            _state.value = NodeUiState(config = settings.state.value)
            ready = true
        }
        scope.launch { startup() }
    }

    /**
     * The part of startup that has to leave the main thread: the stored settings
     * (Keystore), the snapshot file's size, the daemon's version, the peer country
     * table, and the resume of a node that was running when the process was
     * recreated.
     */
    private suspend fun startup() {
        try {
            settings.load()
        } catch (error: Exception) {
            // A preference store that cannot be read leaves the defaults: the app
            // still opens, and the next edit writes a consistent set.
            Log.e(TAG, "Stored settings could not be read: ${error.message}")
        } finally {
            // Completed even when the read threw: an action waiting here has to
            // run against whatever the store could give, not hang forever.
            settingsReady.complete(Unit)
        }
        val config = settings.state.value
        _state.update { state ->
            state.copy(
                config = config,
                networkLabel = SystemState.networkLabel(appContext),
                effectiveRpcPort = if (state.effectiveRpcPort > 0) state.effectiveRpcPort else config.network.rpcPort,
                effectiveP2pPort = if (state.effectiveP2pPort > 0) state.effectiveP2pPort else config.network.p2pPort
            )
        }
        val version = node.version()
        if (version.isNotEmpty()) _state.update { it.copy(binaryVersion = version) }
        // The watch-only descriptor saved with the last scan is loaded here, once
        // per process. SETTINGS used to do it from a LaunchedEffect that ran every
        // time the tab was shown, so a descriptor the user had just cleared came
        // back into the field on the next visit (versionCode 20).
        DescriptorScanController.loadSaved(config.descriptorInput, config.descriptorNormalized)
        ExplorerController.refreshOwn()
        // The peer country table is a 130 KB asset: decompress it before the
        // first peer list is drawn, never on the UI thread.
        GeoIp.ensureLoaded(appContext)
        // A state that was checked and not yet in place when the app was closed.
        runCatching { ArchivePlaces.finishTaking() }.onFailure { Log.e(TAG, "The state is not in place yet: ${it.message}", it) }
        // Resume a node that was running when the app process was recreated.
        resumeAfterRecreate()
        // The phone's temperature, and the guard that acts on it: started here so
        // both are live before the first node is started (versionCode 26).
        startThermal()
    }

    /**
     * Starts the node again after the process or the service was recreated,
     * once the stored settings are known.
     *
     * Nothing is decided before [settings.load] has run: the defaults hold
     * `shouldRun = false` whatever the user chose, so a check read from them
     * either skipped the resume or (with the activity still up) acted on a
     * setting nobody had read yet. The service asks for this instead of looking
     * at the settings itself (versionCode 20).
     */
    fun resumeAfterRecreate() {
        scope.launch {
            awaitSettings()
            val config = settings.state.value
            if (config.shouldRun && !node.isAlive() && _state.value.status == NodeStatus.STOPPED) {
                start()
            }
        }
    }

    /**
     * Brings the foreground service - and with it the ongoing card - back for a
     * node that is meant to be running (versionCode 25).
     *
     * A daemon can outlive its service: One UI lets the card be removed from the
     * shade, a battery saver can retire the service, and the node then runs with
     * nothing in the shade saying so. The screen asks for this whenever it comes
     * forward ([com.corejbh.pocketcorelite.MainActivity.onStart]) and when the
     * notification permission is granted, so coming back to the app restores the
     * card at once instead of waiting for a state change that may never come.
     * Nothing is started for a node that is not meant to run, and a service that
     * is already there simply posts its card again.
     */
    fun ensureServiceRunning() {
        if (!ready) return
        if (!serviceShouldBeRunning(_state.value.status)) return
        launchService()
    }

    fun gateReason(context: Context = appContext): String? {
        val blocked = gateBlocker(context)
        // START NOW is a bypass for the start it asks for, not a permanent one:
        // the flag is dropped as soon as the real condition is met, so a later
        // gate closure pauses the node the way the settings say
        // ([forceOverrideAfterGate]).
        forceOverride = forceOverrideAfterGate(forceOverride, gateOpen = blocked == null)
        return if (forceOverride) null else blocked
    }

    /** The Wi-Fi / charger gate as it stands, with no manual override applied. */
    private fun gateBlocker(context: Context): String? {
        val config = settings.state.value
        if (config.wifiOnly && !SystemState.isWifiConnected(context)) return "Waiting for Wi-Fi"
        if (config.chargingOnly && !SystemState.isCharging(context)) return "Waiting for charger"
        return null
    }

    /**
     * The JSON-RPC client for the port the daemon is actually listening on, or
     * null when no request may be sent right now.
     *
     * Null until this start's listening socket has been proved to be this app's
     * daemon ([listenerVerified]) and the node is RUNNING: the credentials must
     * never leave the app for an endpoint whose owner is still unproven, so a
     * caller that receives a client knows its request is allowed to go out. The
     * window a start opens - the free port was checked before the daemon bound
     * it - is exactly the window [clientAllowed] closes.
     */
    fun client(): RpcClient? = rpc?.takeIf {
        clientAllowed(_state.value.status, listenerVerified, node.isAlive())
    }

    /**
     * The facts a sensitive RPC ([SensitiveRpcFacts]) is gated on, read now.
     *
     * [port]'s owner is asked of the daemon's own /proc entry again, not taken
     * from [listenerVerified]: the flag records one proof made at the start, and
     * a long snapshot request needs the port that exists at the moment it is
     * sent (versionCode 21).
     */
    private fun sensitiveFacts(generation: Long, port: Int): SensitiveRpcFacts = SensitiveRpcFacts(
        status = _state.value.status,
        listenerVerified = listenerVerified,
        alive = node.isAlive(),
        shouldRun = settings.state.value.shouldRun,
        generation = generation,
        currentGeneration = lifecycle.current(),
        owner = node.listenerOwner(port)
    )

    /**
     * Opens the gate for a request that changes or walks the chainstate
     * (`loadtxoutset`, `dumptxoutset`, `scantxoutset`).
     *
     * Fail-closed like [client], and stricter: every fact in [SensitiveRpcFacts]
     * has to hold at this instant, and the generation is handed back so the
     * caller can ask [sensitiveReplyProblem] after the reply. The refusal says
     * which fact failed, so the card can tell the user what to do instead of
     * showing a generic "start the node".
     */
    internal fun openSensitiveRpc(): SensitiveOpen {
        val current = rpc
        if (current != null) {
            val facts = sensitiveFacts(lifecycle.current(), current.port)
            if (sensitiveRpcAllowed(facts)) return SensitiveOpen(SensitiveCall(current, facts.generation), null)
            val refusal = sensitiveRpcRefusal(facts)
            Log.w(TAG, "Sensitive RPC refused: $refusal")
            return SensitiveOpen(null, refusal)
        }
        // No client at all: the same three facts, said the same way.
        val refusal = when {
            !node.isAlive() ->
                "The node process is gone, so the request was not sent. Start the node and try again."
            _state.value.status != NodeStatus.RUNNING ->
                "The node is not running, so the request was not sent. Start the node and try again."
            else -> "The RPC listener has not been verified as this node's, so the request was not sent."
        }
        Log.w(TAG, "Sensitive RPC refused: $refusal")
        return SensitiveOpen(null, refusal)
    }

    /**
     * Why a sensitive request's reply must not be published, or null when it may.
     *
     * The same facts are read again after the call: a stop, a restart, a dead
     * daemon or a port that changed hands while `loadtxoutset` was writing a
     * chainstate makes the reply a fact about a node that is no longer the one on
     * screen, so the card reports a lost result instead of claiming the work was
     * done (versionCode 21).
     */
    internal fun sensitiveReplyProblem(call: SensitiveCall): String? {
        val facts = sensitiveFacts(call.generation, call.client.port)
        if (sensitiveRpcAllowed(facts)) return null
        return sensitiveRpcRefusal(facts)
    }

    fun start(force: Boolean = false) {
        scope.launch {
            awaitSettings()
            mutex.withLock {
                if (node.isAlive()) {
                    // Nothing is started - the daemon is there - but the service
                    // that carries its card may not be, and a START pressed on a
                    // running node is exactly when the user expects to see it
                    // (versionCode 25).
                    launchService()
                    return@withLock
                }
                if (force) forceOverride = true
                settings.setShouldRun(true)
                autoRetried = false
                val config = settings.state.value
                val gate = gateReason()
                if (gate != null && !force) {
                    policyPaused = true
                    _state.update {
                        it.copy(
                            status = NodeStatus.WAITING,
                            detail = gate,
                            config = config,
                            message = null
                        )
                    }
                    launchService()
                    return@withLock
                }
                policyPaused = false
                beginStartLocked(config)
            }
        }
    }

    fun stop() {
        scope.launch {
            awaitSettings()
            mutex.withLock {
                settings.setShouldRun(false)
                policyPaused = false
                forceOverride = false
                // Stop the daemon first, then retire the foreground service, so the
                // graceful shutdown is not interrupted by the activity going away.
                stopProcess(graceful = true)
                NodeService.stopService(appContext)
                _state.update {
                    it.copy(
                        status = NodeStatus.STOPPED,
                        detail = null,
                        blockchain = null,
                        headerSync = null,
                        network = null,
                        mempool = null,
                        peers = emptyList(),
                        chainStates = emptyList(),
                        uptimeSeconds = null,
                        rpcReachable = false,
                        pid = null,
                        serviceError = null,
                        message = null,
                        pulse = LivePulse()
                    )
                }
            }
        }
    }

    fun restart() {
        scope.launch {
            awaitSettings()
            mutex.withLock {
                settings.setShouldRun(true)
                val config = settings.state.value
                if (node.isAlive()) stopProcess(graceful = true)
                autoRetried = false
                beginStartLocked(config)
            }
        }
    }

    /** Stores what [change] changed. The daemon starts again only for what it reads when it starts. */
    fun changeSettings(change: (NodeSettingsState) -> NodeSettingsState) {
        scope.launch {
            awaitSettings()
            val before = settings.state.value
            val after = change(before)
            if (after.network != before.network) settings.setNetwork(after.network)
            if (after.pruneMb != before.pruneMb) settings.setPruneMb(after.pruneMb)
            if (after.torProxy != before.torProxy) settings.setTorProxy(after.torProxy)
            if (after.wifiOnly != before.wifiOnly) settings.setWifiOnly(after.wifiOnly)
            if (after.chargingOnly != before.chargingOnly) settings.setChargingOnly(after.chargingOnly)
            val restart = after.network != before.network || after.torProxy != before.torProxy ||
                (after.pruneMb != before.pruneMb && !after.archives)
            if (settings.state.value != before) applySettingsNow(restartIfRunning = restart)
            if (after.syncProfile != before.syncProfile) setSyncProfile(after.syncProfile)
            if (after.thermalGuard != before.thermalGuard) setThermalGuard(after.thermalGuard)
        }
    }

    fun applySettingsAndMaybeRestart(restartIfRunning: Boolean = true) {
        scope.launch { applySettingsNow(restartIfRunning) }
    }

    /**
     * The body of [applySettingsAndMaybeRestart], awaitable.
     *
     * [setSyncProfile] used to call the fire-and-forget entry point and then post
     * its message: the message could say the node restarts while the restart had
     * not been decided yet, and two settings writes could interleave their
     * restarts. A caller that needs the decision made awaits this instead.
     */
    private suspend fun applySettingsNow(restartIfRunning: Boolean) {
        awaitSettings()
        mutex.withLock {
            val config = settings.state.value
            val networkChanged = _state.value.config.network != config.network
            _state.update {
                it.copy(
                    config = config,
                    effectiveRpcPort = if (networkChanged || it.effectiveRpcPort <= 0) {
                        config.network.rpcPort
                    } else {
                        it.effectiveRpcPort
                    },
                    effectiveP2pPort = if (networkChanged || it.effectiveP2pPort <= 0) {
                        config.network.p2pPort
                    } else {
                        it.effectiveP2pPort
                    },
                    portNote = if (networkChanged) null else it.portNote
                )
            }
            if (node.isAlive()) {
                if (restartIfRunning) {
                    stopProcess(graceful = true)
                    autoRetried = false
                    beginStartLocked(config)
                }
            } else if (_state.value.status == NodeStatus.WAITING) {
                val gate = gateReason()
                if (gate == null && config.shouldRun) beginStartLocked(config)
            }
        }
        evaluatePolicy()
    }

    /**
     * Stores the sync profile ([SyncProfile]) and restarts a running node so the
     * daemon is started with the options of the profile just chosen.
     *
     * A profile only reaches bitcoind through `bitcoin.conf`, which is written on
     * every start - so the screen finishes the choice instead of leaving the user
     * to wonder why nothing happened. The message says which of the two happened:
     * a restart, or nothing until the next START.
     */
    fun setSyncProfile(profile: SyncProfile) {
        scope.launch {
            awaitSettings()
            if (settings.state.value.syncProfile == profile) return@launch
            val wasRunning = node.isAlive()
            settings.setSyncProfile(profile)
            // Awaited: the message below describes what this call did, so the
            // restart has to be decided (and begun) before it is posted.
            applySettingsNow(restartIfRunning = true)
            _state.update {
                it.copy(
                    message = if (wasRunning) {
                        "${profile.label} profile: the node restarts with the new options."
                    } else {
                        "${profile.label} profile: it applies from the next start."
                    }
                )
            }
        }
    }

    /**
     * Stores the thermal guard setting ([ThermalGuard], on by default).
     *
     * Switching it off while it holds the network off is undone at once rather
     * than on the next tick: the pause belonged to the guard, and the user who
     * just turned the guard off is waiting for their network back. The tick that
     * follows the write does exactly that, through the same state machine every
     * other tick uses.
     */
    fun setThermalGuard(enabled: Boolean) {
        scope.launch {
            awaitSettings()
            settings.setThermalGuard(enabled)
            _state.update { it.copy(thermal = it.thermal.copy(enabled = enabled)) }
            thermalTick()
            _state.update {
                it.copy(
                    message = if (enabled) {
                        "Thermal guard on."
                    } else {
                        "Thermal guard off. The network is left as it is."
                    }
                )
            }
        }
    }

    /**
     * Wi-Fi, charger or network change: refresh the label and re-check the gate.
     *
     * [signature] identifies the connectivity state the callback saw
     * ([NetworkSignature]). A signal that repeats the previous one inside
     * [EnvironmentGate.WINDOW_MS] is dropped before any work is done - the
     * callback fires on changes that cannot move the policy at all (signal
     * strength, bandwidth), and each admitted pass takes the node mutex and may
     * stop the daemon. A null signature is an unconditional event (the power
     * receiver's connect/disconnect broadcast) and always passes.
     */
    fun onEnvironmentChanged(signature: String? = null) {
        if (signature != null && !environmentGate.shouldEvaluate(signature)) return
        _state.update { it.copy(networkLabel = SystemState.networkLabel(appContext)) }
        scope.launch { evaluatePolicy() }
    }

    /**
     * Wi-Fi only / charging only: a gate closes, the daemon is stopped through
     * the stop RPC; the gate opens again, the daemon is started again.
     *
     * The whole evaluation runs under [mutex], together with the state change it
     * decides on: a start or stop racing with the gate would otherwise leave
     * [policyPaused] and the daemon disagreeing about who paused what.
     */
    private suspend fun evaluatePolicy() {
        awaitSettings()
        mutex.withLock {
            val config = settings.state.value
            val gate = gateReason()
            if (gate != null) {
                if (node.isAlive()) {
                    policyPaused = true
                    stopProcess(graceful = true)
                }
                // Only a node that is running or meant to run shows WAITING; a
                // stopped one stays stopped (see [gateMayWait]).
                if (gateMayWait(node.isAlive(), config.shouldRun) &&
                    _state.value.status != NodeStatus.WAITING
                ) {
                    _state.update {
                        it.copy(status = NodeStatus.WAITING, detail = gate, config = config)
                    }
                }
            } else if (policyPaused && config.shouldRun && !node.isAlive()) {
                policyPaused = false
                beginStartLocked(config)
            }
        }
    }

    /**
     * Keeps the RPC / P2P ports of a new start usable.
     *
     * A phone can keep an orphan bitcoind alive after the app process died, and
     * another node app may hold the default port. Because `InitHTTPServer()` is
     * fatal on a busy RPC port, the app resolves this before the daemon starts.
     *
     * A stop request carries the RPC credentials in Basic Auth, so it is only
     * ever sent to a daemon of this app: one whose process runs under our UID
     * (only such processes are visible in /proc here), whose endpoint is the
     * one recorded in the bitcoin.conf this app wrote, and whose own socket
     * table shows it holding the listening socket on that port. A port held by
     * anything else is left untouched and the node moves to a free one with a
     * new credential pair.
     */
    private suspend fun resolvePorts(config: NodeSettingsState): PortResolver.Choice {
        val ownPids = node.ownDaemonPids()
        val ownPid = ownPids.firstOrNull()
        val ownPort = if (ownPids.isEmpty()) null else NodeConfig.readRpcPort(appContext)
        if (ownPids.isNotEmpty() && ownPort == null) {
            // A daemon of ours runs but its endpoint is not recorded (no conf
            // yet): nothing may receive our credentials, so it is killed and
            // the free port is chosen below.
            node.killStrayProcesses()
        }
        val choice = portResolver.resolve(
            defaultRpc = config.network.rpcPort,
            defaultP2p = config.network.p2pPort,
            ownDaemonRpcPort = ownPort,
            // Tor routing writes listen=0 (NodeConfig): the daemon binds no P2P
            // socket, so that port and the loopback port above it are not
            // probed and not moved (versionCode 19).
            p2pListener = !config.torProxy,
            stopOwnDaemon = { port ->
                // The daemon is only asked to stop with this start's own
                // credentials when its listening socket is proved to be the
                // daemon of this app ([listenerProvedOurs]): an orphan that is
                // still loading does not answer anyway, and a foreign listener
                // must never see the password.
                if (listenerProvedOurs(port, ownPid)) {
                    RpcClient(port, config.rpcUser, config.rpcPassword).stopQuick()
                } else {
                    // Android 10+ keeps that socket table unreadable, so the
                    // proof above cannot be had for an orphan. The orphan's own
                    // files carry what the stop needs instead ([OrphanStop]).
                    stopOrphanDaemon(port, config, ownPids)
                }
            },
            killStrays = { node.killStrayProcesses() }
        )
        return choice
    }

    /** How long a daemon that answered the stop RPC gets to finish and exit. */
    private const val ORPHAN_EXIT_WAIT_SECONDS = 12L

    /**
     * Lines of the orphan's debug.log searched for its own bind line.
     *
     * The tail is read through [NodePaths.readTail], which is bounded to the last
     * 256 KB whatever this number is; a daemon that has been syncing for days may
     * have written past that, and then the bind line is simply not there - which
     * costs the RPC route and leaves the SIGTERM route below, not the shutdown.
     */
    private const val ORPHAN_LOG_LINES = 2_000

    /**
     * Ends a daemon of this app that this process did not start.
     *
     * Android 10 and above keep `/proc/<pid>/net/tcp` unreadable, so
     * [listenerProvedOurs] cannot prove the listener and the previous build
     * always killed the orphan - which can leave the chainstate needing a
     * reindex. Two graceful routes exist without that proof, and the stricter one
     * only when the endpoint is genuinely shown to be this daemon's:
     *
     *  1. The stop RPC, with the pair the daemon was started with. It is sent
     *     only when [OrphanStop.maySend] holds, which now includes the daemon's
     *     own debug.log showing that this daemon bound this loopback port after
     *     its process began ([orphanBindConfirmed]). The eighth review's point:
     *     the pid, the recorded port and a credential do not prove the listener
     *     is ours, because on these versions nothing can - and a port another app
     *     grabbed would then be handed the password.
     *  2. SIGTERM to this app's own `bitcoind` process ([BitcoindNode.terminateGracefully]).
     *     Core handles it as the same clean shutdown as `stop`, it carries no
     *     credential at all, and the signal goes to a process of this app's UID
     *     running the bundled daemon - never to whoever holds the port.
     *
     * Returns true only once every pid in [pids] is gone: Core answers the stop
     * RPC and then writes its state out, so the caller's kill is held back until
     * the process itself has ended (or the bounded wait ran out).
     */
    private suspend fun stopOrphanDaemon(
        port: Int,
        config: NodeSettingsState,
        pids: List<Int>
    ): Boolean {
        val credentials = OrphanStop.credentials(
            cookie = NodePaths.readCookie(appContext, config.network),
            user = config.rpcUser,
            password = config.rpcPassword
        )
        val bindConfirmed = orphanBindConfirmed(port, config, pids)
        if (OrphanStop.maySend(pids, port, NodeConfig.readRpcPort(appContext), credentials, bindConfirmed)) {
            for (credential in credentials) {
                val outcome = runCatching {
                    RpcClient(port, credential.user, credential.password).call("stop", timeoutMs = 5_000)
                }
                // A daemon that is already on its way out answers with "shutting
                // down" instead of a result. That is the same news as an answered
                // stop: the wait below is what decides whether it is gone.
                val answered = outcome.isSuccess ||
                    outcome.exceptionOrNull()?.message?.contains("shutting down", true) == true
                if (!answered) continue
                if (node.awaitPidExit(pids, ORPHAN_EXIT_WAIT_SECONDS)) return true
                break
            }
        } else if (credentials.isNotEmpty()) {
            Log.w(
                TAG,
                "Not sending RPC credentials to port $port: this daemon's log does not show " +
                    "it binding that port, so the listener is not proven to be ours."
            )
        }
        // No credential goes to an endpoint that is not proven: the daemon of
        // this app is ended with SIGTERM instead, which is a clean shutdown too.
        return node.terminateGracefully(pids, ORPHAN_EXIT_WAIT_SECONDS)
    }

    /**
     * True when the orphan's own debug.log shows it binding [port] after it
     * started, which is the one thing that ties the listening socket to this
     * daemon rather than to whoever may hold the port.
     *
     * The daemon's start is read from `/proc/<pid>/stat` ([BitcoindNode.processStartedAt])
     * and the log line has to be stamped at or after it ([ListenerFallback.rpcBindConfirmed]),
     * so a bind line the run before wrote - the same port, the same data
     * directory - cannot vouch for this daemon. A process whose start time /proc
     * will not tell is treated as unproven, and the caller ends it with SIGTERM.
     */
    private fun orphanBindConfirmed(port: Int, config: NodeSettingsState, pids: List<Int>): Boolean {
        val startedAt = pids.firstNotNullOfOrNull { node.processStartedAt(it) } ?: return false
        val tail = NodePaths.readTail(NodePaths.debugLog(appContext, config.network), ORPHAN_LOG_LINES)
        return ListenerFallback.rpcBindConfirmed(tail, port, sinceMillis = startedAt)
    }

    /**
     * True when the listening socket on [port] is proved to belong to the
     * daemon [pid] - by the /proc socket table where it can be read, by the
     * daemon's own debug.log where it cannot ([BitcoindNode.listenerOwner]).
     *
     * Fail-closed: a port whose owner cannot be established is refused the
     * credentials. A refusal has no side effect here. Whoever wanted to stop the
     * daemon sends it a signal instead, which needs no password.
     */
    private fun listenerProvedOurs(port: Int, pid: Int?): Boolean =
        credentialsAllowed(node.listenerOwner(port, pid))

    private suspend fun beginStartLocked(config: NodeSettingsState) {
        if (marks.takenFrom != null) {
            // The folders are only half exchanged. A daemon must not see that.
            try {
                ArchivePlaces.finishTaking()
            } catch (error: java.io.IOException) {
                fail("The state from the other phone is not in place: ${error.message}")
                return
            }
            return beginStartLocked(settings.state.value)
        }
        if (config.archives && marks.saving != null) {
            launchService()
            beginSaving()
            return
        }
        stopAt = if (config.archives) saver.stopAt else null
        // A new start: any reply still in flight describes the previous daemon.
        lifecycle.next()
        pollJob?.cancel()
        pollJob = null
        _state.update {
            it.copy(
                status = NodeStatus.STARTING,
                detail = "Preparing bitcoind",
                config = config,
                blockchain = null,
                headerSync = null,
                network = null,
                mempool = null,
                peers = emptyList(),
                chainStates = emptyList(),
                uptimeSeconds = null,
                rpcReachable = false,
                pid = null,
                message = null
            )
        }
        lastHeaderLogRead = 0L
        listenerVerified = false
        // The foreground service comes first: it keeps the app alive while the
        // daemon starts, and it must see STARTING so it does not start a second one.
        launchService()

        val ports = resolvePorts(config)
        if (ports.error != null) {
            // No free endpoint in the window the resolver searched. Starting
            // anyway would hand the daemon a port another app holds and end in
            // Core's "Unable to bind" - so the reason is reported instead, in
            // the same place a failed start would be (versionCode 20).
            fail(ports.error)
            return
        }
        // Hold both endpoints from here until the daemon is launched: the check
        // and the bind are separate steps, and while the configuration is being
        // written another app must not be able to claim the port that was just
        // found free. The holds are released right before node.start(), because
        // bitcoind has to bind the endpoints itself.
        val rpcHold = PortProbe.reserve(ports.rpc)
        // No P2P hold when the daemon does not listen: the reservation would keep
        // a port for a socket `listen=0` never binds.
        val p2pHold = if (!config.torProxy && ports.p2p != ports.rpc) PortProbe.reserve(ports.p2p) else null
        try {
            // A fresh credential pair for every start, not only when a port had
            // to be left to another app: an RPC port is loopback only, but a
            // password that was ever written by an earlier build is not reused,
            // and a process that wins the race for the port between the check and
            // the bind has no password to answer with.
            settings.rotateCredentials()
            val activeConfig = settings.state.value
            // A conf cannot be written without a credential pair (NodeConfig
            // refuses to write an rpcauth line from empty strings), and a start
            // that went on to launch a daemon nobody could authenticate to would
            // fail every call after it. Reported as a start failure instead of
            // thrown out of the coroutine (versionCode 29).
            try {
                NodeConfig.write(appContext, activeConfig, ports.rpc, ports.p2p, NodeRun(stopAt = stopAt))
            } catch (error: IllegalArgumentException) {
                fail(
                    "The RPC credentials were not ready for this start: " +
                        (error.message ?: "the user or the password is empty.")
                )
                return
            }
            rpc = RpcClient(ports.rpc, activeConfig.rpcUser, activeConfig.rpcPassword)
            startedAt = System.currentTimeMillis()
            _state.update {
                it.copy(
                    status = NodeStatus.STARTING,
                    detail = ports.note ?: "Starting bitcoind",
                    config = activeConfig,
                    effectiveRpcPort = ports.rpc,
                    effectiveP2pPort = ports.p2p,
                    portNote = ports.note
                )
            }
        } finally {
            rpcHold?.close()
            p2pHold?.close()
        }
        val error = node.start(settings.state.value.network)
        if (error != null) {
            fail(error)
            return
        }
        _state.update { it.copy(pid = node.pid()) }
        startPolling()
        startPulse(settings.state.value.network)
    }

    private suspend fun fail(message: String) {
        Log.e(TAG, message)
        pollJob?.cancel()
        pollJob = null
        stopPulse()
        endArchiving()
        settings.setShouldRun(false)
        _state.update {
            it.copy(
                status = NodeStatus.ERROR,
                detail = message,
                rpcReachable = false,
                pid = null,
                message = message,
                pulse = LivePulse()
            )
        }
        NodeService.stopService(appContext)
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                refresh()
                delay(if (_state.value.status == NodeStatus.STARTING) 900 else 2200)
            }
        }
    }

    /**
     * The NODE tab tells the sampler whether its pulse card is on screen.
     *
     * Nothing else in the app draws a per-second figure, so a card in another
     * tab is not worth two RPC calls and a log read every second; the sampler
     * keeps running at a slower cadence instead of stopping, so the curve does
     * not come back empty when the user returns to it. The daemon's verbose
     * `net` / `mempool` log categories follow the same flag ([syncPulseLog]):
     * they are on only while someone is watching the card.
     */
    fun setPulseVisible(visible: Boolean) {
        pulseVisible = visible
    }

    /**
     * Starts the one-second sampler behind the pulse card.
     *
     * Called for every start, before the daemon has answered its first RPC:
     * the loop waits for RUNNING and for [clientAllowed] itself, so the first
     * samples are taken as soon as the daemon can answer them. The log is
     * attached from its end - lines an earlier run wrote are history, and the
     * pulse is about what this node does now.
     */
    private fun startPulse(network: BitcoinNetwork) {
        pulseJob?.cancel()
        pulseEngine.reset()
        pulseParser.reset()
        pulseLogOn = false
        pulseLogAttemptAt = 0L
        pulseTail = DebugLogTail(NodePaths.debugLog(appContext, network))
        _state.update { it.copy(pulse = LivePulse()) }
        pulseJob = scope.launch {
            while (isActive) {
                val began = SystemClock.elapsedRealtime()
                val generation = lifecycle.current()
                if (_state.value.status == NodeStatus.RUNNING && isCurrent(generation)) {
                    try {
                        syncPulseLog()
                        samplePulse(generation)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // One failed sample is one missing second, not a reason
                        // to end the pulse: the next one asks again.
                        Log.w(TAG, "Pulse sample failed: ${error.message}")
                    }
                }
                val interval = if (pulseVisible) PULSE_INTERVAL_MS else PULSE_BACKGROUND_INTERVAL_MS
                val spent = SystemClock.elapsedRealtime() - began
                delay((interval - spent).coerceIn(MIN_PULSE_DELAY_MS, interval))
            }
        }
    }

    private fun stopPulse() {
        pulseJob?.cancel()
        pulseJob = null
    }

    // --- Thermal guard -----------------------------------------------------

    /**
     * Starts the thermal guard's ticker.
     *
     * One tick every [ThermalGuard.INTERVAL_MS]: read the phone's temperature,
     * ask the pure state machine what that means for the node's network, and send
     * the one command it may ask for ([applyThermal]). The ticker is not tied to
     * the daemon's lifecycle because the reading is worth showing either way; the
     * decision is, and [ThermalFacts.nodeRunning] is what ties it (versionCode 26).
     */
    private fun startThermal() {
        thermalJob?.cancel()
        thermalJob = scope.launch {
            while (isActive) {
                val began = SystemClock.elapsedRealtime()
                try {
                    thermalTick()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // A failed tick is one missing reading, not a reason to stop
                    // guarding: the next one asks the sensor again.
                    Log.w(TAG, "Thermal tick failed: ${error.message}")
                }
                val spent = SystemClock.elapsedRealtime() - began
                delay((ThermalGuard.INTERVAL_MS - spent).coerceIn(MIN_PULSE_DELAY_MS, ThermalGuard.INTERVAL_MS))
            }
        }
    }

    /**
     * One thermal tick.
     *
     * The facts come from the state the screen is showing - the node's status,
     * the user's `shouldRun`, the policy pause and what Core last said about
     * `networkactive` - so the guard decides against the same facts the user sees,
     * including while an AssumeUTXO snapshot is being validated in the background:
     * nothing here reads `initialblockdownload` (see [ThermalGuard.facts]).
     */
    private suspend fun thermalTick() {
        val reading = ThermalSensor.read(appContext)
        val config = settings.state.value
        // The state machine is read, stepped and written under its own lock, so
        // the timer and a switch flip cannot each step the state the other is
        // about to replace (versionCode 29). The command it asks for runs after
        // the lock is released: it is an RPC, and a slow daemon must not hold the
        // guard's state.
        val step = thermalLock.withLock {
            val state = ThermalGuard.restore(thermalState, config.thermalPause)
            val facts = ThermalGuard.facts(
                guardEnabled = config.thermalGuard,
                shouldRun = config.shouldRun,
                policyPaused = policyPaused,
                status = _state.value.status,
                phase = state.phase,
                networkActive = _state.value.network?.networkActive
            )
            val next = ThermalGuard.step(state, reading, facts)
            thermalState = next.state
            next
        }
        if (step.command != ThermalCommand.NONE) applyThermal(step.command)
        // The network is known to be on again and no pause is owed any more: the
        // record that outlived the previous process is dropped with it. A network
        // whose state is not known yet keeps the record, so a later tick still
        // knows the pause was the guard's.
        if (step.state.phase == ThermalPhase.NORMAL && config.thermalPause &&
            _state.value.network?.networkActive == true
        ) {
            settings.setThermalPause(false)
        }
        _state.update { ui ->
            ui.copy(thermal = ThermalStatus(enabled = config.thermalGuard, reading = reading, state = step.state))
        }
    }

    /**
     * Sends the guard's one command, and only to a node the app may talk to.
     *
     * [client] is the same gate every other request goes through: a verified
     * listener, a live daemon and RUNNING. A guard that cannot reach the node
     * writes nothing and asks nothing - the next tick decides again, and the
     * command it would have sent is not queued against a different daemon.
     */
    private suspend fun applyThermal(command: ThermalCommand) {
        val wanted = command == ThermalCommand.ENABLE_NETWORK
        if (wanted && archiveHold) {
            // The guard is done with it. The archiver switches it on when there is room again.
            settings.setThermalPause(false)
            return
        }
        val target = client() ?: return
        val applied = try {
            target.setNetworkActive(wanted)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Thermal guard could not ${if (wanted) "resume" else "pause"} the network: ${error.message}")
            return
        }
        // Core answers with the state the network is in now: the screen adopts
        // that answer at once instead of waiting for the next poll, and a reply
        // that disagrees with the command is reported as what actually happened.
        if (applied != null) {
            // Which of the two the guard is now responsible for, recorded for the
            // process that comes after this one ([NodeSettingsState.thermalPause]).
            settings.setThermalPause(applied == false)
            _state.update { state ->
                state.network?.let { state.copy(network = it.copy(networkActive = applied)) } ?: state
            }
        }
    }

    /**
     * Keeps the daemon's `net` / `mempool` log categories in step with the card.
     *
     * The card's event lines exist only in those categories and those lines are
     * the loudest thing Core can be asked to write, so they are on exactly while
     * the NODE tab shows the card: the visibility flag says when the user is
     * looking, Core says when the node can answer. Turning them off also drops
     * the lines already shown, so a return to the tab starts a live log instead
     * of presenting a minute-old one as news.
     *
     * A failed change is retried after [PULSE_LOG_RETRY_MS] and never spins: the
     * call is an ordinary RPC, and one that fails is one the next second will
     * repeat anyway.
     */
    private suspend fun syncPulseLog() {
        val want = pulseVisible
        if (want == pulseLogOn) return
        val now = SystemClock.elapsedRealtime()
        if (pulseLogAttemptAt != 0L && now - pulseLogAttemptAt < PULSE_LOG_RETRY_MS) return
        pulseLogAttemptAt = now
        val client = rpc?.takeIf {
            clientAllowed(_state.value.status, listenerVerified, node.isAlive())
        } ?: return
        val changed = runCatching {
            if (want) {
                client.setLogCategories(include = PULSE_LOG_CATEGORIES, exclude = emptyList())
            } else {
                client.setLogCategories(include = emptyList(), exclude = PULSE_LOG_CATEGORIES)
            }
        }.isSuccess
        if (!changed) return
        pulseLogOn = want
        if (!want) pulseEngine.clearEvents()
    }

    /**
     * One pulse sample: the daemon's byte totals, its peers, and the P2P lines
     * it wrote since the previous sample.
     *
     * The totals and the peer list come from two RPC calls that may each fail
     * on a phone busy with a block; a missing one is passed as null and the
     * engine keeps what it measured before rather than reporting a zero it did
     * not see. The log read never fails in a way that matters: no lines is an
     * idle node, not an error.
     */
    private suspend fun samplePulse(generation: Long) {
        val client = rpc?.takeIf {
            clientAllowed(_state.value.status, listenerVerified, node.isAlive())
        } ?: return
        val totals = pulseCall { client.netTotals() }
        val peers = pulseCall { client.peers() }
        if (totals == null && peers == null) return
        val at = SystemClock.elapsedRealtime()
        val addresses = peers?.associate { it.nodeId to it.address }.orEmpty()
        val pings = peers?.filter { it.pingMs > 0.0 }?.associate { it.nodeId to it.pingMs }.orEmpty()
        val events = pulseParser.parse(pulseTail?.readNew().orEmpty(), at).map { event ->
            event.copy(
                peerAddress = addresses[event.peerId] ?: event.peerAddress,
                // The round trip Core measured for that peer, shown on the
                // accepted-transaction and pong lines. Never a number made up
                // per message: the log stamps whole seconds.
                pingMs = pings[event.peerId] ?: event.pingMs
            )
        }
        val pulse = pulseEngine.update(at, totals, peers, events)
        updateIfCurrent(generation) { it.copy(pulse = pulse) }
    }

    /** One pulse RPC call, with a transient failure reported as null. */
    private suspend fun <T> pulseCall(block: suspend () -> T): T? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }

    private suspend fun refresh() {
        // One pass at a time (see [RefreshGate]): the poll loop, a peer action and
        // a snapshot action all ask for a refresh, and two overlapping passes
        // would write the same state from replies that can arrive in either
        // order. A request that arrives while a pass is running is dropped - the
        // running pass is asking the same node a moment later.
        refreshGate.run { refreshPass() }
    }

    private suspend fun refreshPass() {
        val client = rpc ?: return
        // The lifecycle generation this pass is about. A start or stop that
        // happens while the requests below are in flight takes the next number,
        // and this pass then writes nothing: its reply describes a daemon that
        // has already been stopped or replaced.
        val generation = lifecycle.current()
        val status = _state.value.status
        if (!node.isAlive()) {
            if ((status == NodeStatus.STARTING || status == NodeStatus.RUNNING) &&
                isCurrent(generation)
            ) {
                handleUnexpectedExit(generation)
            }
            return
        }
        if (!listenerVerified) {
            // Before the first request of this start: the credentials are only
            // sent to a listener that belongs to the daemon just launched. The
            // free-port check ended before the daemon bound the endpoint, so
            // this is the moment the port could have changed hands.
            when (node.listenerOwner(client.port)) {
                SocketOwner.OURS -> listenerVerified = true
                SocketOwner.NOT_LISTENING -> {
                    // Core opens its RPC server late in startup (after the block
                    // index is loaded, which takes a while on a phone). Nothing
                    // to talk to yet, and nothing to complain about - until the
                    // startup grace has passed, when a daemon that is alive but
                    // never binds is a stuck one.
                    val warming = System.currentTimeMillis() - startedAt < STARTUP_GRACE_MS
                    updateIfCurrent(generation) {
                        it.copy(
                            status = NodeStatus.STARTING,
                            detail = if (warming) {
                                "Warming up the node"
                            } else {
                                "RPC is not answering (the port never opened)"
                            },
                            rpcReachable = false
                        )
                    }
                    return
                }
                SocketOwner.FOREIGN -> {
                    if (isCurrent(generation)) handleForeignPort(generation, null)
                    return
                }
                SocketOwner.UNKNOWN -> {
                    // The owner of the port could not be established, even with
                    // the fallback (no PID, or no bind evidence in this start's
                    // log), so the credentials are withheld here too (the same
                    // fail-closed rule as [listenerProvedOurs]). A daemon that
                    // just started can take a moment to show its /proc entry, so
                    // the poll loop simply asks again; past the startup grace a
                    // port that stays unaccounted for is reported instead of used.
                    val warming = System.currentTimeMillis() - startedAt < STARTUP_GRACE_MS
                    updateIfCurrent(generation) {
                        it.copy(
                            status = NodeStatus.STARTING,
                            detail = if (warming) {
                                "Warming up the node"
                            } else {
                                "The RPC port could not be confirmed as this node's"
                            },
                            rpcReachable = false
                        )
                    }
                    return
                }
            }
        }
        try {
            val chain = client.blockchainInfo()
            val network = client.networkInfo()
            val mempool = client.mempoolInfo()
            val uptime = client.uptime()
            val now = System.currentTimeMillis()
            // A header chain that has not been committed yet reports headers = 0
            // and 0.00% over RPC, so the real position is read from debug.log
            // (throttled: the log line is written several times per second).
            val headerSync = when {
                chain.headers > 0L -> null
                now - lastHeaderLogRead >= HEADER_LOG_INTERVAL_MS -> {
                    lastHeaderLogRead = now
                    val log = NodePaths.readTail(
                        NodePaths.debugLog(appContext, settings.state.value.network),
                        HEADER_LOG_LINES
                    )
                    HeaderSync.latest(log)
                }
                else -> _state.value.headerSync
            }
            val peers = if (now - lastPeerRefresh > 4_000) {
                lastPeerRefresh = now
                client.peers()
            } else {
                _state.value.peers
            }
            val chainStates = runCatching { client.chainStates() }.getOrDefault(emptyList())
            // The answers above are from this generation's daemon. If the user
            // pressed STOP meanwhile, they must not be written as RUNNING.
            updateIfCurrent(generation) {
                it.copy(
                    status = NodeStatus.RUNNING,
                    detail = if (chain.initialBlockDownload) "Initial block download" else null,
                    blockchain = chain,
                    headerSync = headerSync,
                    network = network,
                    mempool = mempool,
                    uptimeSeconds = uptime,
                    peers = peers,
                    chainStates = chainStates,
                    rpcReachable = true,
                    lastUpdated = now,
                    pid = node.pid(),
                    networkLabel = SystemState.networkLabel(appContext)
                )
            }
            if (runner == null && settings.state.value.archives) scope.launch {
                mutex.withLock {
                    if (isCurrent(generation) && _state.value.status == NodeStatus.RUNNING) {
                        // Core still holds the block for bad that it took back for the saved state.
                        marks.steppedBack?.let { block ->
                            client.call("reconsiderblock", listOf(block), timeoutMs = RECONSIDER_TIMEOUT_MS)
                            marks.steppedBack = null
                        }
                        beginArchiving(client)
                    }
                }
            }
        } catch (error: RpcException) {
            if (error.code == HTTP_UNAUTHORIZED || error.code == HTTP_FORBIDDEN) {
                // Something answered on the RPC port and refused this start's
                // credentials, which exist only in this process.
                if (isCurrent(generation)) handleForeignPort(generation, error.code)
                return
            }
            val elapsed = System.currentTimeMillis() - startedAt
            val withinGrace = elapsed < STARTUP_GRACE_MS
            // A transient failure must not walk a RUNNING node back to STARTING
            // ([statusAfterTransientRpcFailure]); the detail line still tells
            // the truth, and the next poll clears it when Core answers again.
            val running = status == NodeStatus.RUNNING
            when (error.code) {
                // Core is loading the block index and says so. That is the
                // startup the screen already describes, never an error, and it
                // is asked again on the next poll.
                RpcCode.IN_WARMUP -> updateIfCurrent(generation) {
                    it.copy(
                        status = statusAfterTransientRpcFailure(status, withinStartupGrace = true),
                        detail = if (running) "RPC is busy (${error.message})" else "Warming up the node",
                        rpcReachable = false
                    )
                }
                // No HTTP answer at all: within the startup grace that is still
                // the warm-up, after it the daemon is not answering.
                RpcCode.TRANSPORT -> updateIfCurrent(generation) {
                    it.copy(
                        status = statusAfterTransientRpcFailure(status, withinStartupGrace = withinGrace),
                        detail = when {
                            running -> "RPC did not answer (${error.message}). Retrying."
                            withinGrace -> "Warming up the node"
                            else -> "RPC is not answering (${error.message})"
                        },
                        rpcReachable = false
                    )
                }
                // Core answered, and the answer was an error (RPC_MISC_ERROR or
                // an HTTP status): the node is up, so the line is shown as it is
                // rather than being mistaken for a slow start.
                else -> updateIfCurrent(generation) {
                    it.copy(
                        detail = "bitcoind answered with an error: ${error.message}",
                        rpcReachable = false
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Polling failed: ${error.message}")
            updateIfCurrent(generation) { it.copy(rpcReachable = false) }
        }
    }

    /**
     * The RPC port is not this app's to use: it either answers with a refusal
     * for this start's credential pair ([code]) or its listening socket belongs
     * to some other process.
     *
     * The pair was generated for this start alone and never left the app, so the
     * daemon it launched is not the one holding the port: another process took
     * it after it was verified free. Authentication the app never sent is no
     * leak. The node moves to a verified free port once, and the retry is
     * limited by [autoRetried] so a port that keeps changing hands ends in a
     * clear error instead of a start loop.
     */
    private fun handleForeignPort(generation: Long, code: Int?) {
        pollJob?.cancel()
        pollJob = null
        scope.launch {
            mutex.withLock {
                // The reply came from an endpoint this start could not account
                // for, but this is only that start's problem while it is still
                // the current one and the node is meant to run: a STOP that ran
                // meanwhile has already published STOPPED and cleared the state,
                // and writing ERROR over it described a node the user had just
                // stopped (versionCode 20).
                if (!isCurrent(generation) || !settings.state.value.shouldRun) return@withLock
                val retry = !autoRetried && settings.state.value.shouldRun
                if (retry) {
                    autoRetried = true
                    node.killStrayProcesses()
                    _state.update {
                        it.copy(
                            status = NodeStatus.STARTING,
                            detail = "Another app is answering on the RPC port. Retrying on a free port.",
                            rpcReachable = false,
                            pid = null
                        )
                    }
                    beginStartLocked(settings.state.value)
                } else {
                    fail(
                        "Port ${_state.value.rpcPort} is " +
                            if (code != null) {
                                "answering, but not with this node's credentials (HTTP $code)."
                            } else {
                                "held by another process that is not this node."
                            } +
                            " Another app holds it. Stop the other app or restart the phone, " +
                            "then press START NODE."
                    )
                }
            }
        }
    }

    /**
     * The daemon is gone. If it died because its RPC port was taken, restart it
     * once on a verified free port; otherwise report the exact Core line.
     */
    private fun handleUnexpectedExit(generation: Long) {
        // The poll loop that found the daemon gone is retired at once, so no
        // second pass can enter here again while the restart is being decided.
        pollJob?.cancel()
        pollJob = null
        val detail = node.describeExit(settings.state.value.network)
        val portProblem = detail.contains("Unable to bind", true) ||
            detail.contains("Unable to start HTTP server", true) ||
            detail.contains("already running", true)
        scope.launch {
            mutex.withLock {
                // Same rule as [handleForeignPort]: an exit noticed by a start
                // that has since been stopped is not an ERROR, and a node the
                // user stopped must not be restarted by the retry below.
                if (!isCurrent(generation) || !settings.state.value.shouldRun) return@withLock
                if (node.isAlive()) return@withLock
                if (stopAt != null && node.endedByItself()) {
                    // It is where its state can be saved.
                    endArchiving()
                    marks.saving = stopAt
                    beginStartLocked(settings.state.value)
                    return@withLock
                }
                // Read and set under the same lock as every other start, so two
                // exits cannot both decide they are the one retry.
                // Android ends processes of apps that are not on the screen when it needs
                // memory. A daemon that had been running well is started again; it goes on
                // from the coins it wrote last.
                val ranWell = System.currentTimeMillis() - startedAt > RAN_WELL_MS
                if (ranWell) restarts = 0
                val worked = ranWell || _state.value.status == NodeStatus.RUNNING
                val restart = !portProblem && (worked || restarts > 0) && restarts < MOST_RESTARTS
                val retry = (!autoRetried && portProblem && settings.state.value.shouldRun) || restart
                if (retry) {
                    if (restart) restarts++ else autoRetried = true
                    Log.w(TAG, "bitcoind ended: $detail")
                    endArchiving()
                    node.killStrayProcesses()
                    _state.update {
                        it.copy(
                            status = NodeStatus.STARTING,
                            detail = if (restart) "bitcoind was ended. Starting it again." else "RPC port was busy. Retrying on a free port.",
                            rpcReachable = false,
                            pid = null
                        )
                    }
                    beginStartLocked(settings.state.value)
                } else {
                    fail(friendlyFailure(detail, _state.value.rpcPort))
                }
            }
        }
    }

    private fun friendlyFailure(coreMessage: String, port: Int): String {
        val message = node.cleanLogLine(coreMessage)
        return when {
            message.contains("Unable to bind", true) || message.contains("already running", true) ->
                "Port $port is held by another process on this phone, and moving to a free port did not " +
                    "work either. Stop the other node app, or restart the phone, then press START NODE. " +
                    "Core said: $message"
            message.contains("Unable to start HTTP server", true) ->
                "bitcoind could not open its RPC server. Core said: $message"
            message.contains("Cannot obtain a lock", true) ->
                "Another bitcoind is using the same data directory. Restart the app so it can be cleared. " +
                    "Core said: $message"
            else -> message
        }
    }

    private suspend fun stopProcess(graceful: Boolean) {
        // A stop: a reply that is already on its way must not resurrect RUNNING.
        lifecycle.next()
        endSaving()
        pollJob?.cancel()
        pollJob = null
        stopPulse()
        // The daemon takes the guard's network pause with it: a start begins with
        // the network on, which Core does by itself, so a recorded pause from this
        // run would be a lie about the next one (versionCode 26).
        if (settings.state.value.thermalPause) settings.setThermalPause(false)
        // The guard's state belongs to the daemon that just went away; a tick that
        // is midway through its step must not write it back.
        thermalLock.withLock { thermalState = ThermalState() }
        if (!node.isAlive()) {
            endArchiving()
            node.destroy()
            rpc = null
            return
        }
        if (runner != null) {
            _state.update { it.copy(status = NodeStatus.STOPPING, detail = "Finishing the block that is being archived") }
            endArchiving()
        }
        _state.update { it.copy(status = NodeStatus.STOPPING, detail = "Stopping bitcoind") }
        val client = rpc
        // A stop request is Basic Auth: it goes out only when the daemon is the
        // one listening on the port. If the endpoint changed hands, the process
        // is terminated without handing anyone the password.
        val maySend = client != null && listenerProvedOurs(client.port, node.pid())
        if (graceful && maySend) {
            // While Core is loading it refuses every request, this one too. It does listen to
            // a signal then, and ends in the same good order.
            val accepted = runCatching { client.stop() }
                .onFailure { Log.i(TAG, "bitcoind refused the request to stop and gets a signal: ${it.message}") }.isSuccess
            // It writes its coins before it exits, and a phone's flash needs its time
            // for that. Ending it earlier loses no block, but repeats work.
            if (accepted) node.awaitExit(EXIT_WAIT_SECONDS) else node.terminateGracefully(node.ownDaemonPids(), EXIT_WAIT_SECONDS)
            node.destroy()
        } else {
            // The endpoint is not proven to be this node's, so nothing is told the
            // password. A signal needs none, and Core ends in good order on it too:
            // it writes its coins, so nothing has to be validated twice.
            if (graceful) node.terminateGracefully(node.ownDaemonPids(), EXIT_WAIT_SECONDS)
            node.killStrayProcesses()
            node.destroy()
        }
        rpc = null
    }

    // --- Peer actions ------------------------------------------------------

    fun disconnectPeer(address: String) {
        scope.launch {
            val client = client() ?: return@launch
            runCatching { client.disconnectNode(address) }
                .onFailure { error ->
                    _state.update { it.copy(message = "Disconnect failed: ${error.message}") }
                }
                .onSuccess {
                    _state.update { it.copy(message = "Disconnected $address") }
                    refreshOnceNow()
                }
        }
    }

    fun banPeer(address: String, host: String, hours: Long = 24) {
        scope.launch {
            val client = client() ?: return@launch
            // Core wants a prefix for IPv6 subnets (2001:db8::1/128).
            val subnet = if (host.contains(':') && !host.contains('/')) "$host/128" else host
            runCatching { client.setBan(subnet, "add", hours * 3_600) }
                .onFailure { error ->
                    _state.update { it.copy(message = "Ban failed: ${error.message}") }
                }
                .onSuccess {
                    runCatching { client.disconnectNode(address) }
                    _state.update {
                        it.copy(message = "Banned $host for $hours hours")
                    }
                    refreshOnceNow()
                }
        }
    }

    fun refreshOnceNow() {
        scope.launch { refresh() }
    }

    /**
     * Deletes the node's chain data (or the selected network's share of it).
     */
    fun wipeNodeData(
        onDone: (String) -> Unit = {},
        selectedNetworkOnly: Boolean = false
    ) {
        scope.launch {
            awaitSettings()
                mutex.withLock {
                settings.setShouldRun(false)
                stopProcess(graceful = true)
                NodeService.stopService(appContext)
                node.killStrayProcesses()
                val dir = NodePaths.dataDir(appContext)
                val network = settings.state.value.network
                val deleted = if (selectedNetworkOnly) {
                    // A Full (prune=0) rebuild only has to wipe the chain whose
                    // database is pruned: mainnet's files at the data directory
                    // root, or the network's own subdirectory - never the other
                    // networks' chains (see [NodePaths.networkChainEntries]).
                    NodePaths.networkChainEntries(dir, network).all { it.deleteRecursively() }
                } else {
                    dir.deleteRecursively().also { dir.mkdirs() }
                }
                _state.update {
                    it.copy(
                        status = NodeStatus.STOPPED,
                        detail = null,
                        config = settings.state.value,
                        blockchain = null,
                        headerSync = null,
                        network = null,
                        mempool = null,
                        peers = emptyList(),
                        chainStates = emptyList(),
                        uptimeSeconds = null,
                        rpcReachable = false,
                        pid = null,
                        portNote = null,
                        serviceError = null,
                        effectiveRpcPort = settings.state.value.network.rpcPort,
                        effectiveP2pPort = settings.state.value.network.p2pPort,
                        message = when {
                            deleted && selectedNetworkOnly ->
                                "${network.label} chain data deleted. The next start downloads this chain again from genesis."
                            deleted -> "Node data deleted."
                            else -> "Node data could not be fully deleted."
                        }
                    )
                }
                onDone(_state.value.message ?: "")
            }
        }
    }

    /**
     * Switches to `prune=0` on a phone whose blocks were already pruned.
     *
     * Core keeps a flag for "a block file has been deleted" and refuses to open
     * such a database as an unpruned node ("You need to rebuild the database
     * using -reindex to go back to unpruned mode"). The chain data is therefore
     * deleted - SETTINGS asks first - and the next start downloads the chain
     * again from genesis. Only the selected network's chain is deleted: the
     * fifth review found the wipe taking the other networks' chains with it,
     * whose data the pruned flag does not concern at all.
     */
    fun rebuildChainAsFull() {
        // The setting is written first and the wipe is only requested once the
        // write is on disk; both are IO work, so neither runs on the caller's
        // thread (versionCode 20).
        scope.launch {
            settings.setPruneMb(0)
            wipeNodeData(selectedNetworkOnly = true)
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    /** Last lines of the running network's debug.log, for the settings dialog. */
    fun debugLog(maxLines: Int = 400): String {
        val network = settings.state.value.network
        val text = NodePaths.readTail(NodePaths.debugLog(appContext, network), maxLines)
        return text.ifBlank { "No log yet. Start the node to create one." }
    }

    fun debugLogPath(): String = NodePaths.debugLog(appContext, settings.state.value.network).absolutePath

    /** Kept for callers that only want the tail. */
    fun tailLog(): String = debugLog()

    private fun launchService() {
        val intent = Intent(appContext, NodeService::class.java)
        runCatching {
            ContextCompat.startForegroundService(appContext, intent)
        }.onSuccess {
            // A start that worked retires the warning an earlier one left.
            _state.update { it.copy(serviceError = null) }
        }.onFailure { error ->
            // A refusal here means the node runs without the foreground service
            // that keeps it alive: Android may reclaim the process while the
            // screen is off, and the app used to say nothing about it (versionCode
            // 22). Android 12+ refuses a start that comes from the background
            // with ForegroundServiceStartNotAllowedException, which this reports
            // like any other failure.
            Log.w(TAG, "Foreground service could not be started: ${error.message}")
            _state.update { it.copy(serviceError = serviceErrorMessage(error)) }
        }
    }
}
