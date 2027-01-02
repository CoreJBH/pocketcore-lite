package com.corejbh.pocketcorelite.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.node.NodeStatus

/**
 * Copies [text] to the clipboard.
 *
 * [isSensitive] marks an RPC password or a wallet conf: from Android 13 the
 * system then hides the item's preview (and its content) in the clipboard
 * overlay and keeps it out of the clipboard history, which is what a secret
 * should never appear in.
 *
 * Android 12 and below has no such flag, so there the app does the hiding
 * itself: a sensitive copy is removed from the clipboard after
 * [SENSITIVE_CLIP_LIFETIME_MS], and the toast says so. A descriptor names every
 * address of somebody's wallet and a debug log names the daemon's paths, so
 * neither should stay readable in a clipboard another app can read.
 *
 * The timer runs on Android 13 too. The flag keeps the item out
 * of the clipboard preview and history, but it is still on the clipboard, and a
 * wallet descriptor is worth less the shorter it sits there. Every sensitive copy
 * is therefore removed after the same minute on every version, and the toast says
 * which of the two protections is in force.
 */
fun copyToClipboard(context: Context, label: String, text: String, isSensitive: Boolean = false) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    val markedSensitive = isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    if (isSensitive) {
        if (markedSensitive) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        manager.setPrimaryClip(clip)
        scheduleClipboardClear(context.applicationContext, manager, clip)
        Toast.makeText(
            context,
            if (markedSensitive) {
                "Copied. It is hidden from the clipboard preview and removed again in " +
                    "${SENSITIVE_CLIP_LIFETIME_MS / 1000} seconds."
            } else {
                "Copied. This Android version cannot hide it, so it is cleared in " +
                    "${SENSITIVE_CLIP_LIFETIME_MS / 1000} seconds."
            },
            Toast.LENGTH_LONG
        ).show()
        return
    }
    manager.setPrimaryClip(clip)
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

/** How long a sensitive copy stays on the clipboard. */
private const val SENSITIVE_CLIP_LIFETIME_MS = 60_000L

/**
 * Removes a sensitive copy after [SENSITIVE_CLIP_LIFETIME_MS].
 *
 * A listener is registered beside the timer as soon as the copy is made: a
 * clipboard change after that point belongs to something else, and the timer then
 * leaves the clipboard alone - which is what makes an unreadable clipboard
 * (Android 10-12 in the background, `getPrimaryClip()` null) safe to clear, since
 * a copy of another app's would have been seen by the listener
 * ([ClipboardClear.shouldClear]). The listener is removed with the
 * timer.
 *
 * On API 26-27, where `clearPrimaryClip()` does not exist yet, an empty clip is
 * set instead.
 */
private fun scheduleClipboardClear(context: Context, manager: ClipboardManager, clip: ClipData) {
    val copied = clip.getItemAt(0).coerceToText(context).toString()
    val changed = java.util.concurrent.atomic.AtomicBoolean(false)
    val listener = ClipboardManager.OnPrimaryClipChangedListener { changed.set(true) }
    runCatching { manager.addPrimaryClipChangedListener(listener) }
    Handler(Looper.getMainLooper()).postDelayed({
        runCatching { manager.removePrimaryClipChangedListener(listener) }
        val current = manager.primaryClip
        val currentText = if (current != null && current.itemCount > 0) {
            current.getItemAt(0).coerceToText(context).toString()
        } else if (current != null) {
            ""
        } else {
            null
        }
        if (!ClipboardClear.shouldClear(currentText, copied, changed.get())) return@postDelayed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.clearPrimaryClip()
        } else {
            manager.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }, SENSITIVE_CLIP_LIFETIME_MS)
}

/**
 * True where a sensitive copy is hidden by the system itself (Android 13+).
 *
 * The item is still removed after a minute either way; this only decides which
 * protection the note beside a sensitive COPY describes.
 */
fun clipboardHidesSensitiveCopies(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * The sentence shown beside a sensitive COPY on an Android version that has no
 * sensitive clipboard flag, so the timer is not a hidden behaviour.
 */
@Composable
fun ClipboardNote() {
    if (clipboardHidesSensitiveCopies()) return
    Muted(
        "Android 12 and below lets other apps read the clipboard. A copy here is removed again " +
            "after one minute, so paste it before then.",
        color = PocketColors.Warning
    )
}

@Composable
fun ScreenHeader(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Text(
            text = title,
            color = PocketColors.Text,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp
        )
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(text = subtitle, color = PocketColors.Muted, fontSize = 12.sp)
        }
    }
}

@Composable
fun CardBox(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            // The theme's glass, not a flat fill: the card is a
            // tint over the room, so it takes the colour of whatever it sits on.
            .background(PocketGradients.card)
            .border(1.dp, PocketColors.CardBorder, RoundedCornerShape(20.dp))
            .padding(18.dp)
    ) {
        content()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        color = PocketColors.Muted,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.4.sp
    )
}

