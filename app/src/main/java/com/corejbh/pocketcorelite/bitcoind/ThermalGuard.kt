package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.chain.Pace
import java.util.Locale

/**
 * One reading of the phone's thermal state.
 *
 * Both figures are optional because neither is guaranteed: a device can hide the
 * battery temperature (it is a sticky broadcast extra, normally present), and
 * `PowerManager.getCurrentThermalStatus()` exists from API 29 only. A reading
 * with neither value is [ThermalLevel.UNKNOWN], which the guard treats as "hold
 * what you are doing" - never as "cool".
 */
data class ThermalReading(
    /** Battery temperature in Celsius, or null when the system does not report it. */
    val batteryCelsius: Double? = null,
    /** `PowerManager.getCurrentThermalStatus()`, or null below API 29 and when unreadable. */
    val platformStatus: Int? = null,
    /**
     * `PowerManager.getThermalHeadroom()` for a few seconds ahead: how near the phone is to
     * slowing itself down, where 1.0 is that point. Null below API 30 and when unreadable.
     */
    val headroom: Float? = null
)

/** How hot the phone is, from the two readings together. */
enum class ThermalLevel {
    /** Below [ThermalGuard.COOL_CELSIUS] and no worse than Android's LIGHT status. */
    COOL,

    /**
     * The band between [ThermalGuard.COOL_CELSIUS] and [ThermalGuard.WARM_CELSIUS],
     * and Android's LIGHT status: hot enough that a running guard keeps what it
     * is doing, cool enough that it need not start anything. This band is the
     * hysteresis that keeps a phone from flipping between two modes at 39.9 °C.
     */
    SETTLING,

    /** [ThermalGuard.WARM_CELSIUS] or Android's MODERATE status and above. */
    WARM,

    /** [ThermalGuard.HOT_CELSIUS] or Android's SEVERE status and above. */
    HOT,

    /** No usable reading on this tick. */
    UNKNOWN
}

/** What the guard is doing with the node's P2P network. */
enum class ThermalPhase {
    /** Not involved: the network is as the user and Core left it. */
    NORMAL,

    /** Duty cycling `setnetworkactive` so the node syncs in bursts instead of continuously. */
    THROTTLED,

    /** Network switched off until the phone cools; the daemon keeps running. */
    PAUSED
}

/** The one RPC the guard is allowed to change, and only when it owns that change. */
enum class ThermalCommand { NONE, ENABLE_NETWORK, DISABLE_NETWORK }

/**
 * The facts a tick is decided from.
 *
 * Deliberately free of `initialblockdownload`, `verificationprogress` and every
 * other chain figure: the guard is about how hot the phone is while the daemon
 * works, and the daemon works the same whether it is in initial block download,
 * caught up, or validating the chain state behind an AssumeUTXO snapshot
 * (versionCode 26). [nodeRunning] is the only thing it asks of the node.
 */
data class ThermalFacts(
    /** The user's setting. Off means the guard adds no heat policy of its own. */
    val enabled: Boolean,
    /** The daemon is up and its RPC is usable, so a command could be sent. */
    val nodeRunning: Boolean,
    /**
     * The network is not this guard's to turn back on: the user stopped the
     * node, the Wi-Fi / charger policy paused it, or the P2P network was seen
     * off while the guard was not the one holding it off.
     */
    val userHold: Boolean,
    /** What Core last said in `getnetworkinfo`, or null when nothing has been read yet. */
    val networkActive: Boolean?
)

/** What the guard remembers between ticks. */
data class ThermalState(
    val phase: ThermalPhase = ThermalPhase.NORMAL,
    /** In [ThermalPhase.THROTTLED]: the current duty window is an "on" one. */
    val dutyOn: Boolean = false,
    /** Ticks spent in [ThermalPhase.THROTTLED]; the duty window is read from it. */
    val ticks: Long = 0L,
    /** The level of the last tick, for the screen and the card. */
    val level: ThermalLevel = ThermalLevel.UNKNOWN
) {
    /** True while this guard, and nothing else, is keeping the network off. */
    val holdsNetworkOff: Boolean
        get() = phase == ThermalPhase.PAUSED || (phase == ThermalPhase.THROTTLED && !dutyOn)
}

