package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalGuardTest {
    private fun target(celsius: Double? = null, status: Int? = null) = ThermalGuard.target(ThermalReading(celsius, status))

    /** From room temperature to 40 degrees less and less, without a step and never nothing. */
    @Test
    fun theWorkFollowsTheTemperatureOnAStraightLine() {
        assertEquals(1.0, target(18.0)!!, 0.0)
        assertEquals(1.0, target(25.0)!!, 1e-9)
        assertEquals(0.70, target(30.0)!!, 1e-9)
        assertEquals(0.40, target(35.0)!!, 1e-9)
        assertEquals(0.22, target(38.0)!!, 1e-9)
        assertEquals(0.10, target(40.0)!!, 1e-9)
        assertEquals(0.10, target(47.0)!!, 0.0)
        var before = 1.0
        for (tenth in 200..500) {
            val now = target(tenth / 10.0)!!
            assertTrue(now <= before && before - now < 0.007 && now >= ThermalGuard.LEAST)
            before = now
        }
    }

    @Test
    fun androidsOwnWordCountsWhereItSaysMore() {
        assertEquals(0.10, target(30.0, 3)!!, 0.0)
        assertEquals(0.70, target(30.0, 2)!!, 1e-9)
        // Only this stops the archiver.
        assertEquals(0.0, target(30.0, 4)!!, 0.0)
        assertEquals(0.0, target(null, 6)!!, 0.0)
        // Without a battery temperature there is nothing else.
        assertEquals(listOf(1.0, 0.7, 0.4, 0.1), (0..3).map { target(null, it) })
        assertNull(target())
    }

    @Test
    fun theSpeedDoesNotJumpWithTheSensor() {
        var load = ThermalGuard.follow(null, ThermalReading(30.0, 0))
        assertEquals(0.7, load, 1e-9)
        val once = ThermalGuard.follow(load, ThermalReading(40.0, 0))
        assertTrue(once > 0.55 && once < load)
        // It gets there within a minute and a half, and back again.
        repeat(18) { load = ThermalGuard.follow(load, ThermalReading(40.0, 0)) }
        assertEquals(0.10, load, 0.02)
        repeat(18) { load = ThermalGuard.follow(load, ThermalReading(25.0, 0)) }
        assertEquals(1.0, load, 0.02)
        // What is not measured changes nothing.
        assertEquals(load, ThermalGuard.follow(load, ThermalReading()), 0.0)
    }

    @Test
    fun aRestEndsByItself() {
        assertEquals(0.0, ThermalGuard.follow(0.6, ThermalReading(39.0, 4)), 0.0)
        var load = ThermalGuard.follow(0.0, ThermalReading(36.0, 1))
        assertEquals(ThermalGuard.LEAST, load, 0.0)
        repeat(20) { load = ThermalGuard.follow(load, ThermalReading(30.0, 0)) }
        assertEquals(0.7, load, 0.02)
    }

    @Test
    fun theCardSaysWhyItIsSlow() {
        fun suffix(celsius: Double, load: Double, enabled: Boolean = true) = ThermalGuard.cardSuffix(ThermalStatus(enabled, ThermalReading(celsius, 0), load))
        assertEquals("", suffix(25.0, 1.0))
        assertEquals(" \u00b7 36.4 \u00b0C, working at 32%", suffix(36.4, 0.316))
        assertEquals(" \u00b7 Phone is hot, resting", suffix(44.0, 0.0))
        assertEquals("", suffix(44.0, 0.1, enabled = false))
    }

    /** Core runs for its share of every second, and whatever happens it is never left halted. */
    @Test
    fun coreGetsItsShareOfEverySecond() {
        var now = 0L
        var halted = false
        var haltedFor = 0L
        var share = 0.4
        var pid: Int? = 7
        var broken = false
        val pace = CorePace(
            core = { pid }, share = { share }, halt = { assertEquals(7, it); halted = true; true }, resume = { halted = false },
            sleep = { now += it; if (halted) haltedFor += it; if (broken) throw IllegalStateException() }
        )
        fun turns(count: Int): Double {
            now = 0
            haltedFor = 0
            repeat(count) { pace.turn() }
            assertFalse(halted)
            return 1 - haltedFor.toDouble() / now
        }
        // Nobody has started it, so it must not touch anything.
        assertEquals(1.0, turns(3), 0.0)
        pace.hold()
        assertEquals(0.4, turns(20), 0.001)
        share = 1.0
        assertEquals(1.0, turns(5), 0.0)
        share = 0.0
        assertEquals(0.05, turns(20), 0.001)
        pid = null
        assertEquals(1.0, turns(5), 0.0)
        pid = 7
        broken = true
        try {
            pace.turn()
        } catch (_: IllegalStateException) {
        }
        assertFalse(halted)
        broken = false
        pace.stop()
        assertEquals(1.0, turns(3), 0.0)
    }
}
