package com.corejbh.pocketcorelite.bitcoind

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/** The three Bitcoin networks a node can run on. */
enum class BitcoinNetwork(
    val label: String,
    val chainArg: String,
    val rpcPort: Int,
    val p2pPort: Int,
    val dataSubdir: String
) {
    MAINNET("Mainnet", "main", 8332, 8333, ""),
    SIGNET("Signet", "signet", 38332, 38333, "signet"),
    TESTNET4("Testnet4", "testnet4", 48332, 48333, "testnet4");

    companion object {
        fun fromName(value: String?): BitcoinNetwork =
            entries.firstOrNull { it.name == value } ?: MAINNET
    }
}

/** Everything the user can change, mirrored in memory for the UI. */
data class NodeSettingsState(
    val network: BitcoinNetwork = BitcoinNetwork.MAINNET,
    val pruneMb: Int = 550,
    /** On by default: building the archive moves hundreds of gigabytes in both directions. */
    val wifiOnly: Boolean = true,
    /** On by default: validating the whole chain keeps the phone busy for days. */
    val chargingOnly: Boolean = true,
    /**
     * Peer connections through Orbot's SOCKS5 proxy at 127.0.0.1:9050.
     *
     * A node that answers its own DNS and connects straight out hands its
     * address to every peer it meets; the proxy is the phone's way of not doing
     * that. It is off by default because the node cannot reach a peer at all
     * while Orbot is not running.
     */
    val torProxy: Boolean = false,
    /**
     * How much of this phone the daemon may use: `par`, `dbcache`, peers and
     * mempool ([SyncProfile]). [SyncProfile.BALANCED] is the default because it
     * is what the app wrote before the profiles existed.
     */
    val syncProfile: SyncProfile = SyncProfile.BALANCED,
    /**
     * The automatic thermal guard ([ThermalGuard]). On by default: the default
     * has to be the state that protects a phone whose owner never opens this
     * screen, and turning it off is one switch away.
     */
    val thermalGuard: Boolean = true,
    /**
     * The guard was the one that switched the P2P network off, and has not put it
     * back yet.
     *
     * Written when the guard pauses and cleared when it resumes, it is what lets a
     * pause survive the app process being killed: a fresh process reads
     * `networkactive=false` from a daemon that outlived it, and without this it
     * could not tell the guard's own pause from a network the user switched off
     * (versionCode 26). Nothing else reads it.
     */
    val thermalPause: Boolean = false,
    val rpcUser: String = "",
    val rpcPassword: String = "",
    val shouldRun: Boolean = false,
    val descriptorInput: String = "",
    val descriptorNormalized: String? = null,
    /** Another phone writes the archive, and this one only reads it. */
    val follows: Boolean = false
) {
    /** The archive holds mainnet. The test networks keep their newest blocks and nothing else. */
    val archives: Boolean get() = network == BitcoinNetwork.MAINNET && !follows
}

/**
 * Small persisted settings store. Values are read once and then kept in a
 * StateFlow so the UI and the foreground service always agree.
 *
 * The secrets - the RPC user and password pair and the watch-only descriptor -
 * are kept in [SecretStore] (AES-256-GCM under a Keystore key), migrated from the
 * plaintext SharedPreferences values of earlier builds.
 *
 * **Reading is not the constructor's job.** The constructor touches nothing: the
 * state starts at the defaults and [load] fills it in. Reading this store on a
 * cold start means a preference file and, for the secrets, Keystore cipher
 * operations, and the eighth review found exactly that running on the main
 * thread inside `NodeController.init` - on the frame where the activity or the
 * service starts. [NodeController] therefore calls [load] once on
 * `Dispatchers.IO` and holds every action that depends on the settings until it
 * has finished, so no start can be built from the defaults.
 *
 * The setters, [setDescriptor] and [rotateCredentials] are `suspend`: every one
 * of them ends in a preference write and a republished state, and both belong on
 * `Dispatchers.IO`. They used to be plain functions called from the Compose
 * callbacks, which ran `commit()` - a synchronous disk write - on the frame that
 * drew the switch the user had just flipped (versionCode 20). [writeLock]
 * serializes them, so the start path's [rotateCredentials] and the UI's save of
 * a descriptor cannot publish a state built from a half-applied pair of values.
 *
 * Every write is [SharedPreferences.Editor.commit]. These values decide what the
 * next start runs and what the running daemon authenticates with, so a write
 * that returns has to be on disk: `apply()` returns first and writes later, and
 * a process that dies in that window would lose the rotated RPC pair or the
 * network choice it just announced.
 */