/** The state after a tick and the command that state asks the controller to send. */
data class ThermalStep(
    val state: ThermalState,
    val command: ThermalCommand = ThermalCommand.NONE
)

/** What the NODE tab and the card show about the guard. */
data class ThermalStatus(
    val enabled: Boolean = true,
    val reading: ThermalReading = ThermalReading(),
    val state: ThermalState = ThermalState()
)

/**
 * The automatic thermal guard: what the app does when the phone gets hot while
 * the node runs.
 *
 * A phone node is a full validator in a sealed body with no fan, so long
 * stretches of block verification (a first sync, or the background validation of
 * an AssumeUTXO snapshot) heat it until Android throttles the CPU itself - at
 * which point sync slows down anyway, and the user is left with a hot phone and
 * no idea why. The guard spends a little throughput on purpose before that
 * happens, in two steps:
 *
 *  - at [WARM_CELSIUS] (or Android's MODERATE status) the P2P network is duty
 *    cycled: [DUTY_ON_TICKS] ticks on, [DUTY_OFF_TICKS] ticks off. Blocks already
 *    downloaded keep being verified while the network rests, so the phone keeps
 *    making progress while it produces less heat.
 *  - at [HOT_CELSIUS] (or SEVERE) the network is switched off entirely
 *    (`setnetworkactive false`) and the node is left to finish what it has and
 *    cool down. It comes back by itself below [COOL_CELSIUS] with Android's
 *    LIGHT status or better.
 *
 * **The safety rule.** The guard may only undo a change it made itself. Every
 * tick it is told whether the node is the user's to run ([ThermalFacts.userHold]);
 * when the user stopped the node, the Wi-Fi / charger policy paused it, or the
 * network was found off without the guard having switched it off, the guard sends
 * no command at all and forgets its own phase - it never calls
 * `setnetworkactive true` on a network somebody else turned off. That is the one
 * thing this class exists to get right, so all of it is a pure function of the
 * state it is handed, and [ThermalGuardTest] walks every combination.
 *
 * The class holds no clock, no lock and no Android type: one tick is
 * [step] with the reading [ThermalSensor] took, and the controller sends what it
 * returns through [RpcClient.setNetworkActive].
 */
object ThermalGuard {

    /** Battery temperature at which sync starts being duty cycled. */
    const val WARM_CELSIUS = 40.0

    /** Battery temperature at which the network is switched off. */
    const val HOT_CELSIUS = 43.0

    /** Temperature at or below which a paused or throttled node goes back to normal. */
    const val COOL_CELSIUS = 38.0

    /**
     * Ticks of the duty cycle with the network on (12 x [INTERVAL_MS] = 60 s). Switching it
     * off drops every peer, and finding new ones takes several seconds, so short windows
     * bring few blocks.
     */
    const val DUTY_ON_TICKS = 12

    /** Ticks of the duty cycle with it off (12 x [INTERVAL_MS] = 60 s). */
    const val DUTY_OFF_TICKS = 12

    /** How often the controller takes a reading. */
    const val INTERVAL_MS = 5_000L

    /** `PowerManager.THERMAL_STATUS_NONE` / `_LIGHT`: cool enough to run normally. */
    const val STATUS_LIGHT = 1

    /** `PowerManager.THERMAL_STATUS_MODERATE`: the system is throttling already. */
    const val STATUS_MODERATE = 2

    /** `PowerManager.THERMAL_STATUS_SEVERE`: the system is throttling hard. */
    const val STATUS_SEVERE = 3

    /** Headroom at which the archiver does one thing at a time, sync is duty cycled, and the network is switched off. */
    const val EASY_HEADROOM = 0.8f
    const val WARM_HEADROOM = 0.9f
    const val HOT_HEADROOM = 1.0f

