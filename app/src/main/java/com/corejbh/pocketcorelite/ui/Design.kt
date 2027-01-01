package com.corejbh.pocketcorelite.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteColors
import kotlin.math.ln1p

/**
 * The shapes the four tabs are built from: the backdrop aura, the hero surface,
 * the gradient fill, the segment chips and the small live indicators.
 *
 * Nothing here reads node state. These are PocketCore's drawing primitives; only
 * the colours they ask the palette for are Lite's.
 */

/** The palette's gradients, in one place so every accent surface matches. */
object PocketGradients {

    /**
     * Deep emerald to a darker green, left to right: the fill of an active button
     * or a chosen segment.
     *
     * The gradient is kept - it is what makes a filled control read as a surface
     * rather than a slab - but both ends sit far below the emerald this used to be
     *. On an OLED phone at night a full-width wall of bright green
     * is glare, and the figure printed on it is the thing that should be bright:
     * the fill now carries [PocketColors.OnAccent] white instead.
     *
     * The two ends come from the theme's palette, so the same
     * surface is a deep green ramp under the dark theme and a brighter one
     * under the light one.
     */
    val accent: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.linearGradient(listOf(palette.gradientStart, palette.gradientEnd))
        }

    /** The same ramp for a progress bar, which is wider than it is tall. */
    val progress: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.horizontalGradient(listOf(palette.gradientStart, palette.gradientEnd))
        }

    /**
     * The quiet surface of the newest block tile and of an active outline
     * control: dark dark, top to bottom, so the emerald hairline around it is the
     * only light in the shape.
     */
    val tile: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.verticalGradient(listOf(palette.tile, palette.tileDeep))
        }

    /**
     * The glass a card is made of: the theme's vertical tint over the backdrop.
     * A card is translucency over the room, not a slab dropped on it.
     */
    val card: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.verticalGradient(listOf(palette.cardTop, palette.cardBottom))
        }

    /**
     * The hero card's own surface: a shade lighter at the top than the card.
     *
     * A linear (corner to corner) ramp.
     */
    val hero: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.linearGradient(listOf(palette.heroTop, palette.heroBottom))
        }

    /** The hairline that carries the accent on a hero card only. */
    val heroBorder: Brush
        @Composable get() {
            val palette = LocalPocketPalette.current
            return Brush.linearGradient(
                colors = listOf(
                    palette.accent.copy(alpha = 0.45f),
                    palette.cardBorder,
                    palette.accentDeep.copy(alpha = 0.28f)
                )
            )
        }

    /**
     * Emerald to deep water: the live pulse card's sea, fading out of the wave
     * and into the card with no band and no hard bottom edge.
     *
     * [top] and [bottom] are the pixels the fade runs between - the highest
     * crest the frame can reach and the floor of the card - so the water is
     * brightest where it is actually water instead of at a fixed height that the
     * surface may have left.
     */
    fun sea(top: Float, bottom: Float): Brush = Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color(LiteColors.SEA_TOP).copy(alpha = 0.34f),
            0.35f to Color(LiteColors.SEA_MID).copy(alpha = 0.14f),
            0.72f to Color(LiteColors.SEA_DEEP).copy(alpha = 0.05f),
            1f to Color.Transparent
        ),
        startY = top,
        endY = bottom
    )

    /** The lit crest of the sea, in front of the fill: a hint, not an outline. */
    val crest = Brush.horizontalGradient(
        colors = listOf(
            Color(LiteColors.SEA_TOP).copy(alpha = 0.30f),
            Color(LiteColors.SEA_CREST).copy(alpha = 0.62f),
            Color(LiteColors.SEA_TOP).copy(alpha = 0.30f)
        )
    )
}

/**
 * The app's backdrop: the theme's room, with one soft glow falling over it.
 *
 * DARK is a flat `#050608` canvas with one emerald aura whose centre sits just
 * above the top edge of the window. The glow is a single radial gradient
 * drawn behind everything, not a texture per screen: it is the same light on
 * every tab, so switching tabs does not change what the room looks like.
 */
@Composable
fun AuraBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val palette = LocalPocketPalette.current
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = palette.backdrop))
            .drawBehind {
                if (palette.auraInner.alpha <= 0f) return@drawBehind
                val radius = size.width * palette.auraRadius
                val center = Offset(size.width * 0.5f, size.width * palette.auraCenterY)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.auraInner, palette.auraOuter, Color.Transparent),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
            },
        content = content
    )
}

