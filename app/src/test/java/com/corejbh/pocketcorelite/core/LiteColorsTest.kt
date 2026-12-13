package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Lite build must be the black-and-emerald one: the OLED backdrop the icon
 * was drawn on and the tesseract's emerald, not PocketCore's navy and cyan.
 */
class LiteColorsTest {

    @Test
    fun `the backdrop is oled black and the accents are emerald`() {
        assertEquals(0xFF050608L, LiteColors.BACKDROP)
        assertEquals(0xFF10F098L, LiteColors.ACCENT)
        assertEquals(0xFF00E58BL, LiteColors.ACCENT_DEEP)
        assertEquals(LiteColors.BACKDROP, LiteColors.LAUNCHER_BACKGROUND)
    }

    @Test
    fun `the card and hero surfaces are black glass, not navy`() {
        val surfaces = listOf(
            LiteColors.CARD_TOP,
            LiteColors.CARD_BOTTOM,
            LiteColors.HERO_TOP,
            LiteColors.HERO_BOTTOM
        )
        for (surface in surfaces) {
            val red = (surface shr 16) and 0xff
            val green = (surface shr 8) and 0xff
            val blue = surface and 0xff
            assertTrue("surface should stay near neutral", kotlin.math.abs(red - blue) <= 8)
            assertTrue("surface should be dark", green < 0x30)
            assertTrue("surface should carry a green cast", green >= red)
        }
    }

    @Test
    fun `the accent is brighter than anything else in the palette`() {
        val accentGreen = (LiteColors.ACCENT shr 8) and 0xff
        assertTrue(accentGreen >= 0xe0)
        assertTrue((LiteColors.ACCENT shr 16 and 0xff) < 0x40)
        assertTrue((LiteColors.ACCENT and 0xff) in 0x80..0xff)
    }
}
