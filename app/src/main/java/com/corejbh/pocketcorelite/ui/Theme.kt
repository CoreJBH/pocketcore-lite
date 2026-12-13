package com.corejbh.pocketcorelite.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import com.corejbh.pocketcorelite.core.LiteColors

/**
 * The black-and-emerald room.
 *
 * This is PocketCore's screen with the light changed: the same flat backdrop,
 * the same single aura above the top edge, the same glass cards on hairlines.
 * Nothing about the layout is Lite-specific, which is the point - the prototype
 * should be recognisable as the same app, one colour family over.
 */
object Lite {
    val Backdrop = Color(LiteColors.BACKDROP)
    val CardTop = Color(LiteColors.CARD_TOP)
    val CardBottom = Color(LiteColors.CARD_BOTTOM)
    val CardBorder = Color(LiteColors.CARD_BORDER)
    val Elevated = Color(LiteColors.ELEVATED)
    val Hairline = Color(LiteColors.HAIRLINE)
    val HeroTop = Color(LiteColors.HERO_TOP)
    val HeroBottom = Color(LiteColors.HERO_BOTTOM)
    val Text = Color(LiteColors.TEXT)
    val Muted = Color(LiteColors.MUTED)
    val Faint = Color(LiteColors.FAINT)
    val Accent = Color(LiteColors.ACCENT)
    val AccentDeep = Color(LiteColors.ACCENT_DEEP)
    val OnAccent = Color(LiteColors.ON_ACCENT)
    val Running = Color(LiteColors.RUNNING)
    val Warning = Color(LiteColors.WARNING)
    val Error = Color(LiteColors.ERROR)
    val GradientStart = Color(LiteColors.GRADIENT_START)
    val GradientEnd = Color(LiteColors.GRADIENT_END)

    val Mono = FontFamily.Monospace
}

private val darkScheme = darkColorScheme(
    primary = Lite.Accent,
    onPrimary = Lite.OnAccent,
    secondary = Lite.AccentDeep,
    background = Lite.Backdrop,
    onBackground = Lite.Text,
    surface = Lite.CardTop,
    onSurface = Lite.Text,
    error = Lite.Error
)

@Composable
fun PocketCoreLiteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkScheme,
        typography = Typography(
            bodyMedium = TextStyle(fontFamily = FontFamily.Default),
            bodySmall = TextStyle(fontFamily = FontFamily.Default)
        ),
        content = content
    )
}
