package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Hashes
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Finds the public key an ECDSA signature was made with.
 *
 * A spend of a pay-to-key-hash coin carries a signature and the key. The key is
 * redundant: the signature and the signed message determine it up to two
 * candidates, and the hash in the coin being spent says which one. The archive
 * therefore leaves such keys out, and this object puts them back.
 *
 * This is reading code. It handles public data only, so it is written for
 * clarity and speed, not for constant time. It must never see a private key.
 */
object KeyRecovery {
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val GX = Fe.of(BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16))
    private val GY = Fe.of(BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16))
    private const val G_WINDOW = 7
    private const val R_WINDOW = 5

    /** Odd multiples of the generator, built once on first use. */
    private val gTable: Array<Point> by lazy { oddMultiples(Point(GX, GY, Fe.ONE), 1 shl (G_WINDOW - 2)) }

    /**
     * The serialized key among the candidates that [matches] accepts, or null.
     * Compressed and uncompressed forms are both offered.
     */
    fun recover(r: ByteArray, s: ByteArray, message: ByteArray, matches: (ByteArray) -> Boolean): ByteArray? =
        if (NativeKeys.isLoaded) recoverFast(r, s, message, matches) else recoverHere(r, s, message, matches)

    private fun recoverFast(r: ByteArray, s: ByteArray, message: ByteArray, matches: (ByteArray) -> Boolean): ByteArray? {
        val signature = r + s
        val full = ByteArray(65)
        // 2 and 3 stand for the rare case that the real coordinate is r + n.
        for (id in 0..3) {
            if (!NativeKeys.recover(signature, id, message, full)) continue
            val compressed = full.copyOf(33)
            compressed[0] = if (full[64].toInt() and 1 == 1) 3 else 2
            if (matches(compressed)) return compressed
            if (matches(full)) return full
        }
        return null
    }

    internal fun recoverHere(r: ByteArray, s: ByteArray, message: ByteArray, matches: (ByteArray) -> Boolean): ByteArray? {
        val rn = BigInteger(1, r)
        val sn = BigInteger(1, s)
        if (rn.signum() == 0 || rn >= N || sn.signum() == 0 || sn >= N) return null
        val inverse = rn.modInverse(N)
        val fromR = sn.multiply(inverse).mod(N)
        val fromG = BigInteger(1, message).multiply(inverse).mod(N)
        val generatorPart = multiply(gTable, fromG, G_WINDOW)
        var x = rn
        // r is an x coordinate reduced modulo the group order, so on very rare
        // occasions the real coordinate is r + n.
        while (x < P) {
            liftX(Fe.of(x))?.let { point ->
                val nonce = multiply(oddMultiples(point, 1 shl (R_WINDOW - 2)), fromR, R_WINDOW)
                for (candidate in arrayOf(nonce, nonce.negate())) {
                    val key = candidate.add(generatorPart.negate())
                    if (key.isInfinity) continue
                    val (kx, ky) = key.affine()
                    val compressed = ByteArray(33)
                    compressed[0] = if (ky.isOdd()) 3 else 2
                    kx.copyInto(compressed, 1)
                    if (matches(compressed)) return compressed
                    val full = ByteArray(65)
                    full[0] = 4
                    kx.copyInto(full, 1)
                    ky.copyInto(full, 33)
                    if (matches(full)) return full
                }
            }
            x = x.add(N)
        }
        return null
    }

    /** The y coordinate that goes with [x] and has the given parity, or null when x is not on the curve. */
    fun decompress(x: ByteArray, odd: Boolean): ByteArray? {
        if (NativeKeys.isLoaded) {
            val y = ByteArray(32)
            return if (NativeKeys.decompress(byteArrayOf(if (odd) 3 else 2) + x, y)) y else null
        }
        return decompressHere(x, odd)
    }

    internal fun decompressHere(x: ByteArray, odd: Boolean): ByteArray? {
        val value = BigInteger(1, x)
        if (value >= P) return null
        val y = liftX(Fe.of(value))?.y ?: return null
        val out = ByteArray(32)
        (if (y.isOdd() == odd) y else y.negate()).copyInto(out, 0)
        return out
    }

    fun hash160(bytes: ByteArray): ByteArray = Ripemd160.digest(Hashes.sha256(bytes))

    private fun liftX(x: Fe): Point? {
        val square = x.sqr().mul(x).add(Fe.SEVEN)
        val y = square.sqrt()
        return if (y.sqr() == square) Point(x, y, Fe.ONE) else null
    }

    private fun oddMultiples(point: Point, count: Int): Array<Point> {
        val twice = point.double()
        val out = ArrayList<Point>(count)
        out.add(point)
        while (out.size < count) out.add(out.last().add(twice))
        return out.toTypedArray()
    }

    private fun multiply(odd: Array<Point>, scalar: BigInteger, window: Int): Point {
        val digits = nonAdjacentForm(scalar, window)
        var sum = Point.INFINITY
        for (index in digits.indices.reversed()) {
            sum = sum.double()
            val digit = digits[index]
            if (digit > 0) sum = sum.add(odd[digit shr 1])
            if (digit < 0) sum = sum.add(odd[(-digit) shr 1].negate())
        }
        return sum
    }

    private fun nonAdjacentForm(scalar: BigInteger, window: Int): IntArray {
        val digits = IntArray(scalar.bitLength() + 1)
        val modulus = 1 shl window
        var rest = scalar
        var index = 0
        while (rest.signum() != 0) {
            val zeros = rest.lowestSetBit
            rest = rest.shiftRight(zeros)
            index += zeros
            var digit = rest.toInt() and (modulus - 1)
            if (digit >= modulus / 2) digit -= modulus
            digits[index] = digit
            rest = rest.subtract(BigInteger.valueOf(digit.toLong()))
        }
        return digits
    }

    /** A curve point in Jacobian coordinates. */
    private class Point(val x: Fe, val y: Fe, val z: Fe) {
        val isInfinity: Boolean get() = z.isZero()

        fun negate() = Point(x, y.negate(), z)

        fun double(): Point {
            if (isInfinity || y.isZero()) return INFINITY
            val a = x.sqr()
            val b = y.sqr()
            val c = b.sqr()
            val d = x.add(b).sqr().sub(a).sub(c).twice()
            val e = a.twice().add(a)
            val nx = e.sqr().sub(d.twice())
            val ny = e.mul(d.sub(nx)).sub(c.twice().twice().twice())
            return Point(nx, ny, y.mul(z).twice())
        }

        fun add(other: Point): Point {
            if (isInfinity) return other
            if (other.isInfinity) return this
            val zz = z.sqr()
            val otherZz = other.z.sqr()
            val u1 = x.mul(otherZz)
            val u2 = other.x.mul(zz)
            val s1 = y.mul(otherZz).mul(other.z)
            val s2 = other.y.mul(zz).mul(z)
            val h = u2.sub(u1)
            val r = s2.sub(s1)
            if (h.isZero()) return if (r.isZero()) double() else INFINITY
            val hh = h.sqr()
            val hhh = hh.mul(h)
            val v = u1.mul(hh)
            val nx = r.sqr().sub(hhh).sub(v.twice())
            return Point(nx, r.mul(v.sub(nx)).sub(s1.mul(hhh)), z.mul(other.z).mul(h))
        }

        fun affine(): Pair<Fe, Fe> {
            val inverse = z.invert()
            val square = inverse.sqr()
            return Pair(x.mul(square), y.mul(square).mul(inverse))
        }

        companion object {
            val INFINITY = Point(Fe.ONE, Fe.ONE, Fe.ZERO)
        }
    }

    /** An element of the secp256k1 field: eight 32-bit limbs, little-endian, always reduced. */
    private class Fe(private val v: IntArray) {
        fun isZero(): Boolean = v.all { it == 0 }
        fun isOdd(): Boolean = v[0] and 1 == 1

        override fun equals(other: Any?): Boolean = other is Fe && v.contentEquals(other.v)
        override fun hashCode(): Int = v.contentHashCode()

        fun add(o: Fe): Fe {
            val out = IntArray(8)
            var carry = 0L
            for (i in 0 until 8) {
                carry += (v[i].toLong() and M) + (o.v[i].toLong() and M)
                out[i] = carry.toInt()
                carry = carry ushr 32
            }
            return reduced(out, carry)
        }

        fun sub(o: Fe): Fe {
            val out = IntArray(8)
            var borrow = 0L
            for (i in 0 until 8) {
                borrow += (v[i].toLong() and M) - (o.v[i].toLong() and M)
                out[i] = borrow.toInt()
                borrow = borrow shr 32
            }
            if (borrow != 0L) {
                // Adding p is subtracting 2^256 - p from the wrapped value.
                var b = -FOLD_LOW
                for (i in 0 until 8) {
                    b += out[i].toLong() and M
                    if (i == 1) b -= 1
                    out[i] = b.toInt()
                    b = b shr 32
                }
            }
            return Fe(out)
        }

        fun twice() = add(this)
        fun negate() = if (isZero()) this else ZERO.sub(this)

        fun mul(o: Fe): Fe {
            val wide = IntArray(16)
            for (i in 0 until 8) {
                val a = v[i].toLong() and M
                var carry = 0L
                for (j in 0 until 8) {
                    carry += a * (o.v[j].toLong() and M) + (wide[i + j].toLong() and M)
                    wide[i + j] = carry.toInt()
                    carry = carry ushr 32
                }
                wide[i + 8] = carry.toInt()
            }
            return fold(wide)
        }

        fun sqr() = mul(this)

        /** x^((p + 1) / 4), a square root when one exists. */
        fun sqrt(): Fe {
            val (x223, x22, x2) = ladder()
            return x223.pow2(23).mul(x22).pow2(6).mul(x2).pow2(2)
        }

        fun invert(): Fe {
            val (x223, x22, x2) = ladder()
            return x223.pow2(23).mul(x22).pow2(5).mul(this).pow2(3).mul(x2).pow2(2).mul(this)
        }

        private fun pow2(times: Int): Fe {
            var out = this
            repeat(times) { out = out.sqr() }
            return out
        }

        private fun ladder(): Triple<Fe, Fe, Fe> {
            val x2 = sqr().mul(this)
            val x3 = x2.sqr().mul(this)
            val x6 = x3.pow2(3).mul(x3)
            val x9 = x6.pow2(3).mul(x3)
            val x11 = x9.pow2(2).mul(x2)
            val x22 = x11.pow2(11).mul(x11)
            val x44 = x22.pow2(22).mul(x22)
            val x88 = x44.pow2(44).mul(x44)
            val x176 = x88.pow2(88).mul(x88)
            val x220 = x176.pow2(44).mul(x44)
            return Triple(x220.pow2(3).mul(x3), x22, x2)
        }

        fun copyInto(target: ByteArray, offset: Int) {
            for (i in 0 until 32) target[offset + 31 - i] = (v[i / 4] ushr (8 * (i % 4))).toByte()
        }

        companion object {
            private const val M = 0xffffffffL
            private const val FOLD_LOW = 0x3d1L
            private val PRIME = intArrayOf(-0x3d1, -2, -1, -1, -1, -1, -1, -1)
            val ZERO = Fe(IntArray(8))
            val ONE = Fe(IntArray(8).also { it[0] = 1 })
            val SEVEN = Fe(IntArray(8).also { it[0] = 7 })

            fun of(value: BigInteger): Fe = Fe(IntArray(8) { value.shiftRight(32 * it).toInt() })

            /** 2^256 is 2^32 + 977 modulo p, so the high half folds onto the low half. */
            private fun fold(wide: IntArray): Fe {
                val out = IntArray(8)
                var carry = 0L
                for (i in 0 until 8) {
                    carry += (wide[i].toLong() and M) + (wide[i + 8].toLong() and M) * FOLD_LOW
                    if (i > 0) carry += wide[i + 7].toLong() and M
                    out[i] = carry.toInt()
                    carry = carry ushr 32
                }
                return reduced(out, carry + (wide[15].toLong() and M))
            }

            private fun reduced(out: IntArray, overflow: Long): Fe {
                var high = overflow
                while (high != 0L) {
                    var carry = high * FOLD_LOW
                    val shifted = high
                    for (i in 0 until 8) {
                        carry += out[i].toLong() and M
                        if (i == 1) carry += shifted
                        out[i] = carry.toInt()
                        carry = carry ushr 32
                    }
                    high = carry
                }
                if (atLeastPrime(out)) {
                    var borrow = 0L
                    for (i in 0 until 8) {
                        borrow += (out[i].toLong() and M) - (PRIME[i].toLong() and M)
                        out[i] = borrow.toInt()
                        borrow = borrow shr 32
                    }
                }
                return Fe(out)
            }

            private fun atLeastPrime(value: IntArray): Boolean {
                for (i in 7 downTo 0) {
                    val order = Integer.compareUnsigned(value[i], PRIME[i])
                    if (order != 0) return order > 0
                }
                return true
            }
        }
    }
}

