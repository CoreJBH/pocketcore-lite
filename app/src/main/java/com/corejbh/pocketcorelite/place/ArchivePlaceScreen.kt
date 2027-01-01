package com.corejbh.pocketcorelite.place

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.archive.Place
import com.corejbh.pocketcorelite.archive.PlaceKind
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.core.formatBytes
import com.corejbh.pocketcorelite.core.formatCount

/**
 * Chooses the place of the archive, in PocketCore's shapes: the same header, the
 * same cards on hairlines, the same rows and buttons. The colours come from the
 * theme, and the pieces are private to this file, so the other screens can be
 * redrawn without touching it.
 */
@Composable
fun ArchivePlaceScreen(onBack: () -> Unit) {
    val state by ArchivePlaces.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) ArchivePlaces.chooseFolder(tree)
    }
    var clearing by remember { mutableStateOf<Place?>(null) }
    var driveOpen by rememberSaveable { mutableStateOf(false) }
    val idle = state.busy == null
    val status = state.status
    val current = status?.place

    // A long copy would stop when the phone falls asleep.
    val view = LocalView.current
    DisposableEffect(state.moving) {
        view.keepScreenOn = state.moving
        onDispose { view.keepScreenOn = false }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Header(onBack)
        Gap(12)

        state.error?.let {
            Note(it, MaterialTheme.colorScheme.error)
            Gap(12)
        }
        state.message?.let {
            Note(it, MaterialTheme.colorScheme.primary)
            Gap(12)
        }

        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Archive", Modifier.weight(1f))
                val (word, color) = when {
                    state.busy != null -> "BUSY" to MaterialTheme.colorScheme.primary
                    status == null || current == null -> "NOT CHOSEN" to muted()
                    status.problem != null -> problemWord(status.problem) to MaterialTheme.colorScheme.error
                    else -> "READY" to MaterialTheme.colorScheme.primary
                }
                Pill(word, color)
            }
            Gap(10)
            Info("Kept in", current?.label ?: "Not chosen yet")
            Info("Archive files there", status?.let { "${formatCount(it.packs.toLong())}, ${formatBytes(it.bytes)}" } ?: "--")
            Info("Free there", status?.freeBytes?.let(::formatBytes) ?: "Unknown")
            Info("Whole history needs", "about 334 GB (estimate)")
            state.busy?.let {
                Gap(6)
                Quiet("$it...", color = MaterialTheme.colorScheme.primary)
            }
            if (idle) status?.message?.let {
                Gap(8)
                Note(it, MaterialTheme.colorScheme.error)
            }
            if (current == null) {
                Gap(6)
                Quiet("Until a place is chosen, finished archive files wait on this phone.")
            }
            Gap(12)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("LOOK AGAIN", ArchivePlaces::refresh, Modifier.weight(1f), idle)
                Action("TEST", ArchivePlaces::check, Modifier.weight(1f), idle && status?.usable == true)
            }
            Gap(8)
            Quiet("Test sends the first 1,000 blocks of Bitcoin there, rebuilds them from what comes back, compares every one and removes its files.")
            state.check?.let {
                Gap(8)
                Info("Blocks that came back equal", formatCount(it.blocks.toLong()))
                Info("Size", "${formatBytes(it.originalBytes)} as ${formatBytes(it.storedBytes)}")
                Info("Time to write and check", "${it.writeMillis} ms")
                Info("Time to read and rebuild", "${it.readMillis} ms")
            }
        }

        state.target?.let { target ->
            Gap(12)
            Card {
                Label("Move the archive")
                Gap(8)
                Quiet(
                    "To ${target.label}. Every file is copied, read back and compared before the new place is used. " +
                        "The old copy stays until you delete it. The copy goes on only while this screen is open, and continues where it stopped."
                )
                state.move?.takeIf { state.moving }?.let {
                    Gap(10)
                    Bar(if (it.totalBytes == 0L) 0f else it.bytes.toFloat() / it.totalBytes)
                    Gap(6)
                    Info("Checked", "${it.packs} of ${it.totalPacks} files, ${formatBytes(it.bytes)}")
                }
                Gap(12)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.moving) Action("STOP", ArchivePlaces::stopMoving, Modifier.weight(1f))
                    else {
                        Action("COPY", ArchivePlaces::move, Modifier.weight(1f), idle, filled = true)
                        Action("CANCEL", ArchivePlaces::cancelMove, Modifier.weight(1f), idle)
                    }
                }
            }
        }

        for (place in state.previous) {
            Gap(12)
            Card {
                Label("Old copy")
                Gap(8)
                Quiet("${place.label} still holds a copy from before the move. It takes up room and is no longer kept up to date.")
                Gap(12)
                Action("DELETE OLD COPY", { clearing = place }, Modifier.fillMaxWidth(), idle, tint = MaterialTheme.colorScheme.error)
            }
        }

        Gap(18)
        Label("Choose a place")
        Gap(10)
        Option(
            title = "Folder or USB disk",
            text = "A folder on this phone, a card, or a disk at the USB port. Android asks which one. Google Drive does not appear there.",
            chosen = current?.kind == PlaceKind.FOLDER,
            action = if (current?.kind == PlaceKind.FOLDER) "PICK ANOTHER" else "PICK A FOLDER",
            enabled = idle
        ) {
            try {
                picker.launch(null)
            } catch (error: ActivityNotFoundException) {
                // Every phone has the picker unless somebody disabled it.
            }
        }
        Gap(12)
        Option(
            title = "Google Drive",
            text = if (state.driveConnected) "Connected. The app sees only the files it made itself."
            else "Not connected. It needs a registration at Google, once, and then your permission.",
            chosen = current?.kind == PlaceKind.DRIVE,
            action = when {
                !state.driveConnected || status?.problem == PlaceProblem.SIGN_IN -> if (driveOpen) "HIDE" else "CONNECT"
                current?.kind == PlaceKind.DRIVE -> null
                else -> "USE GOOGLE DRIVE"
            },
            enabled = idle
        ) {
            if (!state.driveConnected || status?.problem == PlaceProblem.SIGN_IN) driveOpen = !driveOpen else ArchivePlaces.chooseDrive()
        }
        if (state.driveCode != null || (driveOpen && (!state.driveConnected || status?.problem == PlaceProblem.SIGN_IN))) {
            Gap(12)
            DriveCard(state, idle)
        }
        Gap(12)
        Option(
            title = "This phone, inside the app",
            text = "Free: ${state.phoneFreeBytes?.let(::formatBytes) ?: "--"}. Android deletes this copy together with the app.",
            chosen = current?.kind == PlaceKind.PHONE,
            action = if (current?.kind == PlaceKind.PHONE) null else "USE THIS PHONE",
            enabled = idle,
            onClick = ArchivePlaces::choosePhone
        )
        Gap(12)
        Quiet(
            "PocketCore Archive does not trust the place. It keeps a hash of every file on this phone and checks whatever comes back. " +
                "The list that says what is in the files stays on this phone too, so the files alone are not a backup.",
            color = faint()
        )
        Gap(24)
    }

    clearing?.let { place ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            title = { Text("Delete the old copy?") },
            text = { Text("The archive files in ${place.label} are deleted. The copy in ${current?.label} is checked for missing files first.") },
            confirmButton = {
                TextButton(onClick = {
                    clearing = null
                    ArchivePlaces.clearPrevious(place)
                }) { Text("DELETE", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { clearing = null }) { Text("KEEP") } }
        )
    }
}

