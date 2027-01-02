package com.corejbh.pocketcorelite.node

import java.util.Locale

/** What the thermal guard leaves the node and the archiver to do. */
data class ThermalStatus(
    val enabled: Boolean = false,
    val batteryCelsius: Double? = null,
    /** From 0 to 1. */
    val load: Double = 1.0
)

/** The guard's wording, as the NODE and SETTINGS tabs print it. */
object ThermalGuard {
    const val FULL_CELSIUS = 25.0
    const val LEAST_CELSIUS = 40.0
    const val LEAST_PERCENT = 10

    private fun percent(status: ThermalStatus) = Math.round(status.load * 100).toInt()

    fun temperatureText(status: ThermalStatus): String =
        status.batteryCelsius?.let { String.format(Locale.US, "%.1f \u00b0C", it) } ?: "not reported"

    fun phaseLabel(status: ThermalStatus): String = when {
        !status.enabled -> "Guard off"
        status.load == 0.0 -> "Resting"
        else -> "Working at ${percent(status)}%"
    }

    fun detailLine(status: ThermalStatus): String? = when {
        !status.enabled || percent(status) >= 60 -> null
        status.load == 0.0 ->
            "Android says that the phone is too hot. The archive rests and Bitcoin Core does very little until it has cooled. Both go on by themselves."
        else ->
            "The battery is at ${temperatureText(status)}, so the node and the archive work at ${percent(status)}%. " +
                "They speed up by themselves as the phone cools."
    }
}
