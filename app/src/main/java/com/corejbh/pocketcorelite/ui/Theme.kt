package com.corejbh.pocketcorelite.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.core.LiteColors
import com.corejbh.pocketcorelite.core.LiteSettings
import com.corejbh.pocketcorelite.node.AppTheme

/**
 * Every colour a screen can ask for, in one place, twice: once for the dark
 * theme and once for the light one.
 *
 * This is PocketCore's theme with the light changed, and the only file of the
 * port that is supposed to look different: the screens, sizes, spacing, wording
 * and motion are PocketCore's, and what Lite owns is the colour. The values live
 * in [LiteColors], where a unit test can read them.
 */
data class PocketPalette(
    /** How the window's backdrop is painted, top to bottom. */
    val backdrop: List<Color>,
    /**
     * The one soft glow over the backdrop, as a radial gradient: where its
     * centre sits, how far it reaches, and its two stops.
     *
     * The centre is given in shares of the window's WIDTH, both across and down
     * ([auraCenterY] is negative above the top edge), and so is the radius - the
     * way 1.4.4 placed its one aura. Measured against the width, a glow keeps
     * its shape on a tall phone and on a short one. A transparent [auraInner]
     * means no glow.
     */
    val auraInner: Color,
    val auraOuter: Color,
    val auraCenterY: Float,
    val auraRadius: Float,
    /**
     * The canvas behind system chrome - the bottom tab bar and the launch
     * screen. Kept out of the backdrop gradient: in the light theme the room
     * runs behind the tabs, the bar itself stays dark.
     */
    val chrome: Color,
    /**
     * The glass a card is made of: a vertical tint over the backdrop, plus the
     * hairline that outlines it.
     */
    val cardTop: Color,
    val cardBottom: Color,
    val cardBorder: Color,
    /** An inset surface: the field, the pill, the note inside a card. */
    val elevated: Color,
    val hairline: Color,
    val text: Color,
    val muted: Color,
    val faint: Color,
    val accent: Color,
    val accentDeep: Color,
    val onAccent: Color,
    /** Text on a bright tone fill (the green and amber status pills). */
    val onTone: Color,
    /** The quiet dark of a block tile and of a lit outline control. */
    val tile: Color,
    val tileDeep: Color,
    val heroTop: Color,
    val heroBottom: Color,
    val running: Color,
    val warning: Color,
    val error: Color,
    /** The fill of a chosen segment and of the progress hairline. */
    val gradientStart: Color,
    val gradientEnd: Color
)

/**
 * The black-and-emerald room: PocketCore's night room, one colour family over.
 * The strengths (the aura, the glass, the outlines) are PocketCore's own.
 */
val EmeraldPalette = PocketPalette(
    backdrop = listOf(Color(LiteColors.BACKDROP), Color(LiteColors.BACKDROP)),
    auraInner = Color(LiteColors.ACCENT).copy(alpha = 0.13f),
    auraOuter = Color(LiteColors.ACCENT_DEEP).copy(alpha = 0.05f),
    auraCenterY = -0.08f,
    auraRadius = 1.15f,
    chrome = Color(LiteColors.BACKDROP),
    cardTop = Color(LiteColors.CARD_TOP),
    cardBottom = Color(LiteColors.CARD_BOTTOM),
    cardBorder = Color(LiteColors.CARD_BORDER),
    elevated = Color(LiteColors.ELEVATED),
    hairline = Color(LiteColors.HAIRLINE),
    text = Color(LiteColors.TEXT),
    muted = Color(LiteColors.MUTED),
    faint = Color(LiteColors.FAINT),
    accent = Color(LiteColors.ACCENT),
    accentDeep = Color(LiteColors.ACCENT_DEEP),
    onAccent = Color(LiteColors.ON_ACCENT),
    onTone = Color(LiteColors.BACKDROP),
    tile = Color(LiteColors.TILE),
    tileDeep = Color(LiteColors.TILE_DEEP),
    heroTop = Color(LiteColors.HERO_TOP),
    heroBottom = Color(LiteColors.HERO_BOTTOM),
    running = Color(LiteColors.RUNNING),
    warning = Color(LiteColors.WARNING),
    error = Color(LiteColors.ERROR),
    gradientStart = Color(LiteColors.GRADIENT_START),
    gradientEnd = Color(LiteColors.GRADIENT_END)
)

/**
 * The daylight side: PocketCore's ocean room turned green, with the same dark
 * glass cards on it, so the white figures keep their contrast.
 */