private fun problemWord(problem: PlaceProblem) = when (problem) {
    PlaceProblem.MISSING -> "NOT FOUND"
    PlaceProblem.NO_ACCESS -> "NO ACCESS"
    PlaceProblem.FULL -> "FULL"
    PlaceProblem.OFFLINE -> "OFFLINE"
    PlaceProblem.SIGN_IN -> "CONNECT AGAIN"
    PlaceProblem.INCOMPLETE -> "FILES MISSING"
    PlaceProblem.UNSUITABLE -> "NOT SUITABLE"
    PlaceProblem.DAMAGED -> "DAMAGED"
}

@Composable
private fun DriveCard(state: PlacesState, idle: Boolean) {
    val context = LocalContext.current
    var id by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    Card {
        Label("Connect Google Drive")
        Gap(8)
        val code = state.driveCode
        if (code == null) {
            Quiet(
                "1. At console.cloud.google.com make a project and turn on the Google Drive API.\n" +
                    "2. Set up the consent screen for external users and publish it. Otherwise the permission ends after 7 days.\n" +
                    "3. Make an OAuth client of the type \"TVs and Limited Input devices\".\n" +
                    "4. Enter its ID and secret here."
            )
            Gap(10)
            Field(id, { id = it }, "Client ID")
            Gap(8)
            Field(secret, { secret = it }, "Client secret", hidden = true)
            Gap(12)
            Action(
                "GET A CODE", { ArchivePlaces.connectDrive(id, secret) }, Modifier.fillMaxWidth(),
                idle && id.isNotBlank() && secret.isNotBlank(), filled = true
            )
        } else {
            Quiet("Enter this code on Google's page and allow access. This screen notices by itself.")
            Gap(10)
            Text(
                code.userCode, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface, fontSize = 26.sp,
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, letterSpacing = 2.sp, textAlign = TextAlign.Center
            )
            Gap(4)
            Text(code.page, Modifier.fillMaxWidth(), color = muted(), fontSize = 12.sp, textAlign = TextAlign.Center)
            Gap(12)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("OPEN PAGE", {
                    // The address came over the network, so only Google's own is opened.
                    val page = Uri.parse(code.page)
                    if (page.scheme == "https" && (page.host == "google.com" || page.host?.endsWith(".google.com") == true)) try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, page))
                    } catch (error: ActivityNotFoundException) {
                        // Without a browser the code can be entered on another device.
                    }
                }, Modifier.weight(1f), filled = true)
                Action("CANCEL", ArchivePlaces::cancelDrive, Modifier.weight(1f))
            }
        }
    }
}

