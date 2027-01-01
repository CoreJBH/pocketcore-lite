package com.corejbh.pocketcorelite.bitcoind

import android.content.Context

/**
 * Process-wide access to the bundled country tables: IPv4 and IPv6.
 *
 * Both assets are decompressed and parsed once, on the IO dispatcher, the first
 * time a peer is displayed. No network request is involved at any point, so the
 * addresses of the peers this node talks to never leave the phone.
 */
object GeoIp {

    private const val IPV4_ASSET = "ipv4_country.bin"
    private const val IPV6_ASSET = "ipv6_country.bin"

    @Volatile private var ipv4: IpCountryIndex? = null
    @Volatile private var ipv6: Ipv6CountryIndex? = null
    @Volatile private var loading = false

    fun ensureLoaded(context: Context) {
        if (ipv4 != null && ipv6 != null) return
        synchronized(this) {
            if ((ipv4 != null && ipv6 != null) || loading) return
            loading = true
            try {
                if (ipv4 == null) {
                    val payload = readAsset(context, IPV4_ASSET)
                    ipv4 = if (payload == null) IpCountryIndex.empty() else try {
                        IpCountryIndex.parse(payload)
                    } catch (error: Exception) {
                        IpCountryIndex.empty()
                    }
                }
                if (ipv6 == null) {
                    val payload = readAsset(context, IPV6_ASSET)
                    ipv6 = if (payload == null) Ipv6CountryIndex.empty() else try {
                        Ipv6CountryIndex.parse(payload)
                    } catch (error: Exception) {
                        Ipv6CountryIndex.empty()
                    }
                }
            } finally {
                loading = false
            }
        }
    }

    fun isReady(): Boolean = ipv4 != null && ipv6 != null

    /**
     * The stored table, decompressed. A gzip header is still accepted so an
     * older package keeps working; anything unreadable is an empty table.
     */
    private fun readAsset(context: Context, name: String): ByteArray? = try {
        val raw = context.assets.open(name).use { it.readBytes() }
        if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            java.util.zip.GZIPInputStream(raw.inputStream(), 64 * 1024).use { it.readBytes() }
        } else {
            raw
        }
    } catch (error: Exception) {
        null
    }

    /**
     * ISO code for a peer address such as "127.0.0.1:8333",
     * "[::1]:8333", "[2a00:1f:6e80:da01:f410:9d1:96da:6995]:8333" or a bare
     * "2a00:1f::1". A hostname such as an .onion address has no country.
     */
    fun countryOf(hostOrAddress: String): String? {
        val host = hostPart(hostOrAddress)
        if (Ipv6CountryIndex.looksLikeIpv6(host)) {
            val address = Ipv6CountryIndex.parseIpv6(host) ?: return null
            if (address.isIpv4Mapped) return ipv4CountryOf(dotted(address.mappedIpv4))
            return ipv6?.countryOfBlock(address.high)
        }
        return ipv4CountryOf(host)
    }

    private fun ipv4CountryOf(host: String): String? {
        val index = ipv4 ?: return null
        return index.countryOf(host)
    }

    private fun dotted(value: Long): String =
        "${(value ushr 24) and 0xFF}.${(value ushr 16) and 0xFF}." +
            "${(value ushr 8) and 0xFF}.${value and 0xFF}"

    fun flag(hostOrAddress: String): String = Countries.flag(countryOf(hostOrAddress))

    fun name(hostOrAddress: String): String? {
        val code = countryOf(hostOrAddress) ?: return null
        return Countries.name(code)
    }

    fun rangeCount(): Int = ipv4?.rangeCount ?: 0

    fun countryCount(): Int = ipv4?.countries?.size ?: 0

    /** Records in the IPv6 table, for the data note in the UI. */
    fun ipv6RangeCount(): Int = ipv6?.rangeCount ?: 0

    /** "1.2.3.4:8333" -> "1.2.3.4", "[2001:db8::1]:8333" -> "2001:db8::1". */
    fun hostPart(address: String): String {
        val trimmed = address.trim()
        if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end > 0) return trimmed.substring(1, end)
        }
        val colon = trimmed.indexOf(':')
        if (colon < 0) return trimmed
        if (trimmed.indexOf(':', colon + 1) >= 0) return trimmed
        return trimmed.substring(0, colon)
    }
}
