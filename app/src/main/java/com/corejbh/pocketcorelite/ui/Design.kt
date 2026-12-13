package com.corejbh.pocketcorelite.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The drawing primitives the four tabs share: the room, the glass, the hero, the
 * gauges and the nine-pixel labels. They draw; they never read node state.
 */

/** The room: a flat near-black canvas with one soft emerald glow at the top. */
@Composable
fun AuraBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .fillMaxSize()
            .background(Lite.Backdrop)
            .drawBehind {
                val radius = size.width * 1.15f
                val center = Offset(size.width * 0.5f, -size.width * 0.08f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Lite.Accent.copy(alpha = 0.11f),
                            Lite.AccentDeep.copy(alpha = 0.04f),
                            Color.Transparent
                        ),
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

/** A glass card: vertical tint over the room, one hairline. */
@Composable
fun CardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Lite.CardTop, Lite.CardBottom)))
            .border(1.dp, Lite.CardBorder, shape)
            .padding(16.dp),
        content = content
    )
}

/** The one surface on a tab allowed an accent border and a bloom. */
@Composable
fun HeroSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(Lite.HeroTop, Lite.HeroBottom)))
            .drawBehind {
                val radius = size.width * 0.95f
                val center = Offset(size.width * 0.92f, -size.height * 0.25f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Lite.Accent.copy(alpha = 0.10f), Color.Transparent),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
            }
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Lite.Accent.copy(alpha = 0.42f),
                        Lite.CardBorder,
                        Lite.AccentDeep.copy(alpha = 0.24f)
                    )
                ),
                shape
            )
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

/** A gauge that fills emerald, left to right. */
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
            .background(Lite.Elevated)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0.0, 1.0).toFloat())
                .height(height)
                .clip(shape)
                .background(
                    if (active) {
                        Brush.horizontalGradient(listOf(Lite.GradientStart, Lite.GradientEnd))
                    } else {
                        SolidColor(Lite.Faint)
                    }
                )
        )
    }
}

/** A status dot; its halo breathes only while the thing it marks is moving. */
@Composable
fun StatusDot(color: Color, size: Int = 7, breathing: Boolean = false) {
    if (!breathing) {
        Box(
            Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(color)
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "dot")
    val glow by transition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot-alpha"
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

/** One reading in a hero's telemetry strip: a dot and its figure on one line. */
@Composable
fun TelemetryItem(
    text: String,
    dot: Color,
    breathing: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StatusDot(dot, size = 6, breathing = breathing)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = if (breathing) Lite.Accent.copy(alpha = 0.82f) else Lite.Muted,
            fontSize = 9.sp,
            fontFamily = Lite.Mono,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

/** A label at nine pixels, letter-spaced: the small caps of the app. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = Lite.Faint,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
fun MonoText(
    text: String,
    size: Int = 12,
    color: Color = Lite.Text,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        color = color,
        fontSize = size.sp,
        fontFamily = Lite.Mono,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, color: Color = Lite.Muted, size: Int = 11) {
    Text(text = text, color = color, fontSize = size.sp, modifier = modifier)
}

/** The state pill at the top of the NODE tab. */
@Composable
fun StatusPill(text: String, color: Color, breathing: Boolean = false) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.38f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(color, size = 6, breathing = breathing)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = color,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
    }
}

/** Two figures side by side under a card's rule. */
@Composable
fun StatTile(label: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionLabel(label)
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            color = Lite.Text,
            fontSize = 18.sp,
            fontFamily = Lite.Mono,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sub != null) {
            Spacer(Modifier.height(2.dp))
            Muted(sub, size = 10)
        }
    }
}

/** A label/value line inside a card. */
@Composable
fun InfoRow(
    label: String,
    value: String,
    valueColor: Color = Lite.Text,
    mono: Boolean = false
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = Lite.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.sp,
            fontFamily = if (mono) Lite.Mono else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Lite.Hairline)
    )
}

@Composable
fun SpacerH(height: Int) = Spacer(Modifier.height(height.dp))

/** A full-width control: gradient when live, an inset outline when inert. */
@Composable
fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .height(48.dp)
            .clip(shape)
            .background(
                if (primary && enabled) {
                    Brush.horizontalGradient(listOf(Lite.AccentDeep, Lite.Accent))
                } else {
                    SolidColor(if (enabled) Lite.Elevated else Lite.Elevated.copy(alpha = 0.5f))
                }
            )
            .border(
                1.dp,
                if (primary && enabled) Color.Transparent else Lite.Hairline,
                shape
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> Lite.Faint
                primary -> Lite.OnAccent
                else -> Lite.Text
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
    }
}

/** A selectable segment, used for the storage mode. */
@Composable
fun Chip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) Lite.Accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(
                1.dp,
                when {
                    selected -> Lite.Accent.copy(alpha = 0.55f)
                    enabled -> Lite.Hairline
                    else -> Lite.Hairline.copy(alpha = 0.5f)
                },
                shape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = when {
                selected -> Lite.Accent
                enabled -> Lite.Muted
                else -> Lite.Faint
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
fun EmptyNote(text: String) {
    Text(
        text = text,
        color = Lite.Faint,
        fontSize = 11.sp,
        modifier = Modifier.padding(vertical = 6.dp)
    )
}

/** A short strip of a hash, the way the explorer prints proof. */
fun shortHash(hex: String, head: Int = 10, tail: Int = 6): String =
    if (hex.length <= head + tail + 1) hex else "${hex.take(head)}…${hex.takeLast(tail)}"
