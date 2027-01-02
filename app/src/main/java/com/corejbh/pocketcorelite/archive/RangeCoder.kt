package com.corejbh.pocketcorelite.archive

/**
 * A binary arithmetic coder with adaptive bits.
 *
 * Encoder and decoder share every modelling step: a caller passes the value it
 * wants written and gets back the value that was read, and in the other
 * direction the passed value is ignored. One code path cannot disagree with
 * itself, which is what a format that must rebuild exact bytes needs.
 *
 * Each adaptive bit is two 16-bit estimates, one fast and one slow, packed into
 * an Int of [table]. Contexts are hashed into the table; a collision costs a
 * little size and never correctness.
 */
internal class RangeCoder private constructor(private val input: ByteArray?, private var position: Int, private val limit: Int) {
    val encoding: Boolean get() = input == null

    private var low = 0
    private var high = -1
    private var code = 0
    private var output = ByteArray(if (input == null) 1 shl 16 else 0)
    private var size = 0
    private val table = IntArray(1 shl TABLE_BITS).also { it.fill(HALF) }

    init {
        if (input != null) repeat(4) { code = (code shl 8) or next() }
    }

    private fun next(): Int = if (position < limit) input!![position++].toInt() and 0xff else {
        // The encoder's last bytes may be implied, but a truncated frame must not decode forever.
        if (++position > limit + 8) throw ArchiveFormatException("frame data ends too early")
        0
    }

    private fun step(probability: Int, bit: Int): Int {
        val range = (high.toLong() and MASK) - (low.toLong() and MASK)
        val split = ((low.toLong() and MASK) + ((range * probability) ushr 16)).toInt()
        val result = if (input == null) bit else if (Integer.compareUnsigned(code, split) <= 0) 1 else 0
        if (result == 1) high = split else low = split + 1
        while ((low xor high) and -0x1000000 == 0) {
            if (input == null) {
                if (size == output.size) output = output.copyOf(size * 2)
                output[size++] = (high ushr 24).toByte()
            } else {
                code = (code shl 8) or next()
            }
            low = low shl 8
            high = (high shl 8) or 0xff
        }
        return result
    }

    fun slot(context: Int, spread: Int = 0): Int =
        (((context * -0x61c88647) xor (spread * 0x2545F491)) ushr (32 - TABLE_BITS + 8)) shl 8

    private fun adaptive(index: Int, bit: Int): Int {
        val packed = table[index]
        val fast = packed ushr 16
        val slow = packed and 0xffff
        val result = step(((fast + slow) ushr 1).coerceIn(32, 65504), bit)
        table[index] = if (result == 1) {
            ((fast + ((65535 - fast) shr 4)) shl 16) or (slow + ((65535 - slow) shr 7))
        } else {
            ((fast - (fast shr 4)) shl 16) or (slow - (slow shr 7))
        }
        return result
    }

    fun flag(context: Int, value: Boolean): Boolean = adaptive(slot(context), if (value) 1 else 0) == 1

    /** A value of [bits] bits (at most 8), most significant first. */
    fun symbol(context: Int, bits: Int, value: Int): Int = tree(slot(context), bits, value)

    private fun tree(base: Int, bits: Int, value: Int): Int {
        var node = 1
        for (shift in bits - 1 downTo 0) node = (node shl 1) or adaptive(base + node, (value ushr shift) and 1)
        return node - (1 shl bits)
    }

    fun raw(bits: Int, value: Long): Long {
        var result = 0L
        for (shift in bits - 1 downTo 0) result = (result shl 1) or step(32768, ((value ushr shift) and 1L).toInt()).toLong()
        return result
    }

    /**
     * A non-negative number of any size: its bit length is modelled, then the
     * leading bits, and the rest is stored as it is.
     */
    fun number(context: Int, value: Long): Long {
        val length = tree(slot(context), 7, 64 - java.lang.Long.numberOfLeadingZeros(value))
        if (length < 2) return length.toLong()
        val modelled = minOf(length - 1, LEADING_BITS)
        val base = slot(context, length)
        var node = 1
        for (i in 0 until modelled) {
            node = (node shl 1) or adaptive(base + node, ((value ushr (length - 2 - i)) and 1L).toInt())
        }
        val rest = length - 1 - modelled
        return (node.toLong() shl rest) or raw(rest, value)
    }

    fun int(context: Int, value: Int, limit: Int = 1 shl 26): Int {
        val result = number(context, value.toLong())
        if (result !in 0..limit.toLong()) throw ArchiveFormatException("implausible count $result")
        return result.toInt()
    }

    /** Free-form bytes, predicted from the one and the two bytes before. */
    fun bytes(context: Int, value: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var before = 0
        var earlier = 0
        for (index in 0 until length) {
            val byte = if (input == null) value[index].toInt() and 0xff else 0
            val first = slot(context + 0x5000000, before + 1 + (minOf(index, 8) shl 8))
            val second = slot(context + 0x6000000, before + 1 + (earlier shl 8) + 0x10000)
            var node = 1
            for (shift in 7 downTo 0) {
                val a = table[first + node]
                val b = table[second + node]
                val pa = ((a ushr 16) + (a and 0xffff)) ushr 1
                val pb = ((b ushr 16) + (b and 0xffff)) ushr 1
                val wa = kotlin.math.abs(pa - 32768) + 1000
                val wb = kotlin.math.abs(pb - 32768) + 2000
                val mixed = (pa.toLong() * wa + pb.toLong() * wb) / (wa + wb)
                val bit = step(mixed.toInt().coerceIn(32, 65504), (byte ushr shift) and 1)
                table[first + node] = learn(a, bit)
                table[second + node] = learn(b, bit)
                node = (node shl 1) or bit
            }
            out[index] = node.toByte()
            earlier = before
            before = node and 0xff
        }
        return out
    }

    private fun learn(packed: Int, bit: Int): Int {
        val fast = packed ushr 16
        val slow = packed and 0xffff
        return if (bit == 1) {
            ((fast + ((65535 - fast) shr 3)) shl 16) or (slow + ((65535 - slow) shr 5))
        } else {
            ((fast - (fast shr 3)) shl 16) or (slow - (slow shr 5))
        }
    }

    fun finish(): ByteArray {
        check(input == null) { "only an encoder has output" }
        // Any value in [low, high] closes the stream.
        val out = output.copyOf(size + 4)
        for (i in 0 until 4) out[size + i] = (high ushr (24 - 8 * i)).toByte()
        return out
    }

    companion object {
        private const val TABLE_BITS = 20
        private const val HALF = -0x7fff8000
        private const val MASK = 0xffffffffL
        private const val LEADING_BITS = 6

        fun encoder() = RangeCoder(null, 0, 0)
        fun decoder(data: ByteArray, from: Int = 0, to: Int = data.size) = RangeCoder(data, from, to)
    }
}

class ArchiveFormatException(message: String) : RuntimeException(message)
