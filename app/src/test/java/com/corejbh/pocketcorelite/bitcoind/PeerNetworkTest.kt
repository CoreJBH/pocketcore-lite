package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * How a peer's address is classified on the NODE tab: an ordinary address, a
 * Tor peer or an I2P one, and the two words the row shows for each.
 */
class PeerNetworkTest {

    private fun peer(address: String) = PeerInfo(
        nodeId = 1,
        address = address,
        userAgent = "/Satoshi:32.1.0/",
        inbound = false,
        pingMs = 12.0,
        bytesReceived = 0,
        bytesSent = 0,
        connectionSeconds = 60,
        services = "NETWORK",
        version = 70016,
        banned = false,
        permissions = ""
    )

    @Test
    fun anOnionPeerIsTor() {
        val onion = peer(
            "pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion:8333"
        )
        assertEquals(PeerNetwork.TOR, onion.network)
        assertEquals("pg6mmjiyjmcrsslvykfwnntlaru7p5svn6y2ymmju6nubxndf4pscryd.onion", onion.host)
        assertNull("a .onion has no country to look up", onion.country)
        assertEquals("TOR", onion.countryLabel)
        assertEquals("Tor", onion.countryName)
    }

    @Test
    fun theNameIsMatchedWithoutRegardToCase() {
        assertEquals(PeerNetwork.TOR, peer("abcdefghijklmnop.onion:8333").network)
        assertEquals(PeerNetwork.TOR, peer("ABCDEFGHIJKLMNOP.ONION:8333").network)
        assertEquals(PeerNetwork.I2P, peer("abcdefghijklmnop.b32.i2p:0").network)
        assertEquals(PeerNetwork.I2P, peer("abcdefghijklmnop.B32.I2P:0").network)
    }

    @Test
    fun anI2pPeerIsShownAsI2p() {
        val i2p = peer("abcdefghijklmnop.b32.i2p:0")
        assertNull(i2p.country)
        assertEquals("I2P", i2p.countryLabel)
        assertEquals("I2P", i2p.countryName)
    }

    @Test
    fun ordinaryAddressesKeepTheCountryColumns() {
        // The unit test has no assets loaded, so the lookup answers nothing;
        // what matters here is that a plain address is still a plain address.
        val ipv4 = peer("47.158.166.202:8333")
        assertEquals(PeerNetwork.CLEARNET, ipv4.network)
        assertEquals("47.158.166.202", ipv4.host)
        assertEquals("--", ipv4.countryLabel)
        assertEquals("Unknown", ipv4.countryName)

        // An IPv6 peer is bracketed in getpeerinfo; the host is the address.
        val ipv6 = peer("[2a00:1f:6e80:da01:f410:9d1:96da:6995]:8333")
        assertEquals(PeerNetwork.CLEARNET, ipv6.network)
        assertEquals("2a00:1f:6e80:da01:f410:9d1:96da:6995", ipv6.host)
    }

    @Test
    fun aNameEndingLikeAnOnionDoesNotBecomeOne() {
        // "onion.example:8333" is not a Tor address; only the .onion suffix is.
        assertEquals(PeerNetwork.CLEARNET, peer("onion.example:8333").network)
        assertEquals(PeerNetwork.CLEARNET, peer("10.0.0.1:8333").network)
    }
}