@SuppressLint("ApplySharedPref")
class NodeSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secrets = SecretStore(prefs)
    private val _state = MutableStateFlow(NodeSettingsState())
    val state: StateFlow<NodeSettingsState> = _state

    /** One write at a time, so the state is never built from a mixed edit. */
    private val writeLock = Mutex()

    /**
     * True once [load] has read what this process has stored.
     *
     * Until then [state] holds the defaults, which are not what the user chose:
     * a start built from them would run mainnet for someone who selected signet.
     */
    @Volatile
    var loaded: Boolean = false
        private set

    /**
     * Reads the stored settings and publishes them. Runs off the main thread
     * (`Dispatchers.IO`) from [NodeController.init].
     */
    suspend fun load() {
        writeLock.withLock {
            withContext(Dispatchers.IO) { _state.value = read() }
            loaded = true
        }
    }

    /**
     * The stored state. Only called on `Dispatchers.IO` ([load] and [edit]): it
     * reads a preference file and, for the secrets, the Keystore.
     */
    private fun read(): NodeSettingsState {
        val user = readRpcUser()
        return NodeSettingsState(
            network = BitcoinNetwork.fromName(prefs.getString(KEY_NETWORK, null)),
            pruneMb = prefs.getInt(KEY_PRUNE, 550),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            chargingOnly = prefs.getBoolean(KEY_CHARGING_ONLY, true),
            torProxy = prefs.getBoolean(KEY_TOR_PROXY, false),
            syncProfile = SyncProfile.fromName(prefs.getString(KEY_SYNC_PROFILE, null)),
            thermalGuard = prefs.getBoolean(KEY_THERMAL_GUARD, true),
            thermalPause = prefs.getBoolean(KEY_THERMAL_PAUSE, false),
            rpcUser = user,
            rpcPassword = readPassword(),
            shouldRun = prefs.getBoolean(KEY_SHOULD_RUN, false),
            descriptorInput = secrets.read(KEY_DESCRIPTOR_INPUT) ?: "",
            descriptorNormalized = secrets.read(KEY_DESCRIPTOR_NORMALIZED),
            follows = prefs.getBoolean(KEY_FOLLOWS, false)
        )
    }

    /**
     * The RPC user, sealed by [SecretStore] like the password.
     *
     * The user half of a Basic Auth pair is not a secret on its own, but stored
     * in the clear it names the credential the password belongs to and sits in a
     * preference file any component the app's preferences are shared with can
     * read; the pair is therefore kept the same way (versionCode 21). A value
     * written in the clear by a build before this one is read once and
     * re-encrypted in place by [SecretStore.read], so the stored node settings of
     * an upgraded app keep working - the daemon is started with the same pair it
     * was started with before.
     *
     * A user is generated only when nothing is stored at all. An entry that
     * exists but cannot be opened right now (a Keystore that did not answer) is
     * not replaced: a start that rotated the pair would write the new one before
     * the conf the daemon reads, and the empty answer until then is a value no
     * request carries (the same rule as [readPassword]).
     */
    private fun readRpcUser(): String {
        secrets.read(KEY_RPC_USER)?.let { return it }
        if (!secretMissing(prefs.contains(KEY_RPC_USER_ENCRYPTED), prefs.contains(KEY_RPC_USER))) return ""
        return generateToken(16).also { secrets.write(KEY_RPC_USER, it) }
    }

    /**
     * The RPC password, generated only when nothing is stored yet.
     *
     * A password is generated for a fresh install and never because a read
     * failed: an entry that exists but cannot be opened right now (a Keystore
     * that did not answer) used to be replaced by a newly generated value and
     * written over it, which changed the pair a running daemon authenticates
     * with while the ciphertext that would have decrypted was still there. The
     * stored entry decides, and the empty answer it gives until the next read
     * succeeds is a value nothing sends: a start rotates the pair before it
     * writes the conf, and the orphan stop skips a blank password
     * (versionCode 20).
     */
    private fun readPassword(): String {
        secrets.read(KEY_RPC_PASSWORD)?.let { return it }
        // A value from a build before versionCode 9 is plaintext, and its entry
        // is not the encrypted one: only a store with neither has no password.
        if (!secretMissing(prefs.contains(KEY_RPC_PASSWORD_ENCRYPTED), prefs.contains(KEY_RPC_PASSWORD))) return ""
        return generateToken(32).also { secrets.write(KEY_RPC_PASSWORD, it) }
    }

    suspend fun setNetwork(network: BitcoinNetwork) = edit { putString(KEY_NETWORK, network.name) }

    suspend fun setFollows(value: Boolean) = edit { putBoolean(KEY_FOLLOWS, value) }

    suspend fun setPruneMb(value: Int) = edit { putInt(KEY_PRUNE, value) }

    suspend fun setWifiOnly(value: Boolean) = edit { putBoolean(KEY_WIFI_ONLY, value) }

    suspend fun setChargingOnly(value: Boolean) = edit { putBoolean(KEY_CHARGING_ONLY, value) }

    suspend fun setTorProxy(value: Boolean) = edit { putBoolean(KEY_TOR_PROXY, value) }

    suspend fun setSyncProfile(profile: SyncProfile) = edit { putString(KEY_SYNC_PROFILE, profile.name) }

    suspend fun setThermalGuard(value: Boolean) = edit { putBoolean(KEY_THERMAL_GUARD, value) }

    /** Records whether the network is off because the thermal guard paused it. */
    suspend fun setThermalPause(value: Boolean) = edit { putBoolean(KEY_THERMAL_PAUSE, value) }

    suspend fun setShouldRun(value: Boolean) = edit { putBoolean(KEY_SHOULD_RUN, value) }

    /**
     * Remembered so the watch-only scan survives a restart.
     *
     * A descriptor describes the user's addresses - which coins are theirs - so
     * it goes through [SecretStore] instead of a plain SharedPreferences entry.
     * A blank value is removed rather than stored, and the plaintext keys of
     * earlier builds are dropped by [SecretStore.write] on the first save.
     */
    suspend fun setDescriptor(input: String, normalized: String?) = writeLock.withLock {
        withContext(Dispatchers.IO) {
            if (input.isBlank()) {
                secrets.remove(KEY_DESCRIPTOR_INPUT)
            } else {
                secrets.write(KEY_DESCRIPTOR_INPUT, input)
            }
            if (normalized.isNullOrBlank()) {
                secrets.remove(KEY_DESCRIPTOR_NORMALIZED)
            } else {
                secrets.write(KEY_DESCRIPTOR_NORMALIZED, normalized)
            }
            // Nothing is left for the plain keys of builds before versionCode 13.
            prefs.edit().remove(KEY_DESCRIPTOR_INPUT).remove(KEY_DESCRIPTOR_NORMALIZED).commit()
            _state.value = read()
        }
        Unit
    }

    /** A new credential pair, used when an RPC port had to be left to another app. */
    suspend fun rotateCredentials() = writeLock.withLock {
        withContext(Dispatchers.IO) {
            // Both halves go through the same sealed store (versionCode 21).
            secrets.write(KEY_RPC_USER, generateToken(16))
            secrets.write(KEY_RPC_PASSWORD, generateToken(32))
            _state.value = read()
        }
        Unit
    }

    /** Applies one settings change and republishes the whole state. */
    private suspend fun edit(change: android.content.SharedPreferences.Editor.() -> Unit) {
        writeLock.withLock {
            withContext(Dispatchers.IO) {
                prefs.edit().apply(change).commit()
                _state.value = read()
            }
        }
    }

    companion object {
        const val PREFS = "pocketcore_settings"
        private const val KEY_NETWORK = "network"
        private const val KEY_FOLLOWS = "follows"
        private const val KEY_PRUNE = "prune_mb"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CHARGING_ONLY = "charging_only"
        private const val KEY_TOR_PROXY = "tor_proxy"
        private const val KEY_SYNC_PROFILE = "sync_profile"
        private const val KEY_THERMAL_GUARD = "thermal_guard"
        private const val KEY_THERMAL_PAUSE = "thermal_pause"
        private const val KEY_RPC_USER = "rpc_user"

        /** The name [SecretStore] writes the encrypted user under. */
        private const val KEY_RPC_USER_ENCRYPTED = "rpc_user_enc"
        private const val KEY_RPC_PASSWORD = "rpc_password"

        /** The name [SecretStore] writes the encrypted password under. */
        private const val KEY_RPC_PASSWORD_ENCRYPTED = "rpc_password_enc"
        private const val KEY_SHOULD_RUN = "should_run"
        private const val KEY_DESCRIPTOR_INPUT = "descriptor_input"
        private const val KEY_DESCRIPTOR_NORMALIZED = "descriptor_normalized"

        private const val ALPHABET =
            "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun generateToken(length: Int): String {
            val random = SecureRandom()
            val builder = StringBuilder(length)
            repeat(length) { builder.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
            return builder.toString()
        }
    }
}
