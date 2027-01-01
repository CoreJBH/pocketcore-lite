package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The offline IPv6 peer-country table: text forms, container format, lookup,
 * and the asset this build actually ships.
 */
class Ipv6CountryIndexTest {

    private fun address(highHex: String, lowHex: String) = Ipv6Address(
        java.lang.Long.parseUnsignedLong(highHex, 16),
        java.lang.Long.parseUnsignedLong(lowHex, 16)
    )

    private fun bundled(): Ipv6CountryIndex {
        val asset = File("src/main/assets/ipv6_country.bin")
        assertTrue("the bundled IPv6 table is missing at ${asset.absolutePath}", asset.isFile)
        return Ipv6CountryIndex.parse(asset.readBytes())
    }

    @Test
    fun parsesEveryFormBitcoinCorePrints() {
        // The address the 1.5.1 phone reported as "-- - Unknown".
        assertEquals(
            address("2a00001f6e80da01", "f41009d196da6995"),
            Ipv6CountryIndex.parseIpv6("2a00:1f:6e80:da01:f410:9d1:96da:6995")
        )
        assertEquals(
            address("2a00001f6e80da01", "f41009d196da6995"),
            Ipv6CountryIndex.parseIpv6("2A00:1F:6E80:DA01:F410:9D1:96DA:6995")
        )
        // :: at the front, in the middle and at the end.
        assertEquals(address("0", "1"), Ipv6CountryIndex.parseIpv6("::1"))
        assertEquals(address("0", "0"), Ipv6CountryIndex.parseIpv6("::"))
        assertEquals(address("20010db800000000", "0"), Ipv6CountryIndex.parseIpv6("2001:db8::"))
        assertEquals(address("20010db800000000", "1"), Ipv6CountryIndex.parseIpv6("2001:db8::1"))
        assertEquals(
            address("1000000000000", "203040506070809"),
            Ipv6CountryIndex.parseIpv6("1::203:405:607:809")
        )
        // A zone id is not part of the address.
        assertEquals(address("fe80000000000000", "1"), Ipv6CountryIndex.parseIpv6("fe80::1%wlan0"))
    }

    @Test
    fun readsAnIpv4AddressWearingAnIpv6Coat() {
        val mapped = Ipv6CountryIndex.parseIpv6("::ffff:47.158.166.202")
        assertNotNull(mapped)
        assertTrue(mapped!!.isIpv4Mapped)
        assertEquals(0x2f9ea6caL, mapped.mappedIpv4)
        // An IPv4-compatible address is not mapped: it is a plain IPv6 address.
        val compatible = Ipv6CountryIndex.parseIpv6("::47.158.166.202")
        assertNotNull(compatible)
        assertFalse(compatible!!.isIpv4Mapped)
    }

    @Test
    fun refusesTextThatIsNotAnIpv6Address() {
        for (text in listOf(
            "",
            ":",
            ":::",
            "1:2:3:4:5:6:7:8:9",
            "1::2::3",
            "12345::",
            "1:2:3:4:5:6:7::8",
            "1:2:3:4:5:6::7:8",
            "::g",
            "1.2.3.4",
            "1:2:3:4:5:6:7",
            "example.com",
            "[::1]"
        )) {
            assertNull("\"$text\" should not parse as IPv6", Ipv6CountryIndex.parseIpv6(text))
        }
    }

    /**
     * A /64 block table: 2001:db8::/32 DE, 2a00:1f::/32 NL, and the rest
     * unknown, built with the same record layout the generator writes.
     */
    private fun sampleTable(): Ipv6CountryIndex {
        val countries = listOf("DE", "NL")
        val payload = java.io.ByteArrayOutputStream()
        payload.write("PCG6".toByteArray(Charsets.US_ASCII))
        payload.write(countries.size and 0xFF)
        payload.write((countries.size shr 8) and 0xFF)
        countries.forEach { payload.write(it.toByteArray(Charsets.US_ASCII)) }
        fun writeVarint(value: Long) {
            var remaining = value
            while (true) {
                val chunk = (remaining and 0x7F).toInt()
                remaining = remaining ushr 7
                if (remaining != 0L) {
                    payload.write(chunk or 0x80)
                } else {
                    payload.write(chunk)
                    return
                }
            }
        }
        var previous = 0L
        fun record(start: Long, country: String) {
            writeVarint(start - previous)
            payload.write(if (country.isEmpty()) 0 else countries.indexOf(country) + 1)
            previous = start
        }
        record(0L, "")
        record(0x20010db800000000L, "DE")
        record(0x20010db900000000L, "")
        record(0x2a00001f00000000L, "NL")
        record(0x2a00002000000000L, "")
        return Ipv6CountryIndex.parse(payload.toByteArray())
    }

