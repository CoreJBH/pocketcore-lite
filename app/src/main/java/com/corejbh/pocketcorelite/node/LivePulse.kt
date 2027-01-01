package com.corejbh.pocketcorelite.node

import java.util.Locale

/*
 * The P2P view of the NODE tab's pulse card, as PocketCore draws it. Every value
 * is meant to be measured from a daemon; with no node in the build they stay
 * empty, and the card shows still water and an empty log.
 */

enum class PulseDirection { IN, OUT, ROUND_TRIP, ACCEPTED }

enum class PulseKind { TX, INV, GETDATA, PING, PONG, BLOCK }

data class PulseEvent(
    val kind: PulseKind,
    val direction: PulseDirection,
    val peerId: Int,
    val peerAddress: String = "",
    val bytes: Long? = null,
    val hash: String? = null,
    val blockHeight: Long? = null,
    val pingMs: Double? = null,
    val count: Int = 1
)

/** One peer's share of the traffic, in bytes per second. */
data class PeerPulse(
    val inBps: Double,
    val outBps: Double,
    /** When this peer last moved a byte or produced an event; 0 if never. */
    val lastActivityAt: Long
)

data class LivePulse(
    /** One entry per second, oldest first, in bytes per second. */
    val samples: List<Double> = emptyList(),
    /** The window's own peak, which is the top of the surface. */
    val scale: Double = 0.0,
    val inBps: Double = 0.0,
    val outBps: Double = 0.0,
    val txPerSecond: Double = 0.0,
    val peers: Map<Int, PeerPulse> = emptyMap(),
    val events: List<PulseEvent> = emptyList(),
    /** When the sampler last wrote this snapshot (monotonic millis). */
    val updatedAt: Long = 0L
) {
    companion object {
        /** Floor of the vertical scale, so an idle node draws flat. */
        const val MIN_SCALE = 1_024.0
    }
}

/** How one event is written on the card: a two-character mark and the rest. */
object PulseText {

    fun mark(event: PulseEvent): String = when (event.direction) {
        PulseDirection.ACCEPTED -> "OK"
        PulseDirection.IN -> "<-"
        PulseDirection.OUT -> "->"
        PulseDirection.ROUND_TRIP -> "<>"
    }

    fun body(event: PulseEvent): String {
        val out = event.direction == PulseDirection.OUT
        val verb = if (event.kind == PulseKind.GETDATA && out) "GET" else event.kind.name
        val parts = when (event.kind) {
            PulseKind.TX -> listOfNotNull(
                event.hash?.let { middle(it) } ?: host(event),
                event.bytes?.let { bytes(it) },
                event.pingMs?.let { ping(it) }
            )
            PulseKind.BLOCK -> listOfNotNull(
                event.hash?.let { middle(it) },
                event.blockHeight?.let { "h $it" }
            )
            PulseKind.INV -> listOf(host(event), "${event.count} new tx")
            PulseKind.GETDATA -> listOf(host(event), "${event.count} " + if (out) "tx" else "inv")
            PulseKind.PONG -> listOfNotNull(host(event), event.pingMs?.let { ping(it) })
            PulseKind.PING -> listOf(host(event))
        }
        return if (parts.isEmpty()) verb else "$verb ${parts.joinToString(" \u00b7 ")}"
    }

    private fun host(event: PulseEvent): String {
        val address = event.peerAddress
        if (address.isBlank()) return "peer ${event.peerId}"
        return if (address.startsWith("[")) {
            address.substringBefore(']').removePrefix("[")
        } else {
            address.substringBeforeLast(':', address)
        }
    }

    private fun middle(hash: String): String =
        if (hash.length <= 12) hash else "${hash.take(4)}..${hash.takeLast(4)}"

    private fun bytes(value: Long): String {
        var amount = value.toDouble()
        var unit = 0
        while (amount >= 1024.0 && unit < BYTE_UNITS.lastIndex) {
            amount /= 1024.0
            unit++
        }
        return if (unit == 0) "$value B" else String.format(Locale.US, "%.1f %s", amount, BYTE_UNITS[unit])
    }

    private fun ping(ms: Double): String =
        String.format(Locale.US, if (ms < 10.0) "%.1fms" else "%.0fms", ms)

    private val BYTE_UNITS = arrayOf("B", "KB", "MB", "GB")
}
