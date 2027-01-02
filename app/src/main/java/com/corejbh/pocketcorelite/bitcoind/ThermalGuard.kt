package com.corejbh.pocketcorelite.bitcoind

import java.util.Locale

/**
 * One reading of the phone's temperature. Both figures can be missing: a phone may hide the
 * battery's temperature, and Android tells its own thermal status from API 29 only.
 */
data class ThermalReading(
    /** Battery temperature in Celsius. */
    val batteryCelsius: Double? = null,
    /** `PowerManager.getCurrentThermalStatus()`: 0 is none, 3 severe, 4 critical. */
    val platformStatus: Int? = null
)

/** What the screens and the card show about the guard. */
data class ThermalStatus(
    val enabled: Boolean = true,
    val reading: ThermalReading = ThermalReading(),
    /** The share of its full work that the app does now, from 0 to 1. */
    val load: Double = 1.0
)

/**
 * Does less the warmer the phone is, without a step anywhere.
 *
 * At [FULL_CELSIUS] and below everything runs at full speed, at [LEAST_CELSIUS] and above at
 * [LEAST], and between them on a straight line. It never goes to zero because of the
 * battery's temperature, so the node keeps its peers and its height keeps rising. Only when
 * Android itself says CRITICAL does the archiver rest, and it goes on by itself afterwards.
 *
 * The share applies to both halves of the work: [CorePace] gives Bitcoin Core that share of
 * every second, and the archiver rests in proportion to what it has just done.
 *
 * Up to 0.3.1 the guard switched the node's network off instead: 25 of every 40 seconds from
 * 40 °C on, and entirely from 43 °C until the phone was down to 38 °C. That dropped every
 * peer each time, while the archiver went on at full speed and kept the phone warm. To the
 * owner it looked like an app that had stopped.
 */
object ThermalGuard {
    /** Room temperature: no limit up to here. */
    const val FULL_CELSIUS = 25.0
    const val LEAST_CELSIUS = 40.0
    /** What is left at [LEAST_CELSIUS] and above. */
    const val LEAST = 0.10

    /** How often a reading is taken. */
    const val INTERVAL_MS = 5_000L

    /** How much of the way to a new value one reading goes, so that a jumping sensor does not make the speed jump. */
    private const val FOLLOW = 0.2

    private const val LIGHT = 1
    private const val MODERATE = 2
    private const val SEVERE = 3
    private const val CRITICAL = 4

    /** The share that fits a reading, or null when it says nothing. */
    fun target(reading: ThermalReading): Double? {
        val status = reading.platformStatus
        if (status != null && status >= CRITICAL) return 0.0
        val celsius = reading.batteryCelsius
        if (celsius != null) {
            val share = 1 - (1 - LEAST) * (celsius - FULL_CELSIUS) / (LEAST_CELSIUS - FULL_CELSIUS)
            // The chip can be hot while the battery is not yet.
            return if (status == SEVERE) LEAST else share.coerceIn(LEAST, 1.0)
        }
        return when {
            status == null -> null
            status >= SEVERE -> LEAST
            status == MODERATE -> 0.4
            status == LIGHT -> 0.7
            else -> 1.0
        }
    }

    /** The share after one more reading. [before] is null for the first one. */
    fun follow(before: Double?, reading: ThermalReading): Double {
        val target = target(reading)
        return when {
            // No reading is not a cool one. What was decided last stays.
            target == null -> before ?: 0.5
            // This is no time to be smooth.
            target == 0.0 || before == null -> target
            before == 0.0 -> LEAST
            else -> before + (target - before) * FOLLOW
        }
    }

    /** "36.4 °C", or a plain statement that this phone does not report it. */
    fun temperatureText(reading: ThermalReading): String =
        reading.batteryCelsius?.let { String.format(Locale.US, "%.1f \u00b0C", it) } ?: "not reported"

    fun percent(load: Double): Int = Math.round(load * 100).toInt()

    /** The guard's part of the foreground card, or nothing while the phone is cool. */
    fun cardSuffix(status: ThermalStatus): String = when {
        !status.enabled || percent(status.load) >= 95 -> ""
        status.load == 0.0 -> " \u00b7 Phone is hot, resting"
        else -> " \u00b7 ${temperatureText(status.reading)}, working at ${percent(status.load)}%"
    }
}
