package com.corejbh.pocketcorelite.ui

import androidx.compose.ui.graphics.Color
import com.corejbh.pocketcorelite.node.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two themes, as colours rather than as pixels. These are PocketCore's own
 * promises about its themes, held to for the emerald ones: readable figures on
 * the card, a dark label on a bright pill, a daylight room that does not glare.
 */
class ThemeTest {

    /** [fg] laid over [bg], the way Compose paints a translucent card. */
    private fun over(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            red = fg.red * a + bg.red * (1f - a),
            green = fg.green * a + bg.green * (1f - a),
            blue = fg.blue * a + bg.blue * (1f - a)
        )
    }

    /** W3C relative luminance of an opaque colour. */
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val first = luminance(a)
        val second = luminance(b)
        val lighter = maxOf(first, second)
        val darker = minOf(first, second)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** The card as it actually appears: its glass painted on the backdrop. */
    private fun cardOnBackdrop(palette: PocketPalette): Color =
        over(palette.cardTop, over(palette.cardBottom, palette.backdrop.last()))

    @Test
    fun darkIsTheThemeAnInstallStartsWith() {
        assertEquals(AppTheme.DARK, AppTheme.fromName(null))
        assertEquals(AppTheme.DARK, AppTheme.fromName(""))
        assertEquals(AppTheme.DARK, AppTheme.fromName("SEPIA"))
        assertTrue(paletteFor(AppTheme.DARK) === EmeraldPalette)
        assertEquals("Dark", AppTheme.DARK.label)
    }

    @Test
    fun everyStoredNameResolvesBackToItsTheme() {
        AppTheme.entries.forEach { theme ->
            assertEquals(theme, AppTheme.fromName(theme.name))
        }
        assertNotEquals(AppTheme.DARK, AppTheme.fromName("LIGHT"))
    }

    @Test
    fun theDarkBackdropIsTheFlatNearBlackCanvas() {
        // One colour is painted twice, so both stops are the same and the room is
        // as dark at the bottom as at the top.
        assertEquals(EmeraldPalette.backdrop.first(), EmeraldPalette.backdrop.last())
        assertTrue(luminance(EmeraldPalette.backdrop.first()) < 0.01)
        assertTrue(luminance(EmeraldPalette.chrome) < 0.01)
    }

    @Test
    fun theTwoThemesAreRoomsNotRecoloursOfOneRoom() {
        assertNotEquals(EmeraldPalette.backdrop.first(), EmeraldDaylightPalette.backdrop.first())
        assertNotEquals(EmeraldPalette.cardBorder, EmeraldDaylightPalette.cardBorder)
        // The card stays dark glass in both: it is the room that changes.
        assertTrue(luminance(cardOnBackdrop(EmeraldPalette)) < 0.06)
        assertTrue(luminance(cardOnBackdrop(EmeraldDaylightPalette)) < 0.12)
    }

    @Test
    fun whiteFiguresStayReadableOnTheCardInBothThemes() {
        listOf(EmeraldPalette, EmeraldDaylightPalette).forEach { palette ->
            val card = cardOnBackdrop(palette)
            assertTrue(
                "body text on the card is below 7:1",
                contrast(palette.text, card) >= 7.0
            )
            assertTrue(
                "secondary text on the card is below 4.5:1",
                contrast(palette.muted, card) >= 4.5
            )
            assertTrue(
                "the accent on the card is below 3:1",
                contrast(palette.accent, card) >= 3.0
            )
            // Whatever the theme, the card's own outline is a hairline over the
            // glass - dim enough to outline every tile instead of lighting it.
            assertTrue(luminance(over(palette.cardBorder, card)) < 0.25)
        }
    }

    @Test
    fun theLightBackdropIsDaylightWithoutTheGlare() {
        val backdrop = EmeraldDaylightPalette.backdrop
        val top = luminance(backdrop.first())
        assertTrue("the light backdrop's top is not daylight", top > 0.10)
        assertTrue("the light backdrop's top is a glare", top < 0.20)
        assertEquals(3, backdrop.size)
        assertTrue(luminance(backdrop[0]) > luminance(backdrop[1]))
        assertTrue(luminance(backdrop[1]) > luminance(backdrop[2]))
        backdrop.forEach { stop ->
            assertTrue("the room is not green", stop.green > stop.red && stop.green > stop.blue)
        }
    }

    @Test
    fun theLightRoomKeepsItsChipsOnDarkGlass() {
        val palette = EmeraldDaylightPalette
        assertTrue(luminance(cardOnBackdrop(palette)) < 0.06)
        assertTrue(luminance(palette.text) > 0.85)
    }

    @Test
    fun brightStatusPillsKeepTheirDarkLabel() {
        listOf(EmeraldPalette, EmeraldDaylightPalette).forEach { palette ->
            assertTrue(contrast(palette.onTone, palette.running) >= 4.5)
            assertTrue(contrast(palette.onTone, palette.warning) >= 4.5)
        }
    }

    @Test
    fun theTabBarIsDarkUnderBothThemes() {
        // The room is a backdrop, not the chrome: the tabs and the launch
        // screen sit on near-black in both themes.
        assertTrue(luminance(EmeraldPalette.chrome) < 0.02)
        assertTrue(luminance(EmeraldDaylightPalette.chrome) < 0.02)
    }

    @Test
    fun aFilledControlKeepsItsLabelReadable() {
        listOf(EmeraldPalette, EmeraldDaylightPalette).forEach { palette ->
            listOf(palette.gradientStart, palette.gradientEnd).forEach { fill ->
                assertTrue(contrast(palette.onAccent, fill) >= 3.5)
            }
        }
    }
}
