package com.corejbh.pocketcorelite.node

import java.util.Locale

/** What PocketCore's thermal guard is doing with the node's network. */
enum class ThermalPhase { NORMAL, THROTTLED, PAUSED }

/** Off here: with no node there is nothing for a guard to slow down. */
data class ThermalStatus(
    val enabled: Boolean = false,
    val batteryCelsius: Double? = null,
    val phase: ThermalPhase = ThermalPhase.NORMAL
)

/** The guard's thresholds and wording, as PocketCore's NODE and SETTINGS tabs print them. */
object ThermalGuard {
    const val WARM_CELSIUS = 40.0
    const val HOT_CELSIUS = 43.0
    const val COOL_CELSIUS = 38.0

    fun temperatureText(status: ThermalStatus): String =
        status.batteryCelsius?.let { String.format(Locale.US, "%.1f \u00b0C", it) } ?: "not reported"

    fun phaseLabel(status: ThermalStatus): String = when {
        !status.enabled -> "Guard off"
        status.phase == ThermalPhase.PAUSED -> "Cooling pause"
        status.phase == ThermalPhase.THROTTLED -> "Slowing sync"
        status.batteryCelsius == null -> "No reading"
        else -> "Normal"
    }

    fun detailLine(status: ThermalStatus): String? = when {
        !status.enabled -> null
        status.phase == ThermalPhase.PAUSED ->
            "${temperatureText(status)} - the network is paused until the phone cools to " +
                "${COOL_CELSIUS.toInt()} \u00b0C. Blocks already downloaded keep being verified."
        status.phase == ThermalPhase.THROTTLED ->
            "${temperatureText(status)} - syncing 15 s in every 40 s to keep the phone cool."
        else -> null
    }
}
