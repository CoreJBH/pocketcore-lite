package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Hashes
import java.math.BigInteger
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Recovery is checked against signatures made here with plain BigInteger arithmetic. */
class KeyRecoveryTest {
    @Test
    fun recoversCompressedAndFullKeys() {
        val random = Random(7)
        repeat(40) { round ->
            val signer = TestSigner(random, compressed = round % 3 != 0)
            val message = ByteArray(32).also(random::nextBytes)
            val (r, s) = signer.sign(message, low = round % 2 == 0)
            val found = KeyRecovery.recover(r, s, message) { KeyRecovery.hash160(it).contentEquals(signer.keyHash) }
            assertArrayEquals(signer.key, found)
            assertArrayEquals(signer.y, KeyRecovery.decompress(signer.x, signer.y[31].toInt() and 1 == 1))
        }
    }

    @Test
    fun rejectsWhatIsNotASignature() {
        assertNull(KeyRecovery.recover(ByteArray(32), ByteArray(32) { 1 }, ByteArray(32)) { true })
        assertNull(KeyRecovery.recover(TestSigner.bytes(TestSigner.N), ByteArray(32) { 1 }, ByteArray(32)) { true })
        assertNull(KeyRecovery.decompress(ByteArray(32) { -1 }, false))
        // 5 is not the x coordinate of any point.
        assertNull(KeyRecovery.decompress(TestSigner.bytes(BigInteger.valueOf(5)), false))
    }

    @Test
    fun ripemd160MatchesItsPublishedVectors() {
        assertEquals("9c1185a5c5e9fc54612808977ee8f548b2258d31", Hashes.hex(Ripemd160.digest(ByteArray(0))))
        assertEquals("8eb208f7e05d987a9b044a8e98c6b087f15a0bfc", Hashes.hex(Ripemd160.digest("abc".toByteArray())))
        assertEquals("9b752e45573d4b39f4dbd3323cab82bf63326bfb", Hashes.hex(Ripemd160.digest("1234567890".repeat(8).toByteArray())))
    }

    @Test
    fun sipHashMatchesItsPublishedVector() {
        assertEquals(-0x5ed6359eb641ba1bL, SipHash.hash(0x0706050403020100L, 0x0f0e0d0c0b0a0908L, ByteArray(15) { it.toByte() }))
    }
}
