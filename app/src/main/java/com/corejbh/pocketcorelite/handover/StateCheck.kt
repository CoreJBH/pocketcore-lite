package com.corejbh.pocketcorelite.handover

/** What the daemon answers about the state it was given. Hashes are as they are printed. */
interface StateSource {
    fun tip(): Long
    fun hashAt(height: Long): String
    /** Reads through all coins. Takes minutes on a phone. */
    fun coins(): Coins

    class Coins(val height: Long, val blockHash: String, val hash: String)
}

/** A height whose coins Bitcoin Core's developers and its reviewers know by their hash. It is part of Core's source. */
data class KnownState(val height: Long, val blockHash: String, val coinsHash: String)

/**
 * Decides whether a state from another phone may be used.
 *
 * Core itself reads every coin and hashes them. The result has to be the hash that
 * stands in Core's own source for this height, the one it also demands of a
 * snapshot. The block hash at this height fixes all blocks before it. So neither
 * the other phone nor the place, nor this app's own files there, have to be trusted.
 */
object StateCheck {
    /** What is wrong, in a sentence for the owner, or null when everything is right. */
    fun problem(known: KnownState, source: StateSource): String? {
        val tip = source.tip()
        if (tip != known.height) return "it ends at block $tip and not at block ${known.height}"
        val block = source.hashAt(known.height)
        if (!block.equals(known.blockHash, ignoreCase = true)) return "its block ${known.height} is $block and not ${known.blockHash}"
        val coins = source.coins()
        if (coins.height != known.height || !coins.blockHash.equals(known.blockHash, ignoreCase = true)) return "its coins belong to another block"
        if (!coins.hash.equals(known.coinsHash, ignoreCase = true)) return "its coins have the hash ${coins.hash} and not ${known.coinsHash}"
        return null
    }
}
