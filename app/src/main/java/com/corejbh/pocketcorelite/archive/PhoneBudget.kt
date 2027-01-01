package com.corejbh.pocketcorelite.archive

/** How much of the recent history can be read without a connection. */
enum class PhoneHistory(val blocks: Int) {
    /** A week, in Bitcoin's own format. */
    WEEK(1008),

    /** Thirty days: the newest two days as they came, the rest as copies of archive files. */
    MONTH(4320)
}

/**
 * What a phone that holds today's whole chain needs. These are estimates from
 * measurements on mainnet (docs/lean-archive.md, height 982,478), for choosing a
 * limit before there is a chain on the phone. [PhoneStorage.use] has the real sizes.
 */
object PhoneBudget {
    private const val COINS = 5_800_000_000L
    private const val RECENT_BLOCK = 1_800_000L
    /** An archived block with what it needs from older ones. */
    private const val COPIED_BLOCK = 1_100_000L
    private const val FIXED = (768L shl 20) + 79_000_000 + 10_000_000
    private const val PACKS = 2 * (64L shl 20)
    private const val LEAST_RECENT = 288

    /** The limits a phone can be given. */
    val LIMITS = listOf(10_000_000_000, 14_000_000_000, 20_000_000_000)

    fun plan(history: PhoneHistory, limitBytes: Long) = PhonePlan(
        recentBlocks = if (history == PhoneHistory.WEEK) history.blocks else LEAST_RECENT,
        leastRecentBlocks = LEAST_RECENT,
        copiedBlocks = if (history == PhoneHistory.WEEK) 0 else history.blocks,
        limitBytes = limitBytes
    )

    /** What is used on an ordinary day. */
    fun usual(history: PhoneHistory): Long = COINS + FIXED + PACKS / 2 + blocks(history)

    /** The most that is used: the coin table before it is tidied, and one part of it written twice. */
    fun most(history: PhoneHistory): Long = most(blocks(history))

    /** How many of the newest days certainly fit, and how many on an ordinary day. */
    fun days(limitBytes: Long): IntRange {
        fun fit(room: Long) = ((LEAST_RECENT + maxOf(0, room) / COPIED_BLOCK) / 144).toInt().coerceAtMost(PhoneHistory.MONTH.blocks / 144)
        val ordinary = COINS + COINS / 16 + FIXED + PACKS / 2 + LEAST_RECENT * RECENT_BLOCK + PhonePlan().spareBytes
        return fit(limitBytes - least)..fit(limitBytes - ordinary)
    }

    /** Below this even the smallest share does not fit, so no limit under it is offered. */
    val least: Long = most(LEAST_RECENT * RECENT_BLOCK)

    private fun most(blocks: Long) = COINS + COINS / 6 + COINS * 7 / 6 / 16 + FIXED + PACKS + blocks + PhonePlan().spareBytes

    private fun blocks(history: PhoneHistory): Long = when (history) {
        PhoneHistory.WEEK -> history.blocks * RECENT_BLOCK
        PhoneHistory.MONTH -> LEAST_RECENT * RECENT_BLOCK + (history.blocks - LEAST_RECENT) * COPIED_BLOCK
    }
}