/** The tag of a card whose controls do nothing yet. */
private const val LATER = "NOT YET"

/** How far a control that does nothing yet is dimmed. */
private const val INERT_ALPHA = 0.45f

/**
 * A card's title line. [later] adds the small tag at its right edge, in the slot
 * PocketCore's cards already use for "NO KEYS" and "HEIGHT OR HASH", so saying
 * that a card does nothing yet does not move anything on it.
 */
@Composable
fun CardHeader(title: String, later: Boolean = false, tag: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(title, Modifier.weight(1f))
        val text = if (later) LATER else tag
        if (text != null) {
            Text(
                text = text,
                color = PocketColors.Faint,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
    }
}

@Composable
fun StatusDot(color: Color, size: Int = 7) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun StatusPill(status: NodeStatus, detail: String?, syncing: Boolean) {
    val (label, color) = when (status) {
        NodeStatus.RUNNING -> if (syncing) "SYNCING" to PocketColors.Accent else "RUNNING" to PocketColors.Running
        NodeStatus.STARTING -> "STARTING" to PocketColors.Accent
        NodeStatus.STOPPING -> "STOPPING" to PocketColors.Warning
        NodeStatus.WAITING -> "WAITING" to PocketColors.Warning
        NodeStatus.ERROR -> "ERROR" to PocketColors.Error
        NodeStatus.STOPPED -> "STOPPED" to PocketColors.Muted
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(PocketColors.CardElevated)
            .border(1.dp, PocketColors.Hairline, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(color)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
    }
}

@Composable
fun StatTile(label: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(PocketGradients.card)
            .border(1.dp, PocketColors.CardBorder, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        SectionLabel(label)
        Spacer(Modifier.height(8.dp))
        Text(
            text = value,
            color = PocketColors.Text,
            // Three tiles share a row, and only six characters of the usual size fit in one.
            fontSize = if (value.length > 6) (19f * 6 / value.length).sp else 19.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sub != null) {
            Spacer(Modifier.height(4.dp))
            Text(text = sub, color = PocketColors.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun InfoRow(
    label: String,
    value: String,
    mono: Boolean = true,
    truncate: Boolean = false,
    copyLabel: String? = null,
    copyValue: String? = null,
    copySensitive: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp)
            .then(
                if (copyValue != null) Modifier.clickable {
                    copyToClipboard(context, copyLabel ?: label, copyValue, copySensitive)
                } else Modifier
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = PocketColors.Muted, fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            color = PocketColors.Text,
            fontSize = 12.sp,
            fontFamily = if (mono) Mono else null,
            textAlign = TextAlign.End,
            maxLines = if (truncate) 1 else 2,
            overflow = TextOverflow.Ellipsis
        )
        if (copyValue != null) {
            Spacer(Modifier.width(8.dp))
            Text(text = "COPY", color = PocketColors.Accent, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
        }
    }
}

/**
 * One of the wide action buttons a tab controls the node with.
 *
 * Two looks say "this one applies": [filled], the deep emerald gradient,
 * and [outlineGlow], a dark dark surface with a emerald border and a soft ring
 * inside it. The NODE tab uses the outline so its pair matches the block tiles
 * above it - a lit emerald fill there was the brightest thing on the screen - while
 * the other tabs' primary actions keep the gradient.
 *
 * STOP keeps a transparent face on the card it sits on: nothing about it should
 * look like the button the hand is being asked to press.
 *
 * An unavailable button keeps the inset surface and a faint label either way, so
 * which of a pair applies is a difference in weight, not just in colour.
 */
@Composable
fun ActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    filled: Boolean = false,
    modifier: Modifier = Modifier,
    tint: Color = PocketColors.Text,
    outlineGlow: Boolean = false
) {
    val shape = RoundedCornerShape(14.dp)
    val lit = enabled && outlineGlow
    val accent = PocketColors.Accent
    val background = when {
        !enabled -> SolidColor(PocketColors.CardElevated)
        lit -> PocketGradients.tile
        filled -> PocketGradients.accent
        else -> SolidColor(Color.Transparent)
    }
    val content = when {
        !enabled -> PocketColors.Faint
        filled -> PocketColors.OnAccent
        else -> tint
    }
    val outline = when {
        !enabled -> PocketColors.Hairline
        lit -> accent.copy(alpha = 0.70f)
        filled -> accent.copy(alpha = 0.40f)
        else -> PocketColors.Hairline
    }
    Box(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(background)
            .drawBehind {
                // The bloom a lit emerald border leaves on a dark surface, drawn
                // inside the button because the shape is clipped.
                if (!lit) return@drawBehind
                val inset = 1.5.dp.toPx()
                drawRoundRect(
                    color = accent.copy(alpha = 0.11f),
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2, size.height - inset * 2),
                    cornerRadius = CornerRadius(12.5.dp.toPx()),
                    style = Stroke(width = 5.dp.toPx())
                )
            }
            .border(1.dp, outline, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            color = content,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
fun ProgressLine(fraction: Double, color: Color = PocketColors.Accent) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(50))
            .background(PocketColors.CardElevated)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0.0, 1.0).toFloat())
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(color)
        )
    }
}