    /** The level of [reading], worst of the figures it carries. */
    fun level(reading: ThermalReading): ThermalLevel {
        val byTemperature = reading.batteryCelsius?.let { celsius ->
            when {
                celsius >= HOT_CELSIUS -> ThermalLevel.HOT
                celsius >= WARM_CELSIUS -> ThermalLevel.WARM
                celsius >= COOL_CELSIUS -> ThermalLevel.SETTLING
                else -> ThermalLevel.COOL
            }
        }
        val byStatus = reading.platformStatus?.let { status ->
            when {
                status >= STATUS_SEVERE -> ThermalLevel.HOT
                status >= STATUS_MODERATE -> ThermalLevel.WARM
                else -> ThermalLevel.COOL
            }
        }
        // Only its high values count here. What a phone at rest shows differs from model to
        // model, and a pause must not last for ever because of that.
        val byHeadroom = reading.headroom?.let { headroom ->
            when {
                headroom >= HOT_HEADROOM -> ThermalLevel.HOT
                headroom >= WARM_HEADROOM -> ThermalLevel.WARM
                else -> ThermalLevel.COOL
            }
        }
        return worse(worse(byTemperature, byStatus), byHeadroom) ?: ThermalLevel.UNKNOWN
    }

    /**
     * How much the archiver may do at once. Its steps come before those of the network, so
     * that a phone that gets warm does less before anything has to stop.
     */
    fun pace(status: ThermalStatus): Pace = when {
        !status.enabled -> Pace.FULL
        status.state.phase == ThermalPhase.PAUSED -> Pace.REST
        status.state.phase == ThermalPhase.THROTTLED -> Pace.SLOW
        status.state.level == ThermalLevel.SETTLING || (status.reading.headroom ?: 0f) >= EASY_HEADROOM -> Pace.EASY
        else -> Pace.FULL
    }

    /** The more severe of two known halves; a half that was not read does not count. */
    private fun worse(a: ThermalLevel?, b: ThermalLevel?): ThermalLevel? = when {
        a == null -> b
        b == null -> a
        a.ordinal >= b.ordinal -> a
        else -> b
    }

    /**
     * Whether the P2P network is somebody else's to switch back on.
     *
     * Three ways the user can hold it: the node was stopped and is not meant to
     * run, the Wi-Fi / charger policy paused it, or the network was seen off
     * while the guard was not the one holding it off - a manual pause, however it
     * was made. The last one is the reason this is a rule and not a flag: the
     * guard derives ownership from what it is doing and what the node reports,
     * so no code path can leave a stale "mine" behind (versionCode 26).
     */
    fun userHoldsNetwork(
        shouldRun: Boolean,
        policyPaused: Boolean,
        status: NodeStatus,
        phase: ThermalPhase,
        networkActive: Boolean?
    ): Boolean {
        if (!shouldRun || policyPaused || status == NodeStatus.WAITING) return true
        val heldByGuard = phase == ThermalPhase.PAUSED || phase == ThermalPhase.THROTTLED
        return networkActive == false && !heldByGuard
    }

    /**
     * The state a tick starts from, including a pause the previous process left
     * behind.
     *
     * A daemon outlives the app that started it, so a phone that was paused for
     * heat can be found again by a process that has no memory of pausing it. The
     * recorded pause is what separates "this guard switched the network off" from
     * "the user switched it off", which is the one distinction the whole guard
     * rests on (versionCode 26). It is restored into the state itself and not only
     * into the facts, so the pause can also be lifted again by [cool].
     */
    fun restore(state: ThermalState, pauseRecorded: Boolean): ThermalState =
        if (state.phase == ThermalPhase.NORMAL && pauseRecorded) {
            state.copy(phase = ThermalPhase.PAUSED)
        } else {
            state
        }

