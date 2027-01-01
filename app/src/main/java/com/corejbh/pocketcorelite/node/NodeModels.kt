package com.corejbh.pocketcorelite.node

/*
 * What the four tabs draw, as plain values.
 *
 * These are PocketCore's own screen models, field for field, without the daemon
 * behind them: no RPC parsing, no process, no Android type. The screens are
 * PocketCore's too, so the day a node is put into Lite it only has to publish a
 * [NodeUiState] and implement [NodeActions]; no screen has to be redrawn.
 */

/**
 * Where the node stands.
 *
 * [NOT_INCLUDED] is the one state PocketCore does not have. STOPPED means "press
 * START", which would be untrue here: this build ships no node to start.
 */
enum class NodeStatus { NOT_INCLUDED, STOPPED, WAITING, STARTING, RUNNING, STOPPING, ERROR }

enum class BitcoinNetwork(val label: String, val chainArg: String) {
    MAINNET("Mainnet", "main"),
    SIGNET("Signet", "signet"),
    TESTNET4("Testnet4", "testnet4")
}

/** The two rooms the app can be drawn in. */
enum class AppTheme(val label: String) {
    DARK("Dark"),
    LIGHT("Light");

    companion object {
        fun fromName(value: String?): AppTheme =
            entries.firstOrNull { it.name == value } ?: DARK
    }
}

data class NodeSettingsState(
    val network: BitcoinNetwork = BitcoinNetwork.MAINNET,
    val pruneMb: Int = 550,
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
    val torProxy: Boolean = false,
    val syncProfile: SyncProfile = SyncProfile.BALANCED,
    val thermalGuard: Boolean = true
)

data class BlockchainInfo(
    val chain: String,
    val blocks: Long,
    val headers: Long,
    val verificationProgress: Double,
    val initialBlockDownload: Boolean,
    val sizeOnDisk: Long,
    val pruned: Boolean,
    val pruneHeight: Long,
    val bestBlockHash: String,
    val difficulty: Double
)

data class NetworkInfo(
    val subversion: String,
    val protocolVersion: Long,
    val connections: Int
)

/** How a peer's address is reached. */
enum class PeerNetwork { CLEARNET, TOR, I2P }

/** One connected peer. [country] is the ISO code of a clearnet address, if known. */
data class PeerInfo(
    val nodeId: Int,
    val address: String,
    val userAgent: String,
    val inbound: Boolean,
    val pingMs: Double,
    val bytesReceived: Long,
    val bytesSent: Long,
    val connectionSeconds: Long,
    val services: String,
    val version: Long,
    val permissions: String = "",
    val country: String? = null,
    val countryName: String = "Unknown"
) {
    /** The address without its port. */
    val host: String get() = when {
        address.startsWith("[") -> address.substringBefore("]").removePrefix("[")
        else -> address.substringBeforeLast(':', address)
    }

    val network: PeerNetwork get() = when {
        host.endsWith(".onion", ignoreCase = true) -> PeerNetwork.TOR
        host.endsWith(".i2p", ignoreCase = true) -> PeerNetwork.I2P
        else -> PeerNetwork.CLEARNET
    }

    /** "US", "TOR" or "I2P": the code in front of the dot on the peer row. */
    val countryLabel: String get() = when (network) {
        PeerNetwork.TOR -> "TOR"
        PeerNetwork.I2P -> "I2P"
        PeerNetwork.CLEARNET -> country ?: "--"
    }
}

/** One chainstate: the validated one, or an AssumeUTXO snapshot. */
data class ChainStateInfo(
    val name: String,
    val blocks: Long,
    val verificationProgress: Double,
    val snapshot: Boolean,
    val validated: Boolean,
    val baseHash: String
)

data class SnapshotModel(
    val path: String? = null,
    val label: String? = null,
    val sizeBytes: Long = 0L,
    val busy: Boolean = false,
    val result: String? = null,
    val error: String? = null
)

/** What a finished `dumptxoutset` reports. */
data class TxOutSetDump(
    val baseHeight: Long,
    val baseHash: String,
    val txoutsetHash: String,
    val coinsWritten: Long,
    val chainTx: Long
)

data class SnapshotExportModel(
    val busy: Boolean = false,
    val stage: String? = null,
    val fileName: String? = null,
    val bytesWritten: Long? = null,
    val dump: TxOutSetDump? = null,
    /** Height of the official checkpoint the dump was taken at. */
    val checkpointHeight: Long? = null,
    val checkpointVerified: Boolean? = null,
    val error: String? = null
)

/**
 * Heights of the newest AssumeUTXO checkpoints in Bitcoin Core 32.1, the ones
 * PocketCore names on its SYNC tab.
 */
object Checkpoints {
    fun latest(network: BitcoinNetwork): Long = when (network) {
        BitcoinNetwork.MAINNET -> 965_000L
        BitcoinNetwork.SIGNET -> 320_000L
        BitcoinNetwork.TESTNET4 -> 150_000L
    }
}

/** Everything the NODE, SYNC and EXPLORE tabs read about the node. */
data class NodeUiState(
    val status: NodeStatus = NodeStatus.NOT_INCLUDED,
    val detail: String? = null,
    val config: NodeSettingsState = NodeSettingsState(),
    val blockchain: BlockchainInfo? = null,
    val network: NetworkInfo? = null,
    val peers: List<PeerInfo> = emptyList(),
    val chainStates: List<ChainStateInfo> = emptyList(),
    val binaryVersion: String = "",
    val pid: Int? = null,
    val snapshot: SnapshotModel = SnapshotModel(),
    val snapshotExport: SnapshotExportModel = SnapshotExportModel(),
    val message: String? = null,
    val portNote: String? = null,
    val serviceError: String? = null,
    val pulse: LivePulse = LivePulse(),
    val thermal: ThermalStatus = ThermalStatus()
) {
    /** False in this build: every control that needs a node is drawn inert. */
    val included: Boolean get() = status != NodeStatus.NOT_INCLUDED
    val blocks: Long get() = blockchain?.blocks ?: 0L
    val headers: Long get() = blockchain?.headers ?: 0L
    val progress: Double get() = blockchain?.verificationProgress ?: 0.0
    val isSyncing: Boolean
        get() = blockchain?.initialBlockDownload == true || status == NodeStatus.STARTING
    val snapshotActive: Boolean get() = chainStates.any { it.snapshot }
    val thermalActive: Boolean get() = thermal.enabled && thermal.phase != ThermalPhase.NORMAL
}