    @Test
    fun parsesContainerAndFindsCountries() {
        val index = sampleTable()
        assertEquals(2, index.countries.size)
        assertEquals("DE", index.countryOf("2001:db8::1"))
        assertEquals("DE", index.countryOf("2001:db8:ffff:ffff:ffff:ffff:ffff:ffff"))
        assertNull(index.countryOf("2001:db9::1"))
        assertEquals("NL", index.countryOf("2a00:1f:6e80:da01:f410:9d1:96da:6995"))
        // Empty records are unknown, and the last record covers to the end.
        assertNull(index.countryOf("::1"))
        assertNull(index.countryOf("ffff::1"))
        // An address above the highest start still lands on that record.
        assertNull(index.countryOf("3000::1"))
    }

    @Test
    fun refusesTruncatedOrCorruptTables() {
        fun header(count: Int): java.io.ByteArrayOutputStream = java.io.ByteArrayOutputStream().apply {
            write("PCG6".toByteArray(Charsets.US_ASCII))
            write(count and 0xFF)
            write((count shr 8) and 0xFF)
        }
        fun expectRejected(payload: ByteArray) {
            try {
                Ipv6CountryIndex.parse(payload)
                fail("a table of ${payload.size} bytes should be rejected")
            } catch (expected: IllegalArgumentException) {
                // The loader falls back to an empty index.
            }
        }
        expectRejected(ByteArray(0))
        expectRejected(ByteArray(4) { 'P'.code.toByte() })
        expectRejected(
            byteArrayOf(
                'X'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), '6'.code.toByte(),
                0, 0, 0, 0
            )
        )
        // Two countries announced, one present.
        expectRejected(header(2).apply { write("DE".toByteArray(Charsets.US_ASCII)) }.toByteArray())
        // A delta whose continuation bytes never end the varint.
        expectRejected(
            header(1).apply {
                write("DE".toByteArray(Charsets.US_ASCII))
                write(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte()))
            }.toByteArray()
        )
        // A varint that keeps going past a 64 bit value.
        expectRejected(
            header(1).apply {
                write("DE".toByteArray(Charsets.US_ASCII))
                repeat(10) { write(0x80) }
                write(0x01)
            }.toByteArray()
        )
        // A delta that leaves the 64 bit block space: the second start wraps.
        expectRejected(
            header(1).apply {
                write("DE".toByteArray(Charsets.US_ASCII))
                // Block 0xFFFFFFFFFFFFFFFF, country DE.
                repeat(9) { write(0xFF) }
                write(0x01)
                write(0x01)
                // One block further, which does not exist.
                write(0x01)
                write(0x01)
            }.toByteArray()
        )
        // A delta with no country byte after it.
        expectRejected(
            header(1).apply {
                write("DE".toByteArray(Charsets.US_ASCII))
                write(0x01)
            }.toByteArray()
        )
        // A table with a header and no records at all.
        expectRejected(header(0).toByteArray())
    }

    @Test
    fun bundledAssetIsPresentAndAnswersThePeerThatWasUnknown() {
        val index = bundled()
        assertTrue("the IPv6 table only holds ${index.rangeCount} records", index.rangeCount > 300_000)
        assertEquals(250, index.countries.size)
        // The address the 1.5.1 phone showed as "-- - Unknown", and the /64s
        // around it that the source database separates.
        assertEquals("DE", index.countryOf("2a00:1f:6e80:da01:f410:9d1:96da:6995"))
        assertEquals("NL", index.countryOf("2a00:1f00::1"))
        assertEquals("NL", index.countryOf("2a00:400::1"))
        assertEquals("DE", index.countryOf("[2a00:1f:6e80:da01:f410:9d1:96da:6995]:8333".let(GeoIp::hostPart)))
        // Addresses of real peers and well-known services, with the country the
        // source database gives them.
        assertEquals("JP", index.countryOf("2400:2411::1"))
        assertEquals("CA", index.countryOf("2001:4860:4860::8888"))
        // Nothing allocated, no country.
        assertNull(index.countryOf("::1"))
        assertNull(index.countryOf("fe80::1"))
        assertNull(index.countryOf("fd00::1"))
        // The signed half of the block space is searched unsigned: fec0:: is
        // above 8000::, where a Long would read as negative.
        assertEquals("CH", index.countryOf("fec0::1"))
        assertFalse(index.countries.contains(""))
        assertFalse("ZZ is the source's \"not a country\" marker", index.countries.contains("ZZ"))
    }
}