@Composable
fun Chip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(38.dp)
            .alpha(if (enabled) 1f else INERT_ALPHA)
            .clip(shape)
            .background(if (selected) PocketGradients.accent else SolidColor(Color.Transparent))
            .border(
                1.dp,
                if (selected) PocketColors.Accent.copy(alpha = 0.65f) else PocketColors.Hairline,
                shape
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 4.dp),
            color = if (selected) PocketColors.OnAccent else PocketColors.Muted,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).alpha(if (enabled) 1f else INERT_ALPHA),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, color = PocketColors.Text, fontSize = 14.sp)
            Spacer(Modifier.height(3.dp))
            Text(text = description, color = PocketColors.Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = PocketColors.OnAccent,
                checkedTrackColor = PocketColors.Running,
                uncheckedThumbColor = PocketColors.Muted,
                uncheckedTrackColor = PocketColors.CardElevated,
                uncheckedBorderColor = PocketColors.Hairline,
                // The row itself is dimmed, so the switch keeps its own colours.
                disabledUncheckedThumbColor = PocketColors.Muted,
                disabledUncheckedTrackColor = PocketColors.CardElevated,
                disabledUncheckedBorderColor = PocketColors.Hairline
            )
        )
    }
}

@Composable
fun Divider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(PocketColors.Hairline)
    )
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, color: Color = PocketColors.Muted, size: Int = 10) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size.sp,
        lineHeight = (size + 4).sp
    )
}

@Composable
fun MonoText(text: String, size: Int = 12, color: Color = PocketColors.Text, style: TextStyle = TextStyle()) {
    Text(text = text, color = color, fontSize = size.sp, fontFamily = Mono, style = style)
}

@Composable
fun EmptyNote(text: String) {
    Text(
        text = text,
        color = PocketColors.Faint,
        fontSize = 12.sp,
        modifier = Modifier.padding(vertical = 6.dp)
    )
}

@Composable
fun SpacerH(height: Int) {
    Spacer(Modifier.height(height.dp))
}

@Composable
fun RowSpacer() = Spacer(Modifier.width(10.dp))

@Composable
fun WrapRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

/**
 * Input used for block hashes, transaction ids, descriptors and raw
 * transactions: monospaced, dark, and able to hold several lines of hex.
 */
@Composable
fun MonoField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 1,
    enabled: Boolean = true,
    showCounter: Boolean = false,
    glow: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    // The text comes back through the app's state a moment after each key. Shown from there, it
    // would undo the keys that were pressed in between, so what is typed is kept here as well.
    var typed by remember { mutableStateOf(value) }
    var sent by remember { mutableStateOf(listOf<String>()) }
    LaunchedEffect(value) {
        val own = sent.indexOf(value)
        if (own >= 0) sent = sent.drop(own + 1) else {
            sent = emptyList()
            typed = value
        }
    }
    GlowRing(focused && glow && enabled, modifier) {
        androidx.compose.material3.OutlinedTextField(
            value = typed,
            onValueChange = {
                if (it != typed) sent = sent + it
                typed = it
                onValueChange(it)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            interactionSource = interactionSource,
            placeholder = {
                Text(text = placeholder, color = PocketColors.Faint, fontSize = 11.sp, fontFamily = Mono)
            },
            textStyle = androidx.compose.ui.text.TextStyle(
                color = PocketColors.Text,
                fontSize = 11.sp,
                fontFamily = Mono
            ),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            shape = RoundedCornerShape(12.dp),
            supportingText = if (showCounter) {
                { Text(text = "${typed.count { !it.isWhitespace() }} characters", color = PocketColors.Faint, fontSize = 9.sp) }
            } else {
                null
            },
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PocketColors.Accent,
                unfocusedBorderColor = PocketColors.Hairline,
                focusedContainerColor = PocketColors.CardElevated,
                unfocusedContainerColor = PocketColors.CardElevated,
                disabledContainerColor = PocketColors.Card,
                cursorColor = PocketColors.Accent
            )
        )
    }
}

/** Small inline banner for notes and errors inside a card. */
@Composable
fun NoteBanner(text: String, tone: Color = PocketColors.Muted) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PocketColors.CardElevated)
            .padding(10.dp)
    ) {
        Text(text = text, color = tone, fontSize = 11.sp)
    }
}