    /**
     * The facts of one tick, read from the app's own state.
     *
     * There is no chain figure in the signature on purpose. A node that is
     * syncing, a node caught up and a node validating the chain state behind an
     * AssumeUTXO snapshot are the same thing to the guard - a daemon doing work
     * on this phone - so the temperature policy does not switch off with
     * `initialblockdownload` when the background validation starts. The NODE tab
     * says which work it is; the guard only has to know that it is running.
     */
    fun facts(
        guardEnabled: Boolean,
        shouldRun: Boolean,
        policyPaused: Boolean,
        status: NodeStatus,
        phase: ThermalPhase,
        networkActive: Boolean?
    ): ThermalFacts = ThermalFacts(
        enabled = guardEnabled,
        nodeRunning = status == NodeStatus.RUNNING,
        userHold = userHoldsNetwork(shouldRun, policyPaused, status, phase, networkActive),
        networkActive = networkActive
    )

    /**
     * One tick: the state it leaves and the command, if any, it asks for.
     *
     * The order of the branches is the safety rule in code - "not mine to
     * touch" is decided before heat is looked at, so no reading, however hot,
     * can produce a command on a node the guard does not own.
     */
    fun step(state: ThermalState, reading: ThermalReading, facts: ThermalFacts): ThermalStep {
        val level = level(reading)
        // Nothing the guard can or should do: the daemon is gone, the user holds
        // the node or the network, or the screen's setting is off. The phase is
        // forgotten, because whatever it was holding belongs to a run that has
        // ended or to an owner who has taken it back.
        if (!facts.nodeRunning || facts.userHold) {
            return ThermalStep(ThermalState(level = level))
        }
        if (!facts.enabled) {
            // Turning the setting off while the guard holds the network off puts
            // it back, because that pause was the app's, not the user's - the
            // userHold branch above already returned for a network they own.
            val command = if (state.holdsNetworkOff && facts.networkActive == false) {
                ThermalCommand.ENABLE_NETWORK
            } else {
                ThermalCommand.NONE
            }
            return ThermalStep(ThermalState(level = level), command)
        }
        return when (level) {
            ThermalLevel.HOT -> pause(state, level, facts)
            ThermalLevel.WARM -> throttle(state, level, facts)
            ThermalLevel.SETTLING -> settle(state, level, facts)
            ThermalLevel.COOL -> cool(state, level, facts)
            // No reading is not a cool reading: a guard that resumed on a failed
            // read would switch the network on during exactly the heat it cannot
            // measure.
            ThermalLevel.UNKNOWN -> ThermalStep(state.copy(level = level))
        }
    }

    /** Hot: network off, and it stays off until [cool]. */
    private fun pause(state: ThermalState, level: ThermalLevel, facts: ThermalFacts): ThermalStep {
        val next = ThermalState(phase = ThermalPhase.PAUSED, dutyOn = false, ticks = 0L, level = level)
        // Only a network still seen on is switched off: nothing is sent blind.
        val command = if (facts.networkActive == true) ThermalCommand.DISABLE_NETWORK else ThermalCommand.NONE
        return ThermalStep(next, command)
    }

    /**
     * Warm: duty cycle the network.
     *
     * A pause is not lifted here even though it is cooler than [HOT_CELSIUS]:
     * coming back from a pause early is how a phone oscillates around one
     * threshold, and the node already made its progress before the pause.
     */
    private fun throttle(state: ThermalState, level: ThermalLevel, facts: ThermalFacts): ThermalStep {
        if (state.phase == ThermalPhase.PAUSED) {
            return ThermalStep(state.copy(level = level), ThermalCommand.NONE)
        }
        val next = cycled(state, level)
        return ThermalStep(next, dutyCommand(next.dutyOn, facts.networkActive))
    }

    /** Between cool and warm: keep whatever is running, start nothing. */
    private fun settle(state: ThermalState, level: ThermalLevel, facts: ThermalFacts): ThermalStep {
        if (state.phase != ThermalPhase.THROTTLED) {
            return ThermalStep(state.copy(level = level), ThermalCommand.NONE)
        }
        // Still throttling, and the duty cycle keeps running: this band is what
        // stops the cycle from being abandoned at 39.9 °C and restarted at 40.0.
        val next = cycled(state, level)
        return ThermalStep(next, dutyCommand(next.dutyOn, facts.networkActive))
    }

