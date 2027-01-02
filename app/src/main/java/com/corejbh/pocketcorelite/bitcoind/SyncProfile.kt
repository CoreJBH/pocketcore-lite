package com.corejbh.pocketcorelite.bitcoind

/**
 * How hard the daemon is allowed to work on this phone.
 *
 * A phone validator has no fan and shares its cores and RAM with everything
 * else the user is doing, so the same daemon that runs flat out on a desktop is
 * a hand warmer here. The three profiles are the same Bitcoin Core with
 * different resource ceilings, written into `bitcoin.conf` on every start
 * ([NodeConfig]):
 *
 *  - [scriptThreads] is Core's `par`: how many threads verify signatures. It is
 *    the setting that decides how much of the CPU a sync takes.
 *  - [dbcacheMb] is the block / UTXO cache. A bigger cache means fewer disk
 *    reads while blocks are connected, and more RAM taken from the phone.
 *  - [maxConnections] and [maxMempoolMb] keep the peer set and the mempool from
 *    growing into what a phone cannot afford.
 *  - [blocksOnly] stops the node relaying other people's transactions
 *    (`blocksonly=1`). It still validates every block, still accepts a
 *    transaction the user broadcasts through the app's own RPC, and stops the
 *    constant small traffic of an unconfirmed-transaction relay.
 *
 * [BALANCED] is the default and keeps the values versionCode 25 wrote, except
 * that `par` is now named instead of left to Core's own auto-detection (which
 * picks one thread per core, up to fifteen): four threads sync a phone quickly
 * without taking every core from the screen. Existing chain data, the wallet-less
 * setup and the package are untouched by any of this - a profile only changes
 * what the next start passes to the daemon.
 */
enum class SyncProfile(
    val label: String,
    val scriptThreads: Int,
    val dbcacheMb: Int,
    val maxConnections: Int,
    val maxMempoolMb: Int,
    val blocksOnly: Boolean,
    /** Frames that the archiver works on at the same time. */
    val archiveWorkers: Int,
    /** One sentence for the settings card. */
    val summary: String
) {
    ECO(
        label = "Eco",
        scriptThreads = 1,
        dbcacheMb = 64,
        maxConnections = 4,
        maxMempoolMb = 20,
        blocksOnly = true,
        archiveWorkers = 1,
        summary = "One verification thread, a 64 MB cache, 4 peers and block-only " +
            "traffic. Slowest to sync and the coolest to hold; best on battery."
    ),
    BALANCED(
        label = "Balanced",
        scriptThreads = 4,
        dbcacheMb = 128,
        maxConnections = 8,
        maxMempoolMb = 50,
        blocksOnly = false,
        archiveWorkers = 2,
        summary = "Four verification threads, a 128 MB cache and 8 peers - the " +
            "values PocketCore uses. A phone you " +
            "keep using while it syncs."
    ),
    FULL(
        label = "Full",
        scriptThreads = 8,
        dbcacheMb = 256,
        maxConnections = 12,
        maxMempoolMb = 100,
        blocksOnly = false,
        archiveWorkers = 3,
        summary = "Eight verification threads, a 256 MB cache and 12 peers. Fastest " +
            "sync and the most heat; best while charging or on a phone kept for the node."
    );

    /** The line the settings card shows under the chips. */
    fun toggles(): String = buildString {
        append("par=$scriptThreads")
        append(", dbcache=$dbcacheMb")
        append(", maxconnections=$maxConnections")
        append(", maxmempool=$maxMempoolMb")
        if (blocksOnly) append(", blocksonly=1")
    }

    companion object {
        /** The stored profile, or [BALANCED] for a name this build does not know. */
        fun fromName(value: String?): SyncProfile =
            entries.firstOrNull { it.name == value } ?: BALANCED
    }
}
