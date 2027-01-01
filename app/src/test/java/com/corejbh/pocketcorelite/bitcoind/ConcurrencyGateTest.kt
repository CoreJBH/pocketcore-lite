package com.corejbh.pocketcorelite.bitcoind

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * The two guards of [NodeController]'s shared work: [RefreshGate] keeps the RPC
 * poll passes from overlapping, and [SnapshotGate] keeps the snapshot operations
 * (import / export / load / clear) from running into each other.
 */
class RefreshGateTest {

    @Test
    fun anOverlappingPassIsDroppedRatherThanQueued() {
        val gate = RefreshGate()
        assertTrue(gate.tryBegin())
        // The pass already running is the fresher one: a second request while it
        // is in flight asks nothing new and must not start another one.
        assertNull(gate.run { "second pass" })
        assertTrue(gate.inFlight)

        gate.end()
        assertFalse(gate.inFlight)
        assertEquals("second pass", gate.run { "second pass" })
    }

    @Test
    fun aPassThatThrowsStillReleasesTheGate() {
        val gate = RefreshGate()
        val outcome = runCatching {
            gate.run { throw IllegalStateException("the RPC client went away") }
        }
        assertTrue(outcome.isFailure)
        assertFalse(gate.inFlight)
        // Without the finally, one failed pass would block every later refresh
        // for the life of the process.
        assertEquals("next pass", gate.run { "next pass" })
    }

    /**
     * The eighth review: a wipe deletes the data directory a LOAD reads its
     * snapshot from and an EXPORT dumps into, so it is one of the gated
     * operations now. It takes the gate first and the state mutex second, in the
     * same order as the other four.
     */}
