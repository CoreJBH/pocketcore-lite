package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule the screen uses to restore the foreground service after a card went
 * missing (versionCode 25).
 *
 * `NodeController.ensureServiceRunning` asks this of the published state before
 * it starts anything, so a node the user stopped is not given a card back, and a
 * running, starting or gate-paused one is. The service itself is Android code
 * and not reachable from a JVM test; the decision it is called on is not.
 */
class ServiceRecoveryTest {

    @Test
    fun theThreeLiveStatesAskForTheService() {
        assertTrue(serviceShouldBeRunning(NodeStatus.STARTING))
        assertTrue(serviceShouldBeRunning(NodeStatus.RUNNING))
        assertTrue(serviceShouldBeRunning(NodeStatus.WAITING))
    }

    @Test
    fun aStoppedOrFailingNodeIsLeftAlone() {
        assertFalse(serviceShouldBeRunning(NodeStatus.STOPPED))
        assertFalse(serviceShouldBeRunning(NodeStatus.STOPPING))
        assertFalse(serviceShouldBeRunning(NodeStatus.ERROR))
    }
}
