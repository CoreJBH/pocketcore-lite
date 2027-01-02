package com.corejbh.pocketcorelite.node

import com.corejbh.pocketcorelite.bitcoind.ArchiveProgress
import com.corejbh.pocketcorelite.chain.ArchiverState
import com.corejbh.pocketcorelite.chain.Hold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.corejbh.pocketcorelite.bitcoind.BitcoinNetwork as CoreNetwork
import com.corejbh.pocketcorelite.bitcoind.LivePulse as CorePulse
import com.corejbh.pocketcorelite.bitcoind.NodeSettingsState as CoreSettings
import com.corejbh.pocketcorelite.bitcoind.NodeStatus as CoreStatus
import com.corejbh.pocketcorelite.bitcoind.NodeUiState as CoreState
import com.corejbh.pocketcorelite.bitcoind.PulseDirection as CoreDirection
import com.corejbh.pocketcorelite.bitcoind.PulseEvent as CoreEvent
import com.corejbh.pocketcorelite.bitcoind.PulseKind as CoreKind
import com.corejbh.pocketcorelite.bitcoind.ThermalGuard as CoreGuard

/** The screens read copies of the node's values. A name that exists on one side only would crash them. */
class LiteNodeTest {
    @Test
    fun everyStateOfTheNodeHasOneOnTheScreen() {
        CoreStatus.entries.forEach { assertEquals(it.name, CoreState(status = it).toScreen(ArchiveProgress()).status.name) }
        assertEquals(CoreStatus.entries.size, NodeStatus.entries.size)
        assertEquals(CoreNetwork.entries.map { it.name }, BitcoinNetwork.entries.map { it.name })
        assertEquals(CoreGuard.FULL_CELSIUS, ThermalGuard.FULL_CELSIUS, 0.0)
        assertEquals(CoreGuard.LEAST_CELSIUS, ThermalGuard.LEAST_CELSIUS, 0.0)
        assertEquals(CoreGuard.percent(CoreGuard.LEAST), ThermalGuard.LEAST_PERCENT)
        assertEquals(CoreKind.entries.map { it.name }, PulseKind.entries.map { it.name })
        assertEquals(CoreDirection.entries.map { it.name }, PulseDirection.entries.map { it.name })
        com.corejbh.pocketcorelite.bitcoind.SyncProfile.entries.forEach {
            val shown = SyncProfile.valueOf(it.name)
            assertEquals(it.toggles(), shown.toggles())
            assertEquals(it.summary, shown.summary)
        }
    }

    @Test
    fun whatIsMeasuredArrivesUnchanged() {
        val event = CoreEvent(CoreKind.TX, CoreDirection.IN, 7, "1.2.3.4:8333", bytes = 250, hash = "ab")
        val shown = CoreState(pulse = CorePulse(samples = listOf(1.0), events = listOf(event)))
            .toScreen(ArchiveProgress(running = true, state = ArchiverState(stored = 64)))
        assertEquals(listOf(1.0), shown.pulse.samples)
        assertEquals("1.2.3.4:8333", shown.pulse.events.single().peerAddress)
        assertEquals(64L, shown.archive.state!!.stored)
    }

    /** No peers and a height that stands still need a reason on the screen whenever the app itself is the reason. */
    @Test
    fun aPauseOfNewBlocksIsExplained() {
        Hold.entries.forEach { hold ->
            val pause = CoreState().toScreen(ArchiveProgress(running = true, state = ArchiverState(hold = hold))).archive.pause
            assertEquals(hold.name, hold == Hold.NONE, pause == null)
        }
        val behind = ArchiveProgress(running = true, state = ArchiverState(tip = 380_000, archived = 378_494, hold = Hold.BEHIND)).pause!!
        assertTrue(behind, "block 378,494 of 380,000" in behind)
        assertEquals(null, ArchiveProgress(running = false, state = ArchiverState(hold = Hold.BEHIND)).pause)
    }

    @Test
    fun aNewInstallWaitsForWifiAndForTheCharger() {
        val first = CoreSettings().toScreen()
        assertTrue(first.wifiOnly && first.chargingOnly && first.archives)
        assertFalse(CoreSettings(network = CoreNetwork.SIGNET).toScreen().archives)
    }
}
