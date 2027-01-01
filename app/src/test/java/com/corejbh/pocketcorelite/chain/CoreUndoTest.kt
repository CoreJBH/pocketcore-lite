package com.corejbh.pocketcorelite.chain

import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreUndoTest {
    /** Amounts from Core's own test, compress_tests.cpp, and what its CompressAmount makes of them. */
    @Test
    fun amountsAreUnpackedLikeInCore() {
        for ((value, packed) in listOf(0L to 0x0L, 1L to 0x1L, 1_000_000L to 0x7L, 100_000_000L to 0x9L, 5_000_000_000L to 0x32L, 2_100_000_000_000_000L to 0x1406f40L)) {
            assertEquals(packed, FakeCore.pack(value))
            assertEquals(value, CoreUndo.amount(packed))
        }
        val random = Random(3)
        repeat(20_000) {
            val value = (random.nextLong() ushr 1) % 2_100_000_000_000_000L / listOf(1L, 1000L, 100_000_000L)[it % 3] * listOf(1L, 1000L, 100_000_000L)[it % 3]
            assertEquals(value, CoreUndo.amount(FakeCore.pack(value)))
        }
    }

    @Test
    fun keysAreWrittenOutAgain() {
        // The key of the first block's coinbase.
        val x = "678afdb0fe5548271967f1a67130b7105cd6a828e03909a67962e0ea1f61deb6".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val y = "49f6bc3f4cef38c4f35504e51ec112de5c384df7ba0b8d578a4c702b6bf11d5f".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(1)
        out.write(2)
        for (kind in listOf(5, 3)) {
            FakeCore.number(out, 9 * 2 + 1)
            out.write(0)
            FakeCore.number(out, FakeCore.pack(5_000_000_000L))
            out.write(kind)
            out.write(x)
        }
        val (whole, short) = CoreUndo.parse(out.toByteArray()).single()
        assertEquals(9L, whole.height)
        assertEquals(true, whole.coinbase)
        assertEquals(5_000_000_000L, whole.output.value)
        assertArrayEquals(byteArrayOf(65, 4) + x + y + 0xac.toByte(), whole.output.scriptPubKey)
        assertArrayEquals(byteArrayOf(33, 3) + x + 0xac.toByte(), short.output.scriptPubKey)
    }
}
