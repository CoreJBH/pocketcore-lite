package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.corejbh.pocketcorelite.chain.Pace
import org.junit.Test

/**
 * The thermal guard's state machine.
 *
 * Every case here is a statement about what the app does to a phone that gets
 * hot while it validates blocks - and, just as importantly, what it must never
 * do: turn a network back on that the user switched off.
 */
class ThermalGuardTest {

    private fun reading(celsius: Double? = null, status: Int? = null) =
        ThermalReading(batteryCelsius = celsius, platformStatus = status)

    private fun facts(
        enabled: Boolean = true,
        nodeRunning: Boolean = true,
        userHold: Boolean = false,
        networkActive: Boolean? = true
    ) = ThermalFacts(
        enabled = enabled,
        nodeRunning = nodeRunning,
        userHold = userHold,
        networkActive = networkActive
    )

    /** What a daemon does with the command: the network ends up in this state. */
    private fun applied(command: ThermalCommand, networkActive: Boolean?): Boolean? = when (command) {
        ThermalCommand.ENABLE_NETWORK -> true
        ThermalCommand.DISABLE_NETWORK -> false
        ThermalCommand.NONE -> networkActive
    }

    // --- Thresholds --------------------------------------------------------

    @Test
    fun comfortablePhoneLeavesTheNetworkAlone() {
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 34.8), facts())
        assertEquals(ThermalPhase.NORMAL, step.state.phase)
        assertEquals(ThermalLevel.COOL, step.state.level)
        assertEquals(ThermalCommand.NONE, step.command)
    }

    @Test
    fun warmTemperatureStartsDutyCycling() {
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 40.2), facts())
        assertEquals(ThermalPhase.THROTTLED, step.state.phase)
        assertEquals(ThermalLevel.WARM, step.state.level)
        // The network is already on, so the first tick changes nothing.
        assertEquals(ThermalCommand.NONE, step.command)
        assertTrue(step.state.dutyOn)
    }

    @Test
    fun hotTemperaturePausesTheNetwork() {
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 43.0), facts())
        assertEquals(ThermalPhase.PAUSED, step.state.phase)
        assertEquals(ThermalCommand.DISABLE_NETWORK, step.command)
    }

    @Test
    fun theThermalBandBelowWarmDoesNotStartAnything() {
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 39.4), facts())
        assertEquals(ThermalPhase.NORMAL, step.state.phase)
        assertEquals(ThermalLevel.SETTLING, step.state.level)
        assertEquals(ThermalCommand.NONE, step.command)
    }

    // --- Duty cycle --------------------------------------------------------

    @Test
    fun dutyCycleRestsTheNetworkForTheDocumentedWindows() {
        var state = ThermalState()
        var networkActive: Boolean? = true
        val commands = mutableListOf<ThermalCommand>()
        // One full cycle: DUTY_ON_TICKS windows with the network, then the rest
        // of the cycle without it.
        repeat(ThermalGuard.DUTY_ON_TICKS + ThermalGuard.DUTY_OFF_TICKS) {
            val step = ThermalGuard.step(state, reading(celsius = 41.0), facts(networkActive = networkActive))
            state = step.state
            commands += step.command
            networkActive = applied(step.command, networkActive)
        }
        // A minute with the network, so that new peers can bring something, and a minute without.
        assertEquals(List(12) { ThermalCommand.NONE } + ThermalCommand.DISABLE_NETWORK + List(11) { ThermalCommand.NONE }, commands)
        assertEquals(false, networkActive)
        // And the next cycle turns it back on by itself.
        val next = ThermalGuard.step(state, reading(celsius = 41.0), facts(networkActive = networkActive))
        assertEquals(ThermalCommand.ENABLE_NETWORK, next.command)
        assertTrue(next.state.dutyOn)
    }

    @Test
    fun theDutyCycleDoesNotToggleANetworkItCannotSee() {
        val step = ThermalGuard.step(
            ThermalState(phase = ThermalPhase.THROTTLED, dutyOn = true, ticks = ThermalGuard.DUTY_ON_TICKS.toLong()),
            reading(celsius = 41.0),
            facts(networkActive = null)
        )
        assertEquals(ThermalCommand.NONE, step.command)
        assertEquals(ThermalPhase.THROTTLED, step.state.phase)
    }

    // --- Pause and hysteresis ---------------------------------------------

    @Test
    fun aPauseIsHeldUntilThePhoneIsCool() {
        val paused = ThermalGuard.step(ThermalState(), reading(celsius = 44.1), facts())
        assertEquals(ThermalCommand.DISABLE_NETWORK, paused.command)

        // Still warm: the pause stays, and nothing is sent.
        val warm = ThermalGuard.step(paused.state, reading(celsius = 41.6), facts(networkActive = false))
        assertEquals(ThermalPhase.PAUSED, warm.state.phase)
        assertEquals(ThermalCommand.NONE, warm.command)

        // In the settling band: still paused.
        val settling = ThermalGuard.step(warm.state, reading(celsius = 39.0), facts(networkActive = false))
        assertEquals(ThermalPhase.PAUSED, settling.state.phase)
        assertEquals(ThermalCommand.NONE, settling.command)

        // Cool: the network comes back.
        val cool = ThermalGuard.step(settling.state, reading(celsius = 37.9), facts(networkActive = false))
        assertEquals(ThermalPhase.NORMAL, cool.state.phase)
        assertEquals(ThermalCommand.ENABLE_NETWORK, cool.command)
    }

    @Test
    fun throttlingIsHeldThroughTheSettlingBand() {
        val throttled = ThermalGuard.step(ThermalState(), reading(celsius = 40.5), facts()).state
        val settling = ThermalGuard.step(throttled, reading(celsius = 39.2), facts(networkActive = true))
        assertEquals(ThermalPhase.THROTTLED, settling.state.phase)

        val cool = ThermalGuard.step(settling.state, reading(celsius = 37.0), facts(networkActive = true))
        assertEquals(ThermalPhase.NORMAL, cool.state.phase)
        // The network is already on; ending a throttle needs no call.
        assertEquals(ThermalCommand.NONE, cool.command)
    }

    @Test
    fun aThrottledNodeThatHeatsUpFullyPauses() {
        val throttled = ThermalGuard.step(ThermalState(), reading(celsius = 40.5), facts()).state
        val paused = ThermalGuard.step(throttled, reading(celsius = 43.4), facts(networkActive = true))
        assertEquals(ThermalPhase.PAUSED, paused.state.phase)
        assertEquals(ThermalCommand.DISABLE_NETWORK, paused.command)
    }

    // --- Android's own thermal status -------------------------------------

    @Test
    fun platformStatusWalksTheSamePathWithoutABatteryTemperature() {
        val warm = ThermalGuard.step(ThermalState(), reading(status = ThermalGuard.STATUS_MODERATE), facts())
        assertEquals(ThermalPhase.THROTTLED, warm.state.phase)

        val hot = ThermalGuard.step(ThermalState(), reading(status = ThermalGuard.STATUS_SEVERE), facts())
        assertEquals(ThermalPhase.PAUSED, hot.state.phase)
        assertEquals(ThermalCommand.DISABLE_NETWORK, hot.command)

        val paused = hot.state
        val cooled = ThermalGuard.step(paused, reading(status = ThermalGuard.STATUS_LIGHT), facts(networkActive = false))
        assertEquals(ThermalPhase.NORMAL, cooled.state.phase)
        assertEquals(ThermalCommand.ENABLE_NETWORK, cooled.command)
    }

    @Test
    fun theWorseOfTheTwoReadingsDecides() {
        // A cool battery with a throttling chip is still a hot phone.
        assertEquals(
            ThermalLevel.HOT,
            ThermalGuard.level(reading(celsius = 31.0, status = ThermalGuard.STATUS_SEVERE))
        )
        // A warm battery on a platform that reports nothing cooler is warm.
        assertEquals(
            ThermalLevel.WARM,
            ThermalGuard.level(reading(celsius = 41.0, status = ThermalGuard.STATUS_LIGHT))
        )
    }

    /** The archiver slows down first, then the network, and both come back. */
    @Test
    fun theArchiverHasStepsOfItsOwn() {
        fun pace(reading: ThermalReading, phase: ThermalPhase = ThermalPhase.NORMAL, enabled: Boolean = true) =
            ThermalGuard.pace(ThermalStatus(enabled, reading, ThermalState(phase = phase, level = ThermalGuard.level(reading))))
        assertEquals(Pace.FULL, pace(ThermalReading(31.0, 0, 0.6f)))
        assertEquals(Pace.EASY, pace(ThermalReading(38.5, 0, 0.6f)))
        assertEquals(Pace.EASY, pace(ThermalReading(31.0, 0, 0.85f)))
        assertEquals(Pace.SLOW, pace(ThermalReading(40.5, 0, 0.6f), ThermalPhase.THROTTLED))
        assertEquals(Pace.REST, pace(ThermalReading(43.5, 0, 0.6f), ThermalPhase.PAUSED))
        assertEquals(Pace.FULL, pace(ThermalReading(43.5, 0, 1.2f), enabled = false))
        // The chip warms long before the battery does.
        assertEquals(ThermalLevel.WARM, ThermalGuard.level(ThermalReading(31.0, 0, 0.92f)))
        assertEquals(ThermalLevel.HOT, ThermalGuard.level(ThermalReading(31.0, 0, 1.05f)))
        // A phone that always shows this much can still leave a pause.
        assertEquals(ThermalLevel.COOL, ThermalGuard.level(ThermalReading(31.0, 0, 0.85f)))
    }

    @Test
    fun aMissingReadingHoldsThePauseInsteadOfResumingIt() {
        val paused = ThermalGuard.step(ThermalState(), reading(celsius = 44.0), facts()).state
        val unknown = ThermalGuard.step(paused, reading(), facts(networkActive = false))
        assertEquals(ThermalPhase.PAUSED, unknown.state.phase)
        assertEquals(ThermalCommand.NONE, unknown.command)
        assertEquals(ThermalLevel.UNKNOWN, unknown.state.level)
    }

    // --- The safety rule ---------------------------------------------------

    @Test
    fun aStoppedNodeIsNeverSentACommand() {
        val paused = ThermalGuard.step(ThermalState(), reading(celsius = 44.0), facts()).state
        val stopped = ThermalGuard.step(
            paused,
            reading(celsius = 30.0),
            facts(nodeRunning = false, networkActive = false)
        )
        assertEquals(ThermalCommand.NONE, stopped.command)
        assertEquals(ThermalPhase.NORMAL, stopped.state.phase)
    }

    @Test
    fun aNodeTheUserStoppedIsNeverResumed() {
        val paused = ThermalGuard.step(ThermalState(), reading(celsius = 44.0), facts()).state
        val held = ThermalGuard.step(
            paused,
            reading(celsius = 30.0),
            facts(userHold = true, networkActive = false)
        )
        assertEquals(ThermalCommand.NONE, held.command)
        assertEquals(ThermalPhase.NORMAL, held.state.phase)
    }

    @Test
    fun aNetworkTheUserSwitchedOffIsNotSwitchedBackOn() {
        val userFacts = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = false,
            status = NodeStatus.RUNNING,
            phase = ThermalPhase.NORMAL,
            networkActive = false
        )
        assertTrue("a network off with no guard owning it is the user's", userFacts.userHold)
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 30.0), userFacts)
        assertEquals(ThermalCommand.NONE, step.command)
        assertEquals(ThermalPhase.NORMAL, step.state.phase)
        // And a hot phone does not send a redundant off to it either.
        val hot = ThermalGuard.step(ThermalState(), reading(celsius = 45.0), userFacts)
        assertEquals(ThermalCommand.NONE, hot.command)
    }

    @Test
    fun theGuardsOwnQuietWindowIsNotMistakenForTheUsersChoice() {
        val facts = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = false,
            status = NodeStatus.RUNNING,
            phase = ThermalPhase.THROTTLED,
            networkActive = false
        )
        assertFalse(facts.userHold)
        val step = ThermalGuard.step(
            ThermalState(phase = ThermalPhase.THROTTLED, dutyOn = false, ticks = ThermalGuard.DUTY_ON_TICKS.toLong()),
            reading(celsius = 41.0),
            facts
        )
        assertEquals(ThermalCommand.NONE, step.command)
        val resumed = ThermalGuard.step(step.state.copy(ticks = 0), reading(celsius = 41.0), facts)
        assertEquals(ThermalCommand.ENABLE_NETWORK, resumed.command)
    }

    @Test
    fun aPolicyPauseOrAStoppedNodeHoldsTheNetwork() {
        val waiting = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = false,
            status = NodeStatus.WAITING,
            phase = ThermalPhase.PAUSED,
            networkActive = false
        )
        assertTrue(waiting.userHold)
        assertFalse(waiting.nodeRunning)

        val stopped = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = false,
            policyPaused = false,
            status = NodeStatus.STOPPED,
            phase = ThermalPhase.NORMAL,
            networkActive = false
        )
        assertTrue(stopped.userHold)

        val policyPaused = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = true,
            status = NodeStatus.STOPPED,
            phase = ThermalPhase.NORMAL,
            networkActive = null
        )
        assertTrue(policyPaused.userHold)
    }

    @Test
    fun turningTheGuardOffGivesBackTheNetworkItPaused() {
        val paused = ThermalGuard.step(ThermalState(), reading(celsius = 44.0), facts()).state
        val off = ThermalGuard.step(paused, reading(celsius = 44.0), facts(enabled = false, networkActive = false))
        assertEquals(ThermalCommand.ENABLE_NETWORK, off.command)
        assertEquals(ThermalPhase.NORMAL, off.state.phase)
    }

    @Test
    fun turningTheGuardOffLeavesANetworkTheUserOwnsOff() {
        val off = ThermalGuard.step(
            ThermalState(phase = ThermalPhase.PAUSED, dutyOn = false),
            reading(celsius = 44.0),
            facts(enabled = false, userHold = true, networkActive = false)
        )
        assertEquals(ThermalCommand.NONE, off.command)
        assertEquals(ThermalPhase.NORMAL, off.state.phase)
    }

    @Test
    fun aDisabledGuardAddsNothingToAComfortableNode() {
        val step = ThermalGuard.step(ThermalState(), reading(celsius = 45.0), facts(enabled = false))
        assertEquals(ThermalCommand.NONE, step.command)
        assertEquals(ThermalPhase.NORMAL, step.state.phase)
    }

    @Test
    fun aPauseRecordedByAnEarlierProcessIsStillTheGuardsOwn() {
        // The process that paused the network is gone; the node is not, and the
        // pause is still the guard's to lift.
        val restored = ThermalGuard.restore(ThermalState(), pauseRecorded = true)
        assertEquals(ThermalPhase.PAUSED, restored.phase)
        assertEquals(ThermalPhase.NORMAL, ThermalGuard.restore(ThermalState(), pauseRecorded = false).phase)

        val facts = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = false,
            status = NodeStatus.RUNNING,
            phase = restored.phase,
            networkActive = false
        )
        assertFalse(facts.userHold)
        val step = ThermalGuard.step(restored, reading(celsius = 30.0), facts)
        assertEquals(ThermalCommand.ENABLE_NETWORK, step.command)
        assertEquals(ThermalPhase.NORMAL, step.state.phase)
    }

    @Test
    fun aNetworkOffWithNoRecordedPauseIsTheUsers() {
        val restored = ThermalGuard.restore(ThermalState(), pauseRecorded = false)
        assertEquals(ThermalPhase.NORMAL, restored.phase)
        val facts = ThermalGuard.facts(
            guardEnabled = true,
            shouldRun = true,
            policyPaused = false,
            status = NodeStatus.RUNNING,
            phase = restored.phase,
            networkActive = false
        )
        assertTrue(facts.userHold)
        val step = ThermalGuard.step(restored, reading(celsius = 30.0), facts)
        assertEquals(ThermalCommand.NONE, step.command)
    }

    // --- AssumeUTXO background validation ---------------------------------

    private fun validationState(initialBlockDownload: Boolean, snapshotActive: Boolean): NodeUiState {
        val chain = BlockchainInfo(
            chain = "main",
            blocks = 830_000,
            headers = 830_001,
            verificationProgress = if (initialBlockDownload) 0.85 else 0.9999,
            initialBlockDownload = initialBlockDownload,
            sizeOnDisk = 34_000_000_000L,
            pruned = true,
            pruneHeight = 700_000,
            pruneTargetSize = 576_716_800L,
            bestBlockHash = "0".repeat(64),
            difficulty = 1.4e14,
            time = 1_763_600_000L
        )
        return NodeUiState(
            status = NodeStatus.RUNNING,
            blockchain = chain,
            network = NetworkInfo(
                version = 320100,
                subversion = "/Satoshi:32.1.0(POCKETCORE)/",
                protocolVersion = 70016,
                connections = 8,
                connectionsIn = 0,
                connectionsOut = 8,
                networkActive = true,
                relayFee = 0.00001,
                timeOffset = 0
            ),
            chainStates = if (snapshotActive) {
                listOf(
                    ChainStateInfo(
                        name = "Snapshot chainstate",
                        blocks = 830_000,
                        verificationProgress = 1.0,
                        snapshot = true,
                        validated = false,
                        baseHash = "1".repeat(64)
                    ),
                    ChainStateInfo(
                        name = "Validated chainstate",
                        blocks = 640_000,
                        verificationProgress = 0.77,
                        snapshot = false,
                        validated = true,
                        baseHash = ""
                    )
                )
            } else {
                emptyList()
            }
        )
    }

    private fun factsOf(state: NodeUiState, phase: ThermalPhase = ThermalPhase.NORMAL) = ThermalGuard.facts(
        guardEnabled = true,
        shouldRun = true,
        policyPaused = false,
        status = state.status,
        phase = phase,
        networkActive = state.network?.networkActive
    )

    @Test
    fun theGuardReadsTheSameFactsInInitialBlockDownloadAndInBackgroundValidation() {
        // The two states differ in every chain figure and in nothing the guard
        // looks at: a daemon that is running is a daemon that heats the phone.
        val syncing = validationState(initialBlockDownload = true, snapshotActive = false)
        val background = validationState(initialBlockDownload = false, snapshotActive = true)
        assertTrue(background.snapshotActive)
        assertFalse(background.blockchain!!.initialBlockDownload)
        assertEquals(factsOf(syncing), factsOf(background))
        assertTrue(factsOf(background).nodeRunning)
        assertFalse(factsOf(background).userHold)
    }

    @Test
    fun anAssumeUtxoSnapshotValidationIsThrottledAndPausedLikeAnySync() {
        val background = validationState(initialBlockDownload = false, snapshotActive = true)
        val facts = factsOf(background)

        val warm = ThermalGuard.step(ThermalState(), reading(celsius = 40.4), facts)
        assertEquals(ThermalPhase.THROTTLED, warm.state.phase)

        val hot = ThermalGuard.step(warm.state, reading(celsius = 43.6), facts)
        assertEquals(ThermalPhase.PAUSED, hot.state.phase)
        assertEquals(ThermalCommand.DISABLE_NETWORK, hot.command)

        val cool = ThermalGuard.step(hot.state, reading(celsius = 37.4), facts(networkActive = false))
        assertEquals(ThermalPhase.NORMAL, cool.state.phase)
        assertEquals(ThermalCommand.ENABLE_NETWORK, cool.command)
    }

    @Test
    fun theDutyCycleRunsWhileTheBackgroundValidationContinues() {
        // Core keeps connecting blocks of the background chainstate whether the
        // P2P network is on or off, so a throttled tick is still useful work.
        val facts = factsOf(validationState(initialBlockDownload = false, snapshotActive = true), ThermalPhase.THROTTLED)
        val step = ThermalGuard.step(
            ThermalState(phase = ThermalPhase.THROTTLED, dutyOn = true, ticks = ThermalGuard.DUTY_ON_TICKS.toLong()),
            reading(celsius = 41.0),
            facts
        )
        assertEquals(ThermalPhase.THROTTLED, step.state.phase)
        assertEquals(ThermalCommand.DISABLE_NETWORK, step.command)
    }

    // --- What the screen and the card say ---------------------------------

    @Test
    fun theTemperatureIsPrintedInTenthsOfADegree() {
        assertEquals("36.4 \u00b0C", ThermalGuard.temperatureText(reading(celsius = 36.44)))
        assertEquals("not reported", ThermalGuard.temperatureText(reading()))
    }

    @Test
    fun theGuardHasAWordForEveryState() {
        assertEquals("Guard off", ThermalGuard.phaseLabel(ThermalStatus(enabled = false)))
        // Before the first tick there is no reading, and the screen says so rather
        // than claiming a temperature nobody measured.
        assertEquals("No reading", ThermalGuard.phaseLabel(ThermalStatus()))
        assertEquals(
            "Normal",
            ThermalGuard.phaseLabel(ThermalStatus(state = ThermalState(level = ThermalLevel.COOL)))
        )
        assertEquals(
            "Slowing sync",
            ThermalGuard.phaseLabel(ThermalStatus(state = ThermalState(phase = ThermalPhase.THROTTLED)))
        )
        assertEquals(
            "Cooling pause",
            ThermalGuard.phaseLabel(ThermalStatus(state = ThermalState(phase = ThermalPhase.PAUSED)))
        )
        assertEquals(
            "No reading",
            ThermalGuard.phaseLabel(ThermalStatus(state = ThermalState(level = ThermalLevel.UNKNOWN)))
        )
    }

    @Test
    fun theStatusLineOnlyExistsWhileTheGuardIsDoingSomething() {
        assertNull(ThermalGuard.detailLine(ThermalStatus()))
        val paused = ThermalGuard.detailLine(
            ThermalStatus(
                reading = reading(celsius = 43.6),
                state = ThermalState(phase = ThermalPhase.PAUSED)
            )
        )
        assertTrue(paused!!.contains("43.6 \u00b0C"))
        assertTrue(paused.contains("paused until the phone cools"))
    }

    @Test
    fun theCardSaysWhyTheNodeIsQuiet() {
        assertEquals("", ThermalGuard.cardSuffix(ThermalStatus()))
        val paused = ThermalGuard.cardSuffix(
            ThermalStatus(reading = reading(celsius = 43.2), state = ThermalState(phase = ThermalPhase.PAUSED))
        )
        assertTrue(paused.contains("paused the network"))
        assertTrue(paused.contains("43.2 \u00b0C"))
        val throttled = ThermalGuard.cardSuffix(
            ThermalStatus(reading = reading(celsius = 40.9), state = ThermalState(phase = ThermalPhase.THROTTLED))
        )
        assertTrue(throttled.contains("slowing sync"))
    }
}
