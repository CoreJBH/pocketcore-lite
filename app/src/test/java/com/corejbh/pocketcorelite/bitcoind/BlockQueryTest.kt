package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the block field is read as (versionCode 29).
 *
 * A block hash and a block height are both typed into one field, and the old
 * order tested for digits first: a 64-character hash made only of decimal digits
 * (which is a valid hash) was read as a height, failed to fit in a `Long` and was
 * answered "that height is too large". The hash is now recognised as itself,
 * before anything is asked of it as a number.
 */
class BlockQueryTest {

    private val numericHash = "12345678901234567890123456789012".repeat(2)

    @Test
    fun aHashOfOnlyDigitsIsAHashNotAHeight() {
        assertEquals(64, numericHash.length)
        val parsed = blockQueryOf(numericHash)
        assertTrue("a 64-character hex string is a hash", parsed is BlockQuery.Hash)
        assertEquals(numericHash, (parsed as BlockQuery.Hash).hash)
    }

    @Test
    fun aHashWithLettersIsLowercased() {
        val hash = "ABCDEF01".repeat(8)
        assertEquals(hash.lowercase(), (blockQueryOf(hash) as BlockQuery.Hash).hash)
    }

    @Test
    fun aHeightIsAHeight() {
        assertEquals(BlockQuery.Height(976_721L), blockQueryOf("976721"))
        // Whitespace around either form is trimmed.
        assertEquals(BlockQuery.Height(0L), blockQueryOf("  0 "))
    }

    @Test
    fun aHeightTooLargeForALongSaysSo() {
        val parsed = blockQueryOf("99999999999999999999")
        assertTrue(parsed is BlockQuery.Invalid)
        assertTrue((parsed as BlockQuery.Invalid).reason.contains("too large"))
    }

    @Test
    fun neitherAHashNorAHeightIsRefusedWithTheRule() {
        val parsed = blockQueryOf("not-a-block")
        assertTrue(parsed is BlockQuery.Invalid)
        assertTrue((parsed as BlockQuery.Invalid).reason.contains("64 hexadecimal"))
        assertTrue(blockQueryOf("") is BlockQuery.Invalid)
        // 64 characters that are not hexadecimal are not a hash either.
        assertTrue(blockQueryOf("z".repeat(64)) is BlockQuery.Invalid)
    }
}
