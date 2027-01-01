package com.corejbh.pocketcorelite.node

import com.corejbh.pocketcorelite.bitcoind.ArchiveProgress

/*
 * What the four tabs draw, as plain values.
 *
 * These are PocketCore's own screen models, field for field: no RPC parsing, no
 * process, no Android type. NodeBridge fills them from the node.
 */

enum class NodeStatus { STOPPED, WAITING, STARTING, RUNNING, STOPPING, ERROR }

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
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = true,
    val torProxy: Boolean = false,
    val syncProfile: SyncProfile = SyncProfile.BALANCED,
    val thermalGuard: Boolean = true,
    /** Another phone adds to the archive, and this one keeps only its newest blocks. */
    val follows: Boolean = false
) {
    /** Mainnet goes into the archive. The test networks keep their newest blocks and nothing else. */
    val archives: Boolean get() = network == BitcoinNetwork.MAINNET && !follows
}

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

/** Everything the NODE, SYNC and EXPLORE tabs read about the node. */
data class NodeUiState(
    val status: NodeStatus = NodeStatus.STOPPED,
    val detail: String? = null,
    val config: NodeSettingsState = NodeSettingsState(),
    val blockchain: BlockchainInfo? = null,
    val network: NetworkInfo? = null,
    val peers: List<PeerInfo> = emptyList(),
    val chainStates: List<ChainStateInfo> = emptyList(),
    val binaryVersion: String = "",
    val pid: Int? = null,
    val message: String? = null,
    val portNote: String? = null,
    val serviceError: String? = null,
    val pulse: LivePulse = LivePulse(),
    val thermal: ThermalStatus = ThermalStatus(),
    val archive: ArchiveProgress = ArchiveProgress()
) {
    val blocks: Long get() = blockchain?.blocks ?: 0L
    val headers: Long get() = blockchain?.headers ?: 0L
    val progress: Double get() = blockchain?.verificationProgress ?: 0.0
    val isSyncing: Boolean
        get() = blockchain?.initialBlockDownload == true || status == NodeStatus.STARTING
    val snapshotActive: Boolean get() = chainStates.any { it.snapshot }
    val thermalActive: Boolean get() = thermal.enabled && thermal.phase != ThermalPhase.NORMAL
}
