package com.corejbh.pocketcorelite.node

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** With no node in the build, the screens must be handed "no node" and no figures. */
class LiteNodeTest {

    @Test
    fun theScreensAreToldThereIsNoNode() {
        val state = LiteNode.state.value
        assertEquals(NodeStatus.NOT_INCLUDED, state.status)
        assertFalse(state.included)
        assertFalse(state.isSyncing)
        assertNull(LiteNode.actions)
    }

    @Test
    fun nothingThatWasNotMeasuredIsShown() {
        val state = LiteNode.state.value
        assertNull(state.blockchain)
        assertNull(state.network)
        assertTrue(state.peers.isEmpty())
        assertTrue(state.chainStates.isEmpty())
        assertTrue(state.pulse.samples.isEmpty() && state.pulse.events.isEmpty())
        assertFalse(LiteNode.electrum.value.listening)
        assertFalse(LiteNode.esplora.value.listening)
        assertEquals("Guard off", ThermalGuard.phaseLabel(state.thermal))
        assertEquals("not reported", ThermalGuard.temperatureText(state.thermal))
    }

    @Test
    fun everyOtherStatusTurnsTheControlsOn() {
        NodeStatus.entries.filter { it != NodeStatus.NOT_INCLUDED }.forEach { status ->
            assertTrue(NodeUiState(status = status).included)
        }
    }

    @Test
    fun aPulseLineReadsTheWayPocketCoreWritesIt() {
        val accepted = PulseEvent(
            PulseKind.TX, PulseDirection.ACCEPTED, 0, bytes = 248, hash = "9a4f00000000c812", pingMs = 1.2
        )
        assertEquals("OK", PulseText.mark(accepted))
        assertEquals("TX 9a4f..c812 \u00b7 248 B \u00b7 1.2ms", PulseText.body(accepted))
        val asked = PulseEvent(PulseKind.GETDATA, PulseDirection.OUT, 1, "[2001:db8::1]:8333", count = 3)
        assertEquals("GET 2001:db8::1 \u00b7 3 tx", PulseText.body(asked))
    }
}