/**
 * A hero card: the one surface on a tab that may carry a emerald border and a
 * glow. Cards and insets below it stay on the dark slate hairline, so the
 * accent keeps meaning "this is the number you came for".
 */
@Composable
fun HeroSurface(
    modifier: Modifier = Modifier,
    sweep: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    // Read before the draw phase: a colour token is a composable read, and the
    // bloom is painted from a plain draw lambda.
    val bloom = PocketColors.Accent
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(PocketGradients.hero)
            .drawBehind {
                // A low emerald bloom in the top-right corner, inside the card's
                // own clip: light on the surface, not a second border.
                val radius = size.width * 0.95f
                val center = Offset(size.width * 0.92f, -size.height * 0.25f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            bloom.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
            }
            .border(1.dp, PocketGradients.heroBorder, shape)
    ) {
        if (sweep) EnergySweep(Modifier.matchParentSize())
        Column(Modifier.padding(18.dp)) { content() }
    }
}

/**
 * A thin band of emerald light that crosses a hero card once, as the tab opens.
 *
 * It says the card underneath is live - a chain state that is being validated -
 * without drawing a spinner over the figures. One pass and it is gone
 *: the sweep used to repeat every few seconds, and a light that
 * crosses a card the reader is trying to read forever is motion they have to
 * keep ignoring. Entering the tab plays it again.
 */
@Composable
fun EnergySweep(modifier: Modifier = Modifier) {
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        sweep.animateTo(1f, tween(durationMillis = 1_150, easing = LinearEasing))
    }
    val phase = sweep.value
    val accent = PocketColors.Accent
    Box(
        modifier.drawBehind {
            val band = size.width * 0.42f
            val start = -band + (size.width + band) * phase
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = 0.10f),
                        Color(LiteColors.SEA_CREST).copy(alpha = 0.05f),
                        Color.Transparent
                    ),
                    startX = start,
                    endX = start + band
                ),
                size = Size(size.width, size.height)
            )
        }
    )
}

/** A progress bar that fills dark to bright green, as the hero cards and SYNC use. */
@Composable
fun GradientProgress(
    fraction: Double,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
    active: Boolean = true
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(PocketColors.CardElevated)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0.0, 1.0).toFloat())
                .height(height)
                .clip(shape)
                .background(if (active) PocketGradients.progress else SolidColor(PocketColors.Faint))
        )
    }
}

/**
 * A status dot that breathes while [active].
 *
 * The glow is a halo drawn behind the dot at a slowly changing alpha, so the
 * dot itself never changes size and a column of them stays aligned.
 */
@Composable
fun BreathingDot(color: Color, size: Int = 8, active: Boolean = true) {
    if (!active) {
        StatusDot(color, size)
        return
    }
    val transition = rememberInfiniteTransition(label = "dot-breath")
    val glow by transition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot-breath-alpha"
    )
    Box(
        Modifier
            .size((size + 6).dp)
            .drawBehind {
                drawCircle(color = color.copy(alpha = glow * 0.5f), radius = this.size.minDimension / 2f)
                drawCircle(color = color, radius = this.size.minDimension / 2.9f)
            }
    )
}

/**
 * One item of a hero's telemetry strip: a dot and its reading, on one line.
 *
 * The strip is a single row of three of these across the bottom of the hero, so
 * each item is deliberately one line of text. It used to be a
 * label stacked over a value, which made the strip two lines tall and pushed the
 * card's height around for a figure as short as a temperature.
 */
