package com.corejbh.pocketcorelite.core

/**
 * The Lite palette, as plain ARGB values.
 *
 * Only the colours change from PocketCore: the layout, the four tabs and the
 * card shapes are the same, and the accent is the only light in the room. The
 * values live here, outside Compose, so a unit test can check that the build
 * really is the black-and-emerald one and not the navy-and-cyan one by accident.
 *
 * `#050608` is the OLED black the icon was drawn on; the emerald pair is the
 * colour of the tesseract's edges.
 */
object LiteColors {
    /** The window: near-black, so an OLED panel draws it as off pixels. */
    const val BACKDROP = 0xFF050608L

    /** A card's glass: barely above the backdrop, still a surface. */
    const val CARD_TOP = 0xFF0A0F0D
    const val CARD_BOTTOM = 0xFF070A09
    const val CARD_BORDER = 0xFF15211C

    /** An inset field or pill inside a card. */
    const val ELEVATED = 0xFF101A16
    const val HAIRLINE = 0xFF1B2A24

    /** The hero card's own surface. */
    const val HERO_TOP = 0xFF0B1512
    const val HERO_BOTTOM = 0xFF080D0B

    const val TEXT = 0xFFEAF5F0
    const val MUTED = 0xFF8FA79C
    const val FAINT = 0xFF5E7469

    /** The accent: the tesseract's emerald, and its deeper edge. */
    const val ACCENT = 0xFF10F098
    const val ACCENT_DEEP = 0xFF00E58B

    /** Text on a filled control. The fill is the deep ramp below, so the label is the bright thing. */
    const val ON_ACCENT = 0xFFEAF5F0

    const val RUNNING = 0xFF34D399
    const val WARNING = 0xFFFBBF24
    const val ERROR = 0xFFF87171

    const val GRADIENT_START = 0xFF0E7A56
    const val GRADIENT_END = 0xFF0A4A38

    /** The quiet surface of a block tile and of a lit outline control. */
    const val TILE = 0xFF0C3326
    const val TILE_DEEP = 0xFF0A1F18

    /** The water of the live pulse card: crest to floor, and a block's swell. */
    const val SEA_TOP = 0xFF10F098
    const val SEA_MID = 0xFF34D399
    const val SEA_DEEP = 0xFF0B3A2A
    const val SEA_CREST = 0xFF7DFCC8
    const val SEA_SWELL = 0xFFE0FEF1

    /** The three inks a peer's country flag is drawn in. */
    const val FLAG_DEEP = 0xFF1E5A44
    const val FLAG_MID = 0xFF10C98A
    const val FLAG_LIGHT = 0xFF5CF5B8

    /** The launch screen behind the icon, the same black. */
    const val LAUNCHER_BACKGROUND = 0xFF050608L
}
