package com.corejbh.pocketcorelite.core

import java.util.Locale

/** Number formatting shared by the engine's messages and the screens. */

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "--"
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble() / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (value >= 100) {
        String.format(Locale.US, "%.0f %s", value, units[unit])
    } else {
        String.format(Locale.US, "%.1f %s", value, units[unit])
    }
}

fun formatCount(count: Long): String =
    String.format(Locale.US, "%,d", count)

fun formatPercent(fraction: Double): String =
    String.format(Locale.US, "%.0f%%", (fraction * 100.0).coerceIn(0.0, 100.0))

fun formatRatio(ratio: Double): String =
    if (ratio <= 0.0) "--" else String.format(Locale.US, "%.2fx", ratio)