@Composable
fun TelemetryItem(
    text: String,
    dot: Color,
    breathing: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BreathingDot(dot, size = 6, active = breathing)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = if (breathing) PocketColors.Accent.copy(alpha = 0.82f) else PocketColors.Muted,
            fontSize = 9.sp,
            fontFamily = Mono,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

/**
 * A quick jump: a compact pill beside a lookup field that fills the field and
 * runs the lookup it names.
 */
@Composable
fun QuickChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier
            .height(28.dp)
            .clip(shape)
            .background(
                if (enabled) {
                    Brush.linearGradient(
                        colors = listOf(
                            PocketColors.AccentDeep.copy(alpha = 0.16f),
                            PocketColors.Accent.copy(alpha = 0.06f)
                        )
                    )
                } else {
                    SolidColor(Color.Transparent)
                }
            )
            .border(
                1.dp,
                if (enabled) PocketColors.Accent.copy(alpha = 0.32f) else PocketColors.Hairline,
                shape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) PocketColors.Accent else PocketColors.Faint,
            fontSize = 9.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * The chain track under the NODE hero: the last four block tiles, joined by a
 * thin line, the newest one outlined in emerald.
 *
 * A new block slides the row left by one tile instead of replacing it: three of
 * the heights on screen are the ones that were there a moment ago, and one has
 * arrived, which is what "another block" looks like. The incoming row travels
 * exactly one tile plus one dash so the shared tiles land where they already
 * were.
 *
 * The tiles carry the whole height of the block they stand for - 978,835 and not
 * 835: the figure is the chain's own number, and a shortened one reads as a
 * different block.
 *
 * What sits under them is nothing. There used to be a second
 * progress hairline and a "CHAIN TIP / NEWEST" line here, both restating the
 * verification percentage the hero already prints two rows above and the order
 * the tiles already show. The track is now the four tiles, the connectors
 * between them, and the newest one lit: quiet dark surfaces with one emerald
 * outline, because a filled emerald tile this size is the brightest thing on the
 * tab and it is not the number the card exists to show.
 */
@Composable
fun BlockTrack(
    blocks: Long,
    modifier: Modifier = Modifier
) {
    // One step of the track is one tile plus one connector, which is a quarter
    // of the row plus a quarter of a dash: measured here because the tiles are
    // weighted and the dashes are not.
    val density = LocalDensity.current
    val connectorPx = with(density) { CONNECTOR_WIDTH.roundToPx() }
    Column(modifier.fillMaxWidth()) {
        if (blocks <= 0L) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                repeat(TILE_COUNT) { index ->
                    if (index > 0) BlockTileConnector()
                    BlockTile(text = null, newest = false, modifier = Modifier.weight(1f))
                }
            }
        } else {
            AnimatedContent(
                targetState = blocks,
                transitionSpec = {
                    (
                        slideInHorizontally(tween(460)) { width -> (width + connectorPx) / TILE_COUNT } +
                            fadeIn(tween(280))
                    ).togetherWith(
                        slideOutHorizontally(tween(460)) { width -> -(width + connectorPx) / TILE_COUNT } +
                            fadeOut(tween(280))
                    )
                },
                label = "block-track"
            ) { latest ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    for (offset in TILE_COUNT - 1 downTo 0) {
                        val height = latest - offset
                        if (offset != TILE_COUNT - 1) BlockTileConnector()
                        BlockTile(
                            text = if (height >= 0) formatCount(height) else null,
                            newest = offset == 0,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

/** One block height: a quiet dark tile, the newest one ringed in emerald. */
@Composable
private fun BlockTile(text: String?, newest: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .height(TILE_HEIGHT)
            .clip(shape)
            .background(PocketGradients.tile)
            .border(
                1.dp,
                if (newest) PocketColors.Accent.copy(alpha = 0.85f) else PocketColors.Hairline,
                shape
            )
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        if (text != null) {
            Text(
                text = text,
                color = if (newest) PocketColors.Text else PocketColors.Muted,
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontFamily = Mono,
                fontWeight = if (newest) FontWeight.SemiBold else FontWeight.Normal,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** The short dash between two block tiles. */
@Composable
private fun BlockTileConnector() {
    Box(
        Modifier
            .width(CONNECTOR_WIDTH)
            .height(1.dp)
            .background(PocketColors.Accent.copy(alpha = 0.32f))
    )
}

/** How many block tiles the hero track shows, and how big one is. */
private const val TILE_COUNT = 4
private val TILE_HEIGHT = 30.dp
private val CONNECTOR_WIDTH = 7.dp

/** `ln(1 + v)`: the compression the sea applies to a byte rate. */
internal fun compressRate(value: Double): Double = ln1p(value.coerceAtLeast(0.0))

/** Rounded corner radius used by the inset pills across the tabs. */
internal val InsetShape = RoundedCornerShape(14.dp)

/** Applies a soft emerald glow ring behind a focused field. */
@Composable
internal fun GlowRing(focused: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val accent = PocketColors.Accent
    Box(
        modifier.drawBehind {
            if (!focused) return@drawBehind
            val inset = 2.dp.toPx()
            drawRoundRect(
                color = accent.copy(alpha = 0.16f),
                topLeft = Offset(inset, inset),
                size = Size(size.width - inset * 2, size.height - inset * 2),
                cornerRadius = CornerRadius(14.dp.toPx()),
                style = Stroke(width = 4.dp.toPx())
            )
        }
    ) {
        content()
    }
}