/** RIPEMD-160, which Android's providers do not offer. */
internal object Ripemd160 {
    private val R1 = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
        7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
        3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12,
        1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2,
        4, 0, 5, 9, 7, 12, 2, 10, 14, 1, 3, 8, 11, 6, 15, 13
    )
    private val R2 = intArrayOf(
        5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12,
        6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
        15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13,
        8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14,
        12, 15, 10, 4, 1, 5, 8, 7, 6, 2, 13, 14, 0, 3, 9, 11
    )
    private val S1 = intArrayOf(
        11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8,
        7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
        11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5,
        11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12,
        9, 15, 5, 11, 6, 8, 13, 12, 5, 12, 13, 14, 11, 8, 5, 6
    )
    private val S2 = intArrayOf(
        8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6,
        9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
        9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5,
        15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8,
        8, 5, 12, 9, 12, 5, 14, 6, 8, 13, 6, 5, 15, 13, 11, 11
    )
    private val K1 = intArrayOf(0, 0x5a827999, 0x6ed9eba1, 0x8f1bbcdc.toInt(), 0xa953fd4e.toInt())
    private val K2 = intArrayOf(0x50a28be6, 0x5c4dd124, 0x6d703ef3, 0x7a6d76e9, 0)

    fun digest(message: ByteArray): ByteArray {
        val length = message.size
        val padded = message.copyOf((length + 9 + 63) / 64 * 64)
        padded[length] = 0x80.toByte()
        for (i in 0 until 8) padded[padded.size - 8 + i] = ((length.toLong() * 8) ushr (8 * i)).toByte()
        val h = intArrayOf(0x67452301, 0xefcdab89.toInt(), 0x98badcfe.toInt(), 0x10325476, 0xc3d2e1f0.toInt())
        val x = IntArray(16)
        for (block in 0 until padded.size / 64) {
            for (i in 0 until 16) {
                val at = block * 64 + i * 4
                x[i] = (padded[at].toInt() and 0xff) or ((padded[at + 1].toInt() and 0xff) shl 8) or
                    ((padded[at + 2].toInt() and 0xff) shl 16) or ((padded[at + 3].toInt() and 0xff) shl 24)
            }
            val left = h.copyOf()
            val right = h.copyOf()
            for (j in 0 until 80) {
                round(left, f(j / 16, left) + x[R1[j]] + K1[j / 16], S1[j])
                round(right, f(4 - j / 16, right) + x[R2[j]] + K2[j / 16], S2[j])
            }
            val t = h[1] + left[2] + right[3]
            h[1] = h[2] + left[3] + right[4]
            h[2] = h[3] + left[4] + right[0]
            h[3] = h[4] + left[0] + right[1]
            h[4] = h[0] + left[1] + right[2]
            h[0] = t
        }
        return ByteArray(20) { (h[it / 4] ushr (8 * (it % 4))).toByte() }
    }

    private fun f(group: Int, s: IntArray): Int = when (group) {
        0 -> s[1] xor s[2] xor s[3]
        1 -> (s[1] and s[2]) or (s[1].inv() and s[3])
        2 -> (s[1] or s[2].inv()) xor s[3]
        3 -> (s[1] and s[3]) or (s[2] and s[3].inv())
        else -> s[1] xor (s[2] or s[3].inv())
    }

    private fun round(s: IntArray, mixed: Int, shift: Int) {
        val t = Integer.rotateLeft(s[0] + mixed, shift) + s[4]
        s[0] = s[4]
        s[4] = s[3]
        s[3] = Integer.rotateLeft(s[2], 10)
        s[2] = s[1]
        s[1] = t
    }
}