val EmeraldDaylightPalette = PocketPalette(
    backdrop = listOf(Color(0xFF0B8560), Color(0xFF0A6A50), Color(0xFF08453A)),
    auraInner = Color(0xFFE6FFF5).copy(alpha = 0.08f),
    auraOuter = Color(0xFFBFFFE2).copy(alpha = 0.03f),
    auraCenterY = 0.13f,
    auraRadius = 1.10f,
    chrome = Color(0xFF04170F),
    cardTop = Color(0xFF06271C).copy(alpha = 0.68f),
    cardBottom = Color(0xFF06271C).copy(alpha = 0.68f),
    cardBorder = Color(0xFF7CF5C4).copy(alpha = 0.38f),
    elevated = Color(0xFF0A3829),
    hairline = Color(0xFF2E8F6B),
    text = Color(0xFFF7FFFB),
    muted = Color(0xFFC7F2DF),
    faint = Color(0xFF9CDCC2),
    accent = Color(0xFF8CFFD2),
    accentDeep = Color(0xFF3ED69C),
    onAccent = Color(0xFFF7FFFB),
    onTone = Color(0xFF04170F),
    tile = Color(0xFF0C4432),
    tileDeep = Color(0xFF093325),
    heroTop = Color(0xFF0C4331).copy(alpha = 0.74f),
    heroBottom = Color(0xFF06271C).copy(alpha = 0.64f),
    running = Color(LiteColors.RUNNING),
    warning = Color(LiteColors.WARNING),
    error = Color(LiteColors.ERROR),
    gradientStart = Color(0xFF12906A),
    gradientEnd = Color(0xFF0B6B52)
)

/** The palette the app draws with right now. */
val LocalPocketPalette = staticCompositionLocalOf { EmeraldPalette }

/** The palette a stored setting names. */
fun paletteFor(theme: AppTheme): PocketPalette = when (theme) {
    AppTheme.DARK -> EmeraldPalette
    AppTheme.LIGHT -> EmeraldDaylightPalette
}

/**
 * The app's colour tokens, read from the theme in force.
 *
 * The names are the ones every screen already uses - `PocketColors.Text`,
 * `PocketColors.Card` - so switching themes did not turn into a rewrite of the
 * four tabs: each read now resolves against [LocalPocketPalette] instead of a
 * constant.
 */
object PocketColors {
    /** The canvas behind the tab bar and the launch screen. */
    val Background: Color
        @Composable get() = LocalPocketPalette.current.chrome

    /** The top of the backdrop gradient, and the Scaffold's own fill. */
    val BackdropTop: Color
        @Composable get() = LocalPocketPalette.current.backdrop.first()

    val Card: Color
        @Composable get() = LocalPocketPalette.current.cardBottom

    val CardElevated: Color
        @Composable get() = LocalPocketPalette.current.elevated

    val Hairline: Color
        @Composable get() = LocalPocketPalette.current.hairline

    val CardBorder: Color
        @Composable get() = LocalPocketPalette.current.cardBorder

    val Text: Color
        @Composable get() = LocalPocketPalette.current.text

    val Muted: Color
        @Composable get() = LocalPocketPalette.current.muted

    val Faint: Color
        @Composable get() = LocalPocketPalette.current.faint

    val Accent: Color
        @Composable get() = LocalPocketPalette.current.accent

    val AccentDeep: Color
        @Composable get() = LocalPocketPalette.current.accentDeep

    // Text on a filled accent surface. The fills sit far below the emerald this
    // used to be, so the label on them is the bright thing:
    // a near-white figure on a calm surface is what stops a wall of emerald from
    // glowing at the reader.
    val OnAccent: Color
        @Composable get() = LocalPocketPalette.current.onAccent

    /** Text on a bright tone pill (running green, warning amber). */
    val OnTone: Color
        @Composable get() = LocalPocketPalette.current.onTone

    // The quiet surface an active outline control and the newest block tile sit
    // on: a shade above the card, so a emerald border has something to outline
    // instead of a light to fight.
    val Tile: Color
        @Composable get() = LocalPocketPalette.current.tile
    val TileDeep: Color
        @Composable get() = LocalPocketPalette.current.tileDeep

    val Running: Color
        @Composable get() = LocalPocketPalette.current.running
    val Warning: Color
        @Composable get() = LocalPocketPalette.current.warning
    val Error: Color
        @Composable get() = LocalPocketPalette.current.error
}

val Mono = FontFamily.Monospace

private fun PocketPalette.scheme() = darkColorScheme(
    primary = accent,
    onPrimary = onAccent,
    secondary = accentDeep,
    onSecondary = Color.White,
    background = chrome,
    onBackground = text,
    surface = cardBottom,
    onSurface = text,
    surfaceVariant = elevated,
    onSurfaceVariant = muted,
    outline = hairline,
    error = error,
    onError = onAccent
)

@Composable
fun PocketCoreLiteTheme(content: @Composable () -> Unit) {
    // The theme is a stored setting like any other: the state is read here, so a
    // change on the SETTINGS tab redraws every composable below without a
    // restart. Until the settings have been read this is DARK,
    // which is also what an install that has never chosen one gets.
    val settings by LiteSettings.state.collectAsStateWithLifecycle()
    val palette = paletteFor(settings.theme)
    androidx.compose.runtime.CompositionLocalProvider(LocalPocketPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.scheme(),
            typography = Typography(),
            content = content
        )
    }
}