    /**
     * The next tick of the duty cycle: [DUTY_ON_TICKS] windows with the network
     * on, then [DUTY_OFF_TICKS] windows with it off.
     *
     * [ThermalState.ticks] is the position in the cycle, so the first throttled
     * tick is an "on" one and the cycle the user sees on the screen is exactly
     * [DUTY_ON_TICKS] and [DUTY_OFF_TICKS] long.
     */
    private fun cycled(state: ThermalState, level: ThermalLevel): ThermalState {
        val position = state.ticks % (DUTY_ON_TICKS + DUTY_OFF_TICKS)
        return ThermalState(
            phase = ThermalPhase.THROTTLED,
            dutyOn = position < DUTY_ON_TICKS,
            ticks = state.ticks + 1,
            level = level
        )
    }

    /** Cool: everything the guard holds goes back to normal. */
    private fun cool(state: ThermalState, level: ThermalLevel, facts: ThermalFacts): ThermalStep {
        val command = when {
            state.phase == ThermalPhase.NORMAL -> ThermalCommand.NONE
            // The guard's own pause or quiet window ends. A network already on
            // needs no call, and one that cannot be read needs no guess.
            facts.networkActive == false -> ThermalCommand.ENABLE_NETWORK
            else -> ThermalCommand.NONE
        }
        return ThermalStep(ThermalState(level = level), command)
    }

    /** The `setnetworkactive` a duty window asks for, and only for a network seen the other way. */
    private fun dutyCommand(dutyOn: Boolean, networkActive: Boolean?): ThermalCommand = when {
        dutyOn && networkActive == false -> ThermalCommand.ENABLE_NETWORK
        !dutyOn && networkActive == true -> ThermalCommand.DISABLE_NETWORK
        else -> ThermalCommand.NONE
    }

    /** "36.4 °C", or a plain statement that this phone does not report it. */
    fun temperatureText(reading: ThermalReading): String =
        reading.batteryCelsius?.let { String.format(Locale.US, "%.1f \u00b0C", it) } ?: "not reported"

    /** The guard's state in three words, for the NODE tab and the log. */
    fun phaseLabel(status: ThermalStatus): String = when {
        !status.enabled -> "Guard off"
        status.state.phase == ThermalPhase.PAUSED -> "Cooling pause"
        status.state.phase == ThermalPhase.THROTTLED -> "Slowing sync"
        status.state.level == ThermalLevel.UNKNOWN -> "No reading"
        else -> "Normal"
    }

    /** One line about the guard for the status screen, or null when there is nothing to say. */
    fun detailLine(status: ThermalStatus): String? = when {
        !status.enabled -> null
        status.state.phase == ThermalPhase.PAUSED ->
            "${temperatureText(status.reading)} - the network is paused until the phone cools to " +
                "${COOL_CELSIUS.toInt()} \u00b0C. Blocks already downloaded keep being verified."
        status.state.phase == ThermalPhase.THROTTLED ->
            "${temperatureText(status.reading)} - syncing ${DUTY_ON_TICKS * INTERVAL_MS / 1000} s in " +
                "every ${(DUTY_ON_TICKS + DUTY_OFF_TICKS) * INTERVAL_MS / 1000} s to keep the phone cool."
        else -> null
    }

    /**
     * The guard's line for the foreground card, or an empty string when the
     * card's own state already says it.
     *
     * Only the two states the user cannot otherwise explain are added: a card
     * that reads "0.00%" with no reason looks broken, and a card that says the
     * network was paused for heat is the difference between a bug and a feature.
     */
    fun cardSuffix(status: ThermalStatus): String = when {
        !status.enabled -> ""
        status.state.phase == ThermalPhase.PAUSED ->
            " \u00b7 Thermal guard paused the network at ${temperatureText(status.reading)}"
        status.state.phase == ThermalPhase.THROTTLED ->
            " \u00b7 Thermal guard slowing sync at ${temperatureText(status.reading)}"
        else -> ""
    }
}
