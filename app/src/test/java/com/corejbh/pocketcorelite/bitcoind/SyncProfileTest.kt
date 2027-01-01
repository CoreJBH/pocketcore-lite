package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three sync profiles and the bitcoin.conf they produce.
 *
 * What is pinned here is not only the values: a profile must never be able to
 * move the data directory or the package, because both would leave the chain a
 * user already downloaded behind (versionCode 26).
 */
class SyncProfileTest {

    private fun settings(profile: SyncProfile) = NodeSettingsState(
        pruneMb = 550,
        syncProfile = profile,
        rpcUser = "abcd1234efgh5678",
        rpcPassword = "Aa2Bb3Cc4Dd5Ee6Ff7Gg8Hh9Jj2Kk3Ll"
    )

    private fun conf(profile: SyncProfile) = NodeConfig.content(settings(profile), rpcPort = 8332, p2pPort = 8333)

    private fun line(conf: String, name: String): String? =
        conf.lines().firstOrNull { it.startsWith("$name=") }

    @Test
    fun balancedKeepsTheValuesTheAppAlreadyShipped() {
        val balanced = conf(SyncProfile.BALANCED)
        // dbcache, maxconnections and maxmempool are what versionCode 25 wrote;
        // an update must not quietly change the daemon's appetite.
        assertEquals("dbcache=128", line(balanced, "dbcache"))
        assertEquals("maxconnections=8", line(balanced, "maxconnections"))
        assertEquals("maxmempool=50", line(balanced, "maxmempool"))
        // par is now named instead of left to Core's one-thread-per-core default.
        assertEquals("par=4", line(balanced, "par"))
        assertFalse(balanced.lines().contains("blocksonly=1"))
    }

    @Test
    fun ecoIsTheCoolOne() {
        val eco = conf(SyncProfile.ECO)
        assertEquals("par=1", line(eco, "par"))
        assertEquals("dbcache=64", line(eco, "dbcache"))
        assertEquals("maxconnections=4", line(eco, "maxconnections"))
        assertEquals("maxmempool=20", line(eco, "maxmempool"))
        assertEquals("blocksonly=1", line(eco, "blocksonly"))
    }

    @Test
    fun fullUsesThePhoneAsFarAsItSafelyCan() {
        val full = conf(SyncProfile.FULL)
        assertEquals("par=8", line(full, "par"))
        assertEquals("dbcache=256", line(full, "dbcache"))
        assertEquals("maxconnections=12", line(full, "maxconnections"))
        assertEquals("maxmempool=100", line(full, "maxmempool"))
        assertFalse(full.lines().contains("blocksonly=1"))
    }

    @Test
    fun theProfileOnlyChangesWhatTheDaemonIsAllowedToSpend() {
        // Everything else in the file is identical across the three profiles: the
        // chain, the RPC surface, the prune target and the peer-facing options.
        val files = SyncProfile.entries.map { conf(it) }
        val shared = listOf("chain=main", "prune=1", "listen=1", "dnsseed=1", "server=1", "disablewallet=1")
        for (file in files) {
            for (entry in shared) {
                assertTrue("$entry missing from a profile", file.lines().contains(entry))
            }
            // One value per option: Core takes the last of a repeated single-value
            // option, so a second par= or dbcache= would be a hidden override.
            assertEquals(1, file.lines().count { it.startsWith("par=") })
            assertEquals(1, file.lines().count { it.startsWith("dbcache=") })
            assertTrue(file.lines().none { it.startsWith("datadir=") })
        }
    }

    @Test
    fun aStoredNameThisBuildDoesNotKnowFallsBackToBalanced() {
        assertEquals(SyncProfile.BALANCED, SyncProfile.fromName(null))
        assertEquals(SyncProfile.BALANCED, SyncProfile.fromName(""))
        assertEquals(SyncProfile.BALANCED, SyncProfile.fromName("TURBO"))
        for (profile in SyncProfile.entries) {
            assertEquals(profile, SyncProfile.fromName(profile.name))
        }
    }

    @Test
    fun theSettingsCardWordsEveryProfile() {
        for (profile in SyncProfile.entries) {
            assertTrue(profile.summary.isNotBlank())
            assertTrue(profile.toggles().contains("par=${profile.scriptThreads}"))
            assertTrue(profile.toggles().contains("dbcache=${profile.dbcacheMb}"))
        }
        assertTrue(SyncProfile.ECO.toggles().contains("blocksonly=1"))
        assertFalse(SyncProfile.BALANCED.toggles().contains("blocksonly=1"))
    }

    @Test
    fun thePackageThatOwnsTheChainDoesNotMove() {
        // The chain state, the peer cache and the conf all live under this
        // package's files directory. A changed applicationId is a different app
        // with an empty data directory, which would cost a user every block they
        // already downloaded.
        assertEquals("com.corejbh.pocketcorelite", BuildConfig.APPLICATION_ID)
    }
}
