package com.corejbh.pocketcorelite.bitcoind

import org.json.JSONArray
import org.json.JSONObject

/** A block of values coming from getblockchaininfo. */
data class BlockchainInfo(
    val chain: String,
    val blocks: Long,
    val headers: Long,
    val verificationProgress: Double,
    val initialBlockDownload: Boolean,
    val sizeOnDisk: Long,
    val pruned: Boolean,
    val pruneHeight: Long,
    val pruneTargetSize: Long,
    val bestBlockHash: String,
    val difficulty: Double,
    val time: Long
) {
    companion object {
        fun from(json: JSONObject) = BlockchainInfo(
            chain = json.optString("chain", "main"),
            blocks = json.optLong("blocks"),
            headers = json.optLong("headers"),
            verificationProgress = json.optDouble("verificationprogress", 0.0),
            initialBlockDownload = json.optBoolean("initialblockdownload", true),
            sizeOnDisk = json.optLong("size_on_disk"),
            pruned = json.optBoolean("pruned"),
            pruneHeight = json.optLong("pruneheight"),
            pruneTargetSize = json.optLong("prune_target_size"),
            bestBlockHash = json.optString("bestblockhash", ""),
            difficulty = json.optDouble("difficulty", 0.0),
            time = json.optLong("time")
        )
    }
}

/** A block of values coming from getnetworkinfo. */
data class NetworkInfo(
    val version: Long,
    val subversion: String,
    val protocolVersion: Long,
    val connections: Int,
    val connectionsIn: Int,
    val connectionsOut: Int,
    val networkActive: Boolean,
    val relayFee: Double,
    val timeOffset: Long
) {
    companion object {
        fun from(json: JSONObject) = NetworkInfo(
            version = json.optLong("version"),
            subversion = json.optString("subversion", ""),
            protocolVersion = json.optLong("protocolversion"),
            connections = json.optInt("connections"),
            connectionsIn = json.optInt("connections_in"),
            connectionsOut = json.optInt("connections_out"),
            networkActive = json.optBoolean("networkactive", true),
            relayFee = json.optDouble("relayfee", 0.0),
            timeOffset = json.optLong("timeoffset")
        )
    }
}

/** A block of values coming from getmempoolinfo. */
data class MempoolInfo(
    val transactions: Int,
    val bytes: Long,
    val usage: Long,
    val minFee: Double
) {
    companion object {
        fun from(json: JSONObject) = MempoolInfo(
            transactions = json.optInt("size"),
            bytes = json.optLong("bytes"),
            usage = json.optLong("usage"),
            minFee = json.optDouble("mempoolminfee", 0.0)
        )
    }
}

/**
 * The daemon's own network byte counters, from `getnettotals`.
 *
 * The totals cover every socket the P2P layer has had since this daemon
 * started, so a rate is a difference between two reads - never a number Core
 * reports itself. [timeMillis] is the daemon's clock at the read, which is
 * what makes a difference attributable to the moment it was taken.
 */
data class NetTotals(
    val received: Long,
    val sent: Long,
    val timeMillis: Long
) {
    companion object {
        fun from(json: JSONObject) = NetTotals(
            received = json.optLong("totalbytesrecv"),
            sent = json.optLong("totalbytessent"),
            timeMillis = json.optLong("timemillis")
        )
    }
}

/**
 * How a peer's address is reached.
 *
 * Bitcoin Core names a Tor peer by its .onion address and an I2P peer by its
 * .b32.i2p one; everything else is an ordinary address the node dials itself.
 */
enum class PeerNetwork { CLEARNET, TOR, I2P }

/** One connected peer from getpeerinfo. */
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
    val banned: Boolean,
    val permissions: String
) {
    /** "127.0.0.1:8333" without the port, used for setban. */
    val host: String get() = when {
        address.startsWith("[") -> address.substringBefore("]").removePrefix("[")
        else -> address.substringBeforeLast(':', address)
    }

    /**
     * The network this address belongs to. Read from the name, because a Tor or
     * I2P peer has no address the country tables could look up.
     */
    val network: PeerNetwork get() = when {
        host.endsWith(".onion", ignoreCase = true) -> PeerNetwork.TOR
        host.endsWith(".i2p", ignoreCase = true) -> PeerNetwork.I2P
        else -> PeerNetwork.CLEARNET
    }

    val country: String? get() =
        if (network == PeerNetwork.CLEARNET) GeoIp.countryOf(address) else null

    val flag: String get() = Countries.flag(country)

    /** "US", "TOR" or "I2P" - the code in front of the dot on the peer row. */
    val countryLabel: String get() = when (network) {
        PeerNetwork.TOR -> "TOR"
        PeerNetwork.I2P -> "I2P"
        PeerNetwork.CLEARNET -> country ?: "--"
    }

    /** "United States", "Tor" or "I2P" - what follows that dot. */
    val countryName: String get() = when (network) {
        PeerNetwork.TOR -> "Tor"
        PeerNetwork.I2P -> "I2P"
        PeerNetwork.CLEARNET -> Countries.name(country)
    }

    companion object {
        fun list(array: JSONArray): List<PeerInfo> = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val services = buildList {
                    val names = item.optJSONArray("servicesnames")
                    if (names != null) {
                        for (position in 0 until names.length()) {
                            names.optString(position, "").takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                    if (isEmpty()) {
                        val raw = item.optString("services", "")
                        if (raw.isNotBlank()) add("services 0x$raw")
                    }
                }
                add(
                    PeerInfo(
                        nodeId = item.optInt("id", -1),
                        address = item.optString("addr", ""),
                        userAgent = item.optString("subver", ""),
                        inbound = item.optBoolean("inbound"),
                        pingMs = item.optDouble("pingtime", 0.0) * 1000.0,
                        bytesReceived = item.optLong("bytesrecv"),
                        bytesSent = item.optLong("bytessent"),
                        connectionSeconds = item.optLong("conntime").let { started ->
                            if (started <= 0) 0 else (System.currentTimeMillis() / 1000 - started)
                        },
                        services = services.joinToString(" \u00b7 "),
                        version = item.optLong("version"),
                        banned = item.optDouble("banscore", 0.0) > 0.0,
                        permissions = item.optJSONArray("permissions")?.let { list ->
                            buildList {
                                for (position in 0 until list.length()) {
                                    list.optString(position, "").takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }.joinToString(" ")
                        }.orEmpty()
                    )
                )
            }
        }
    }
}

/** One entry of getchainstates (validation chainstate or AssumeUTXO snapshot). */
data class ChainStateInfo(
    val name: String,
    val blocks: Long,
    val verificationProgress: Double,
    val snapshot: Boolean,
    val validated: Boolean,
    val baseHash: String
) {
    companion object {
        fun list(json: JSONObject): List<ChainStateInfo> {
            val array = json.optJSONArray("chainstates") ?: return emptyList()
            return buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val baseHash = item.optString("snapshot_blockhash", "")
                    val snapshot = baseHash.isNotEmpty()
                    val validated = item.optBoolean("validated", false)
                    add(
                        ChainStateInfo(
                            name = when {
                                snapshot && validated -> "Snapshot chainstate (validated)"
                                snapshot -> "Snapshot chainstate"
                                else -> "Validated chainstate"
                            },
                            blocks = item.optLong("blocks"),
                            verificationProgress = item.optDouble("verificationprogress", 0.0),
                            snapshot = snapshot,
                            validated = validated,
                            baseHash = baseHash
                        )
                    )
                }
            }
        }
    }
}