/** The message a signature signs, for the two hashing schemes key-hash spends use. */
internal class SignatureHash(private val tx: com.corejbh.pocketcorelite.core.Transaction) {
    private var prevouts: ByteArray? = null
    private var sequences: ByteArray? = null
    private var outputs: ByteArray? = null

    fun legacy(input: Int, scriptCode: ByteArray, sighash: Int): ByteArray {
        val base = sighash and 0x1f
        if (base == SINGLE && input >= tx.outputs.size) return ByteArray(32).also { it[0] = 1 }
        val sink = Sink()
        sink.int(tx.version)
        val anyone = sighash and ANYONE != 0
        sink.compact(if (anyone) 1 else tx.inputs.size)
        for (index in tx.inputs.indices) {
            if (anyone && index != input) continue
            val item = tx.inputs[index]
            sink.bytes(item.prevTxid)
            sink.int(item.prevVout)
            if (index == input) {
                sink.compact(scriptCode.size)
                sink.bytes(scriptCode)
            } else {
                sink.compact(0)
            }
            sink.int(if (index != input && (base == NONE || base == SINGLE)) 0 else item.sequence)
        }
        when (base) {
            NONE -> sink.compact(0)
            SINGLE -> {
                sink.compact(input + 1)
                for (index in 0 until input) {
                    sink.long(-1L)
                    sink.compact(0)
                }
                sink.output(tx.outputs[input])
            }
            else -> {
                sink.compact(tx.outputs.size)
                tx.outputs.forEach(sink::output)
            }
        }
        sink.int(tx.lockTime)
        sink.int(sighash)
        return sink.hash()
    }

