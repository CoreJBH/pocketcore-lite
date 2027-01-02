package com.corejbh.pocketcorelite.bitcoind

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/**
 * The phone's temperature, as Android reports it.
 *
 * Three figures, all cheap to read and neither requiring a permission:
 *
 *  - the battery temperature from the sticky `ACTION_BATTERY_CHANGED` broadcast,
 *    in tenths of a degree Celsius (`BatteryManager.EXTRA_TEMPERATURE`);
 *  - Android's own thermal status (`PowerManager.getCurrentThermalStatus()`,
 *    API 29 and later), which is the platform's judgement of how hard the SoC is
 *    already being throttled. It is the better signal of the two - the battery
 *    warms more slowly than the chip - and it is why the guard watches both.
 *
 * Reading the sticky broadcast is a cached value the system keeps, not a
 * registered receiver and not a wake-up: the guard can take one every few
 * seconds while the node runs without costing the phone anything worth measuring.
 */
object ThermalSensor {

    fun read(context: Context): ThermalReading {
        val battery = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val raw = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val celsius = if (raw == Int.MIN_VALUE) null else raw / 10.0
        return ThermalReading(batteryCelsius = celsius, platformStatus = platformStatus(context), headroom = headroom(context))
    }

    /** How near the phone will be to slowing itself down in ten seconds. Not a number when Android does not know. */
    private fun headroom(context: Context): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val power = context.getSystemService(PowerManager::class.java) ?: return null
        return runCatching { power.getThermalHeadroom(10) }.getOrNull()?.takeIf { it.isFinite() && it >= 0f }
    }

    /**
     * `PowerManager.getCurrentThermalStatus()`, or null when this build of
     * Android cannot answer.
     *
     * A negative value means "the platform does not know", which is not the
     * same as "cool": it is reported as no reading, so the guard holds its state
     * instead of resuming on a number nobody measured (versionCode 26).
     */
    private fun platformStatus(context: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val power = context.getSystemService(PowerManager::class.java) ?: return null
        return runCatching { power.currentThermalStatus }
            .getOrNull()
            ?.takeIf { it >= 0 }
    }
}
