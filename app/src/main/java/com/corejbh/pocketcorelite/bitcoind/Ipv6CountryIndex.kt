package com.corejbh.pocketcorelite.bitcoind

/**
 * Offline IPv6 to country lookup, at the /64 boundary.
 *
 * The table is generated from the free DB-IP "IP to Country Lite" database by
 * `tools/build-geoip-ipv6-asset.py` and shipped in `assets/ipv6_country.bin`.
 * Like its IPv4 sibling it is a compact, sorted list of contiguous ranges, so a
 * lookup is an exact binary search; nothing is ever sent to a third-party GeoIP
 * service, so the peer list never leaks which addresses this phone talks to.
 *
 * An IPv6 country is a property of the allocation an address sits in, and the
 * smallest allocation the peer list needs is a /64: a single host's country is
 * the country of the /64 it lives in. So a record is one 64-bit "block" - the
 * top 64 bits of an address - and the whole block space is stored as one
 * contiguous partition, unknown gaps included. That keeps the table to about
 * 1.6 MB of asset (about 300 KB inside the APK) instead of four 64-bit numbers
 * per record.
 *
 * This class is pure Kotlin (no Android types) so the parser, the address
 * parser and the lookup can be unit tested on the JVM.
 */
class Ipv6CountryIndex private constructor(
    private val blocks: LongArray,
    private val countryIndexes: ByteArray,
    val countries: List<String>
) {

    val rangeCount: Int get() = blocks.size

    /**
     * ISO code of the /64 block [block] belongs to, or null when unknown.
     *
     * A record runs until the next one starts (the last one to the end of the
     * space), so the record whose start is the greatest not above [block] is
     * always the one that covers it.
     *
     * Block numbers are unsigned 64-bit values: anything from 8000:: upwards
     * has the sign bit set once it is a Long, so the search compares unsigned.
     */
    fun countryOfBlock(block: Long): String? {
        if (blocks.isEmpty()) return null
        if (java.lang.Long.compareUnsigned(block, blocks[0]) < 0) return null
        var low = 0
        var high = blocks.size - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (java.lang.Long.compareUnsigned(blocks[middle], block) <= 0) {
                low = middle
            } else {
                high = middle - 1
            }
        }
        val country = countryIndexes[low].toInt() and 0xFF
        if (country == 0 || country > countries.size) return null
        return countries[country - 1]
    }

    /** ISO code for an IPv6 literal such as "2a00:1f::1" or "::1". */
    fun countryOf(address: String): String? {
        val parsed = parseIpv6(address) ?: return null
        // ::ffff:a.b.c.d is an IPv4 address wearing an IPv6 coat; the caller
        // answers those from the IPv4 table instead.
        if (parsed.isIpv4Mapped) return null
        return countryOfBlock(parsed.high)
    }

    companion object {
        private const val MAGIC = "PCG6"

        /** A delta of up to 64 bits: nine 7-bit groups plus the tenth's low bit. */
        private const val MAX_SHIFT = 63

        fun parse(payload: ByteArray): Ipv6CountryIndex {
            require(payload.size >= 8) { "Truncated IPv6 country table" }
            require(String(payload, 0, 4, Charsets.US_ASCII) == MAGIC) {
                "Unknown IPv6 country table format"
            }
            var cursor = 4
            val count = (payload[cursor].toInt() and 0xFF) or
                ((payload[cursor + 1].toInt() and 0xFF) shl 8)
            cursor += 2
            require(payload.size >= cursor + count * 2) { "Truncated IPv6 country table" }
            val countries = ArrayList<String>(count)
            repeat(count) {
                countries.add(String(payload, cursor, 2, Charsets.US_ASCII))
                cursor += 2
            }
            // 344k records for the 2026-12 database; the buffer is sized for it
            // so the usual load copies nothing.
            var start = LongArray(1 shl 19)
            var indexes = ByteArray(1 shl 19)
            var size = 0
            var block = 0L
            while (cursor < payload.size) {
                // Each record is a varint delta of the block start followed by
                // one country byte. A damaged table must fail here instead of
                // walking off the buffer or shifting a delta into nonsense.
                var shift = 0
                var delta = 0L
                while (true) {
                    require(cursor < payload.size) { "Truncated block delta" }
                    val byte = payload[cursor++].toInt() and 0xFF
                    if (shift == MAX_SHIFT) require(byte and 0x7E == 0) { "Block delta is too large" }
                    delta = delta or ((byte and 0x7F).toLong() shl shift)
                    if (byte and 0x80 == 0) break
                    shift += 7
                    require(shift <= MAX_SHIFT) { "Block delta is too large" }
                }
                if (size > 0) {
                    val next = block + delta
                    // Unsigned: the sum may only move forward, and a wrap means
                    // the table claims a block past the end of the space.
                    require(java.lang.Long.compareUnsigned(next, block) >= 0) {
                        "Block start is outside the IPv6 space"
                    }
                    block = next
                } else {
                    block = delta
                }
                require(cursor < payload.size) { "Truncated country byte" }
                if (size == start.size) {
                    start = start.copyOf(size * 2)
                    indexes = indexes.copyOf(size * 2)
                }
                start[size] = block
                indexes[size] = payload[cursor++]
                size++
            }
            require(size > 0) { "Empty IPv6 country table" }
            return Ipv6CountryIndex(start.copyOf(size), indexes.copyOf(size), countries)
        }

        fun empty(): Ipv6CountryIndex = Ipv6CountryIndex(LongArray(0), ByteArray(0), emptyList())

        /** True when [text] can only be an IPv6 literal: it holds a colon. */
        fun looksLikeIpv6(text: String): Boolean = text.indexOf(':') >= 0

        /**
         * Parses an IPv6 literal into its two 64-bit halves.
         *
         * Accepts every text form Bitcoin Core can print in `getpeerinfo`: full
         * groups, `::` compression anywhere, upper or lower case, a trailing
         * IPv4 part (`::ffff:1.2.3.4`) and a zone id (`fe80::1%wlan0`). Returns
         * null for anything else, including a bare IPv4 address - that is the
         * IPv4 table's job.
         */
        fun parseIpv6(raw: String): Ipv6Address? {
            var text = raw.trim()
            if (text.isEmpty()) return null
            val zone = text.indexOf('%')
            if (zone >= 0) text = text.substring(0, zone)
            if (text.length < 2 || text.indexOf(':') < 0) return null
            val gap = text.indexOf("::")
            if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return null
            val headText = if (gap >= 0) text.substring(0, gap) else text
            val tailText = if (gap >= 0) text.substring(gap + 2) else ""
            val head = parseGroups(headText, allowEmbeddedIpv4 = gap < 0) ?: return null
            val tail = if (gap >= 0) parseGroups(tailText, allowEmbeddedIpv4 = true) ?: return null else IntArray(0)
            val words = IntArray(8)
            var filled = 0
            for (word in head) {
                if (filled == 8) return null
                words[filled++] = word
            }
            if (gap < 0) {
                if (filled != 8) return null
            } else {
                val tailStart = 8 - tail.size
                // The gap stands for at least one group: "1:2:3:4:5:6:7::8" has
                // no room left for it.
                if (tailStart <= filled) return null
                for (index in tail.indices) words[tailStart + index] = tail[index]
            }
            var high = 0L
            var low = 0L
            for (index in 0 until 4) {
                high = (high shl 16) or (words[index].toLong() and 0xFFFF)
                low = (low shl 16) or (words[index + 4].toLong() and 0xFFFF)
            }
            return Ipv6Address(high, low)
        }

        /** One side of a "::" split: up to 16-bit groups, in text order. */
        private fun parseGroups(text: String, allowEmbeddedIpv4: Boolean): IntArray? {
            if (text.isEmpty()) return IntArray(0)
            val parts = text.split(':')
            val words = IntArray(parts.size + 1)
            var count = 0
            for (index in parts.indices) {
                val part = parts[index]
                if (part.isEmpty()) return null
                if (part.indexOf('.') >= 0) {
                    if (!allowEmbeddedIpv4 || index != parts.size - 1) return null
                    val value = IpCountryIndex.parseIpv4(part) ?: return null
                    words[count++] = ((value ushr 16) and 0xFFFF).toInt()
                    words[count++] = (value and 0xFFFF).toInt()
                    continue
                }
                if (part.length > 4) return null
                var word = 0
                for (character in part) {
                    val digit = when (character) {
                        in '0'..'9' -> character - '0'
                        in 'a'..'f' -> character - 'a' + 10
                        in 'A'..'F' -> character - 'A' + 10
                        else -> return null
                    }
                    word = (word shl 4) or digit
                }
                words[count++] = word
            }
            return words.copyOf(count)
        }
    }
}

/** An IPv6 address as its two 64-bit halves, which is all a lookup needs. */
data class Ipv6Address(val high: Long, val low: Long) {

    /** True for ::ffff:a.b.c.d, which names an IPv4 address. */
    val isIpv4Mapped: Boolean get() = high == 0L && (low ushr 32) == 0xFFFFL

    /** The IPv4 address an ::ffff: one carries, as an unsigned 32-bit value. */
    val mappedIpv4: Long get() = low and 0xFFFFFFFFL
}