    /** BIP 143, for version 0 witness programs. */
    fun segwit(input: Int, scriptCode: ByteArray, amount: Long, sighash: Int): ByteArray {
        val base = sighash and 0x1f
        val anyone = sighash and ANYONE != 0
        val zero = ByteArray(32)
        val sink = Sink()
        sink.int(tx.version)
        sink.bytes(
            if (anyone) zero else prevouts ?: Sink().also { s ->
                tx.inputs.forEach { s.bytes(it.prevTxid); s.int(it.prevVout) }
            }.hash().also { prevouts = it }
        )
        sink.bytes(
            if (anyone || base == NONE || base == SINGLE) zero else sequences ?: Sink().also { s ->
                tx.inputs.forEach { s.int(it.sequence) }
            }.hash().also { sequences = it }
        )
        val item = tx.inputs[input]
        sink.bytes(item.prevTxid)
        sink.int(item.prevVout)
        sink.compact(scriptCode.size)
        sink.bytes(scriptCode)
        sink.long(amount)
        sink.int(item.sequence)
        sink.bytes(
            when {
                base == NONE -> zero
                base == SINGLE -> if (input < tx.outputs.size) Sink().also { it.output(tx.outputs[input]) }.hash() else zero
                else -> outputs ?: Sink().also { s -> tx.outputs.forEach(s::output) }.hash().also { outputs = it }
            }
        )
        sink.int(tx.lockTime)
        sink.int(sighash)
        return sink.hash()
    }

    /** Hashes as it goes, so a transaction with thousands of inputs needs no large buffer. */
    private class Sink {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val small = ByteArray(9)

        fun bytes(value: ByteArray) = digest.update(value)

        fun int(value: Int) {
            for (i in 0 until 4) small[i] = (value ushr (8 * i)).toByte()
            digest.update(small, 0, 4)
        }

        fun long(value: Long) {
            for (i in 0 until 8) small[i] = (value ushr (8 * i)).toByte()
            digest.update(small, 0, 8)
        }

        fun compact(value: Int) {
            when {
                value < 0xfd -> digest.update(value.toByte())
                value <= 0xffff -> {
                    digest.update(0xfd.toByte())
                    digest.update(value.toByte())
                    digest.update((value ushr 8).toByte())
                }
                else -> {
                    digest.update(0xfe.toByte())
                    int(value)
                }
            }
        }

        fun output(value: com.corejbh.pocketcorelite.core.TxOutput) {
            long(value.value)
            compact(value.scriptPubKey.size)
            bytes(value.scriptPubKey)
        }

        fun hash(): ByteArray = Hashes.sha256(digest.digest())
    }

    companion object {
        const val NONE = 2
        const val SINGLE = 3
        const val ANYONE = 0x80
    }
}
