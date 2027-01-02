package com.corejbh.pocketcorelite.archive

/** How much of the recent history can be read without a connection. */
enum class PhoneHistory(val blocks: Int) {
    /** A week, in Bitcoin's own format. */
    WEEK(1008),

    /** Thirty days: the newest two days as they came, the rest as copies of archive files. */
    MONTH(4320)
}

/**
 * What a phone needs that has followed the chain to its end, at today's height.
 * These are estimates, for choosing a limit before there is a chain on the phone.
 * The largest part is the list of unspent coins that Bitcoin Core keeps, as
 * measured on phones that run PocketCore. The rest follows from measurements on
 * mainnet (docs/lean-archive.md, height 982,478).
 */
object PhoneBudget {
    private const val COINS = 12_300_000_000L
    private const val RECENT_BLOCK = 1_800_000L
    /** An archived block with what it needs from older ones. */
    private const val COPIED_BLOCK = 1_100_000L
    private const val FIXED = (768L shl 20) + 500_000_000 + 79_000_000 + 10_000_000
    private const val PACKS = 2 * (64L shl 20)
    private const val SPARE = 500_000_000L
    private const val WAITING = 640L shl 20
    private const val LEAST_RECENT = 288

    /** The outlines of all older blocks, estimated from the 975 blocks of docs/lean-archive.md. They grow by 1.7 GB a year. */
    const val OUTLINES = 19_300_000_000L

    /**
     * The limits a phone can be given. The first is enough for most of the way, but
     * not for the end: Core's coins alone outgrow it. Then the node stops taking
     * blocks and says so, and a higher limit lets it go on. Below [USUAL_LIMIT] not
     * all outlines fit at the end. The oldest ones go first, and the node goes on.
     */
    val LIMITS = listOf(10_000_000_000, 20_000_000_000, 30_000_000_000, 40_000_000_000, 60_000_000_000)

    /** What a phone gets when nobody has chosen. */
    const val USUAL_LIMIT = 40_000_000_000L

    fun plan(history: PhoneHistory, limitBytes: Long) = PhonePlan(
        recentBlocks = if (history == PhoneHistory.WEEK) history.blocks else LEAST_RECENT,
        leastRecentBlocks = LEAST_RECENT,
        copiedBlocks = if (history == PhoneHistory.WEEK) 0 else history.blocks,
        limitBytes = limitBytes
    )

    /** What is used on an ordinary day, without the outlines. */
    fun usual(history: PhoneHistory): Long = COINS + FIXED + PACKS / 2 + blocks(history)

    /** The most that is used, without the outlines: while Core tidies its coins, and while the place is behind. */
    fun most(history: PhoneHistory): Long = most(blocks(history))

    /** How many of the newest days certainly fit, and how many on an ordinary day. */
    fun days(limitBytes: Long): IntRange {
        fun fit(room: Long) = ((LEAST_RECENT + maxOf(0, room) / COPIED_BLOCK) / 144).toInt().coerceAtMost(PhoneHistory.MONTH.blocks / 144)
        val ordinary = COINS + COINS / 20 + FIXED + PACKS / 2 + LEAST_RECENT * RECENT_BLOCK + SPARE
        return fit(limitBytes - least)..fit(limitBytes - ordinary)
    }

    /** Below this even the smallest share of the newest blocks does not fit at today's height. */
    val least: Long = most(LEAST_RECENT * RECENT_BLOCK)

    private fun most(blocks: Long) = COINS + COINS / 10 + FIXED + PACKS + WAITING + blocks + SPARE

    private fun blocks(history: PhoneHistory): Long = when (history) {
        PhoneHistory.WEEK -> history.blocks * RECENT_BLOCK
        PhoneHistory.MONTH -> LEAST_RECENT * RECENT_BLOCK + (history.blocks - LEAST_RECENT) * COPIED_BLOCK
    }
}
