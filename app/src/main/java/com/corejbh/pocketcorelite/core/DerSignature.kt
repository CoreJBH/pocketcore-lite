package com.corejbh.pocketcorelite.core

/**
 * The DER signature normalization the archive format uses.
 *
 * An ECDSA signature on the wire is DER-encoded: two integers with their length
 * bytes, 71 to 73 bytes with the sighash byte. The integers are what actually
 * carries entropy; the framing around them is redundant. The archive stores the
 * two 32-byte integers and the sighash byte, and rebuilds the DER framing on
 * read - but only when rebuilding it reproduces the original bytes exactly.
 *
 * Older non-canonical encodings (pre-BIP-66 signatures, padded lengths, negative
 * integers) do not survive that rewrite, so they are stored verbatim instead:
 * the format has a raw fallback, and a signature in it is never silently
 * "normalized" into a different byte string.
 */
object DerSignature {

    /** Two 32-byte integers and the sighash type byte: 65 bytes in the archive. */
    class Compact(val r: ByteArray, val s: ByteArray, val sighash: Int)

    /** A scriptSig that is exactly one push of a signature: opcode + 65 bytes. */
    class CompactScript(val pushOpcode: Int, val signature: Compact)

    private const val TAG_INTEGER = 0x02
    private const val TAG_SEQUENCE = 0x30

    fun compact(blob: ByteArray): Compact? {
        if (blob.size < 3 + 8 + 1) return null
        val cursor = ByteCursor(blob)
        if (cursor.readByte() != TAG_SEQUENCE) return null
        val sequenceLength = cursor.readByte()
        if (sequenceLength != cursor.remaining - 1) return null
        val r = readInteger(cursor) ?: return null
        val s = readInteger(cursor) ?: return null
        if (cursor.remaining != 1) return null
        val sighash = cursor.readByte()
        val compact = Compact(leftPad32(r) ?: return null, leftPad32(s) ?: return null, sighash)
        // Only normalize what the minimal re-encoding reproduces byte for byte.
        return if (encode(compact).contentEquals(blob)) compact else null
    }

    fun encode(signature: Compact): ByteArray {
        val r = trimPositive(signature.r)
        val s = trimPositive(signature.s)
        val body = 2 + r.size + 2 + s.size
        require(body < 0x80) { "DER body too long" }
        val out = MutableByteSink(body + 3)
        out.writeByte(TAG_SEQUENCE)
        out.writeByte(body)
        out.writeByte(TAG_INTEGER)
        out.writeByte(r.size)
        out.write(r)
        out.writeByte(TAG_INTEGER)
        out.writeByte(s.size)
        out.write(s)
        out.writeByte(signature.sighash)
        return out.toByteArray()
    }

    /**
     * A scriptSig that is a single push of a signature. The opcode is kept so a
     * PUSHDATA1 form is rebuilt as PUSHDATA1 and not as a direct push.
     */
    fun compactScript(script: ByteArray): CompactScript? {
        if (script.size < 2) return null
        val opcode = script[0].toInt() and 0xff
        val (payloadOffset, pushedLength) = when {
            opcode in 0x01..0x4b -> Pair(1, opcode)
            opcode == 0x4c && script.size >= 2 -> Pair(2, script[1].toInt() and 0xff)
            else -> return null
        }
        if (pushedLength != script.size - payloadOffset) return null
        val signature = compact(script.copyOfRange(payloadOffset, script.size)) ?: return null
        return CompactScript(opcode, signature)
    }

    fun encodeScript(script: CompactScript): ByteArray {
        val signature = encode(script.signature)
        val out = MutableByteSink(signature.size + 2)
        when {
            script.pushOpcode in 0x01..0x4b -> {
                out.writeByte(signature.size)
            }
            script.pushOpcode == 0x4c -> {
                out.writeByte(0x4c)
                out.writeByte(signature.size)
            }
            else -> throw IllegalArgumentException("unsupported push opcode ${script.pushOpcode}")
        }
        out.write(signature)
        return out.toByteArray()
    }

    private fun readInteger(cursor: ByteCursor): ByteArray? {
        if (cursor.readByte() != TAG_INTEGER) return null
        val length = cursor.readByte()
        if (length == 0 || length > 34) return null
        if (cursor.remaining < length) return null
        return cursor.readBytes(length)
    }

    /** Strips the sign byte and rejects negative, zero-padded or oversized values. */
    private fun leftPad32(value: ByteArray): ByteArray? {
        var start = 0
        if (value.size > 1 && value[0] == 0.toByte() && (value[1].toInt() and 0x80) == 0) start = 1
        val trimmed = value.copyOfRange(start, value.size)
        if (trimmed.isEmpty() || trimmed.size > 32) return null
        if (trimmed[0].toInt() and 0x80 != 0) return null
        val out = ByteArray(32)
        System.arraycopy(trimmed, 0, out, 32 - trimmed.size, trimmed.size)
        return out
    }

    private fun trimPositive(value: ByteArray): ByteArray {
        var start = 0
        while (start < value.size - 1 && value[start] == 0.toByte()) start++
        val trimmed = value.copyOfRange(start, value.size)
        return if (trimmed[0].toInt() and 0x80 != 0) byteArrayOf(0) + trimmed else trimmed
    }
}