// ------------------------------------------------- PocketCore's shapes, in small

@Composable
private fun muted() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)

@Composable
private fun faint() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)

@Composable
private fun hairline() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)

@Composable
private fun inset() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)

@Composable
private fun Gap(height: Int) = Spacer(Modifier.height(height.dp))

@Composable
private fun Header(onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Text(
            "BACK", Modifier.clickable(onClick = onBack).padding(vertical = 10.dp), color = MaterialTheme.colorScheme.primary,
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp
        )
        Text("Archive location", color = MaterialTheme.colorScheme.onBackground, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
        Gap(4)
        Text("Where PocketCore Archive keeps the full history", color = muted(), fontSize = 12.sp)
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, hairline(), shape)
            .padding(18.dp),
        content = content
    )
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier, color = muted(), fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.4.sp)

@Composable
private fun Quiet(text: String, color: Color = muted()) = Text(text, color = color, fontSize = 11.sp, lineHeight = 15.sp)

@Composable
private fun Info(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = muted(), fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
        Text(
            value, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp,
            textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape).background(inset()).border(1.dp, hairline(), shape).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
    }
}

@Composable
private fun Note(text: String, tone: Color) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(inset()).padding(10.dp)) {
        Text(text, color = tone, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun Bar(fraction: Float) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.fillMaxWidth().height(6.dp).clip(shape).background(inset())) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(6.dp).clip(shape).background(MaterialTheme.colorScheme.primary))
    }
}

@Composable
private fun Action(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface
) {
    val shape = RoundedCornerShape(14.dp)
    val lit = filled && enabled
    Box(
        modifier
            .height(46.dp)
            .clip(shape)
            .background(if (lit) MaterialTheme.colorScheme.primary else if (enabled) Color.Transparent else inset())
            .border(1.dp, if (lit) Color.Transparent else hairline(), shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, Modifier.padding(horizontal = 8.dp),
            color = if (!enabled) faint() else if (filled) MaterialTheme.colorScheme.onPrimary else tint,
            fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, maxLines = 1
        )
    }
}

@Composable
private fun Option(title: String, text: String, chosen: Boolean, action: String?, enabled: Boolean, onClick: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (chosen) Pill("IN USE", MaterialTheme.colorScheme.primary)
        }
        Gap(6)
        Quiet(text)
        if (action != null) {
            Gap(12)
            Action(action, onClick, Modifier.fillMaxWidth(), enabled)
        }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, hidden: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(hint, color = faint(), fontSize = 12.sp) },
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
        singleLine = true,
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        shape = RoundedCornerShape(12.dp)
    )
}
