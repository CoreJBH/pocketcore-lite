package com.corejbh.pocketcorelite.handover

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StateCheckTest {
    private val known = KnownState(840_000, "00ab".repeat(16), "cd".repeat(32))

    private class Source(val tip: Long, val block: String, val height: Long, val coinsBlock: String, val hash: String) : StateSource {
        override fun tip() = tip
        override fun hashAt(height: Long) = block
        override fun coins() = StateSource.Coins(height, coinsBlock, hash)
    }

    private fun source(
        tip: Long = known.height, block: String = known.blockHash, height: Long = known.height,
        coinsBlock: String = known.blockHash, hash: String = known.coinsHash
    ) = Source(tip, block, height, coinsBlock, hash)

    @Test
    fun onlyWhatCoreKnowsPasses() {
        assertNull(StateCheck.problem(known, source()))
        assertNull(StateCheck.problem(known, source(hash = known.coinsHash.uppercase())))
        assertNotNull(StateCheck.problem(known, source(tip = known.height + 1)))
        assertNotNull(StateCheck.problem(known, source(tip = known.height - 1)))
        assertNotNull(StateCheck.problem(known, source(block = "11".repeat(32))))
        assertNotNull(StateCheck.problem(known, source(height = 1)))
        assertNotNull(StateCheck.problem(known, source(coinsBlock = "11".repeat(32))))
        assertNotNull(StateCheck.problem(known, source(hash = known.coinsHash.dropLast(1) + "0")))
        assertNotNull(StateCheck.problem(known, source(hash = "")))
    }
}
