package com.corejbh.pocketcorelite.place

import android.accounts.AccountManager
import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.archive.ARCHIVE_PREFIX
import com.corejbh.pocketcorelite.archive.PhoneBudget
import com.corejbh.pocketcorelite.archive.PhoneHistory
import com.corejbh.pocketcorelite.archive.Place
import com.corejbh.pocketcorelite.archive.PlaceKind
import com.corejbh.pocketcorelite.archive.PlaceProblem
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.ui.ActionButton
import com.corejbh.pocketcorelite.ui.CardBox
import com.corejbh.pocketcorelite.ui.Chip
import com.corejbh.pocketcorelite.ui.InfoRow
import com.corejbh.pocketcorelite.ui.Muted
import com.corejbh.pocketcorelite.ui.NoteBanner
import com.corejbh.pocketcorelite.ui.PocketColors
import com.corejbh.pocketcorelite.ui.ProgressLine
import com.corejbh.pocketcorelite.ui.ScreenHeader
import com.corejbh.pocketcorelite.ui.SectionLabel
import com.corejbh.pocketcorelite.ui.SpacerH
import com.corejbh.pocketcorelite.ui.StatusDot
import com.corejbh.pocketcorelite.ui.formatCount

/** Chooses the place of the archive and how much of it stays on the phone. */
@Composable
fun ArchivePlaceScreen(onBack: () -> Unit) {
    val state by ArchivePlaces.state.collectAsStateWithLifecycle()
    val node by LiteNode.state.collectAsStateWithLifecycle()
    val view = LocalView.current
    var clearing by remember { mutableStateOf<Place?>(null) }
    var wanted by remember { mutableStateOf<OtherArchive?>(null) }
    val idle = state.busy == null
    val status = state.status
    val current = status?.place

    val folders = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree != null) ArchivePlaces.chooseFolder(tree)
    }
    val accounts = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result.resultCode == Activity.RESULT_OK && name != null) ArchivePlaces.connectDrive(name)
    }
    var asking by rememberSaveable { mutableStateOf("") }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        ArchivePlaces.consentGiven(asking, result.data)
    }
    LaunchedEffect(state.consent) {
        val page = state.consent ?: return@LaunchedEffect
        asking = page.account
        ArchivePlaces.consentShown()
        consent.launch(IntentSenderRequest.Builder(page.page.intentSender).build())
    }
    fun pickAccount() {
        // Without Google's services the list would close at once and say nothing.
        if (AccountManager.get(view.context).authenticatorTypes.none { it.type == GoogleAccess.ACCOUNT_TYPE }) {
            ArchivePlaces.complain("This phone has no Google services. Pick a folder or a disk instead.")
            return
        }
        // Android's own list of accounts. The app learns only the one that is picked.
        val intent = AccountManager.newChooseAccountIntent(null, null, arrayOf(GoogleAccess.ACCOUNT_TYPE), null, null, null, null)
        try {
            accounts.launch(intent)
        } catch (error: ActivityNotFoundException) {
            ArchivePlaces.complain("This phone has no list of Google accounts.")
        }
    }

    // A long copy would stop when the phone falls asleep.
    val working = state.moving || state.taking != null
    DisposableEffect(working) {
        view.keepScreenOn = working
        onDispose { view.keepScreenOn = false }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Text(
            "BACK", Modifier.clickable(onClick = onBack).padding(top = 12.dp, bottom = 4.dp, end = 24.dp),
            color = PocketColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp
        )
        ScreenHeader(title = "Archive location", subtitle = "Where PocketCore Archive keeps the full history")
        SpacerH(12)

        state.error?.let {
            NoteBanner(it, PocketColors.Error)
            SpacerH(12)
        }
        state.message?.let {
            NoteBanner(it, PocketColors.Running)
            SpacerH(12)
        }

        CardBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Archive", Modifier.weight(1f))
                val (word, color) = when {
                    !idle -> "BUSY" to PocketColors.Accent
                    status == null || current == null -> "NOT CHOSEN" to PocketColors.Muted
                    status.problem != null -> problemWord(status.problem) to PocketColors.Error
                    else -> "READY" to PocketColors.Running
                }
                Word(word, color)
            }
            SpacerH(6)
            InfoRow("Kept in", current?.label ?: "not chosen yet", mono = false)
            InfoRow("Archive files there", status?.let { "${formatCount(it.packs.toLong())}, ${formatSize(it.bytes)}" } ?: "-")
            InfoRow("Free there", status?.freeBytes?.let(::formatSize) ?: "unknown")
            InfoRow("Whole history needs", "about 345 GB there (estimate)", mono = false)
            InfoRow("And each year", "about 38 GB more (estimate)", mono = false)
            state.busy?.let {
                SpacerH(6)
                Muted("$it...", color = PocketColors.Accent, size = 11)
            }
            if (idle) status?.message?.let {
                SpacerH(8)
                NoteBanner(it, PocketColors.Error)
            }
            SpacerH(8)
            Muted(
                if (current == null) "Choose a place first. START on the NODE tab then begins at the first block."
                else "The node brings every block here that it has validated, and reads it back before it deletes it on the phone.",
                color = PocketColors.Faint
            )
            SpacerH(12)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("LOOK AGAIN", ArchivePlaces::refresh, modifier = Modifier.weight(1f), enabled = idle)
                ActionButton("TEST", ArchivePlaces::check, modifier = Modifier.weight(1f), enabled = idle && status?.usable == true, filled = true)
            }
            SpacerH(8)
            Muted("TEST sends the first 960 blocks of Bitcoin there, rebuilds them from what comes back, compares every one and removes its files.")
            state.check?.let {
                SpacerH(8)
                NoteBanner("${formatCount(it.blocks.toLong())} blocks came back equal.", PocketColors.Running)
                InfoRow("Size", "${formatSize(it.originalBytes)} as ${formatSize(it.storedBytes)}")
                InfoRow("Time to write and check", "${formatCount(it.writeMillis)} ms")
                InfoRow("Time to read and rebuild", "${formatCount(it.readMillis)} ms")
            }
        }

        state.target?.let { target ->
            SpacerH(12)
            CardBox {
                SectionLabel("Move the archive")
                SpacerH(8)
                Muted(
                    "To ${target.label}. Every file is copied, read back and compared before the new place is used. " +
                        "The old copy stays until you delete it. Copying goes on only while this screen is open, and continues where it stopped."
                )
                state.move?.takeIf { state.moving }?.let {
                    SpacerH(10)
                    ProgressLine(if (it.totalBytes == 0L) 0.0 else it.bytes.toDouble() / it.totalBytes)
                    InfoRow("Checked", "${it.packs} of ${it.totalPacks} files, ${formatSize(it.bytes)}")
                }
                SpacerH(12)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.moving) ActionButton("STOP", ArchivePlaces::stopMoving, modifier = Modifier.weight(1f))
                    else {
                        ActionButton("COPY", ArchivePlaces::move, modifier = Modifier.weight(1f), enabled = idle, filled = true)
                        ActionButton("CANCEL", ArchivePlaces::cancelMove, modifier = Modifier.weight(1f), enabled = idle)
                    }
                }
            }
        }

        if (state.lost && !node.config.follows) {
            SpacerH(12)
            CardBox {
                SectionLabel("Another phone took over")
                SpacerH(8)
                Muted(
                    "Another phone goes on with this archive, so this one adds nothing to it any more. Two phones would write different " +
                        "files under the same names. The node here can go on by itself and keep only its newest blocks."
                )
                SpacerH(12)
                ActionButton("GO ON WITHOUT ADDING", ArchivePlaces::onlyUse, modifier = Modifier.fillMaxWidth(), enabled = idle, filled = true)
            }
        }

        if (current != null && current.kind != PlaceKind.PHONE) {
            SpacerH(12)
            OtherPhones(state, idle) { wanted = it }
        }

        for (place in state.previous) {
            SpacerH(12)
            CardBox {
                SectionLabel("Old copy")
                SpacerH(8)
                Muted("${place.label} still holds a copy from before the move. It takes up room and is not kept up to date.")
                SpacerH(12)
                ActionButton(
                    "DELETE OLD COPY", { clearing = place }, modifier = Modifier.fillMaxWidth(), enabled = idle, tint = PocketColors.Error
                )
            }
        }

        SpacerH(18)
        SectionLabel("Choose a place")
        SpacerH(10)
        val inDrive = current?.kind == PlaceKind.DRIVE
        Option(
            title = "Google Drive",
            text = "Pick an account and allow access on Google's page. The app can then see the files it made itself, and no others. " +
                "A free account has 15 GB.",
            chosen = inDrive
        ) {
            if (inDrive && status?.problem == PlaceProblem.SIGN_IN) {
                ActionButton(
                    "CONNECT AGAIN", { ArchivePlaces.connectDrive(current!!.address) }, modifier = Modifier.fillMaxWidth(), enabled = idle, filled = true
                )
                SpacerH(10)
            }
            ActionButton(if (inDrive) "ANOTHER ACCOUNT" else "USE GOOGLE DRIVE", ::pickAccount, modifier = Modifier.fillMaxWidth(), enabled = idle)
            if (inDrive) {
                SpacerH(16)
                DriveReserve(state)
            }
        }
        SpacerH(12)
        val inFolder = current?.kind == PlaceKind.FOLDER
        Option(
            title = "Folder or USB disk",
            text = "A folder on this phone, a card, or a disk at the USB port. Android asks which one.",
            chosen = inFolder
        ) {
            ActionButton(if (inFolder) "PICK ANOTHER" else "PICK A FOLDER", {
                try {
                    folders.launch(null)
                } catch (error: ActivityNotFoundException) {
                    ArchivePlaces.complain("This phone has no folder picker.")
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = idle)
        }
        SpacerH(12)
        val inside = current?.kind == PlaceKind.PHONE
        Option(
            title = "This phone, inside the app",
            text = "Free: ${state.phoneFreeBytes?.let(::formatSize) ?: "-"}. Android deletes this copy together with the app.",
            chosen = inside
        ) {
            if (!inside) ActionButton("USE THIS PHONE", ArchivePlaces::choosePhone, modifier = Modifier.fillMaxWidth(), enabled = idle)
        }

        SpacerH(18)
        SectionLabel("On this phone")
        SpacerH(10)
        PhoneCard(state)

        SpacerH(12)
        Muted(
            "The place is not trusted. This phone keeps a hash of every file and checks whatever comes back. " +
                "Near the top of the chain the state of the node is saved there once as well, about 16 GB, so that another phone can go on from it.",
            color = PocketColors.Faint
        )
        SpacerH(24)
    }

    wanted?.let { other ->
        val offer = other.offer ?: return@let
        fun take(adds: Boolean) {
            wanted = null
            ArchivePlaces.takeOver(other, adds)
        }
        AlertDialog(
            onDismissRequest = { wanted = null },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Who adds to the archive?") },
            text = {
                Text(
                    "${formatSize(offer.bytes)} are fetched, and Bitcoin Core on this phone checks every coin in it. Only then does it replace the node " +
                        "on this phone. If anything is wrong, it is not used.\n\nOnly one phone can add new blocks to the archive."
                )
            },
            confirmButton = {
                TextButton(onClick = { take(adds = false) }) { Text("THE OTHER PHONE", color = PocketColors.Accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { wanted = null }) { Text("CANCEL", color = PocketColors.Muted) }
                    TextButton(onClick = { take(adds = true) }) { Text("THIS PHONE", color = PocketColors.Accent) }
                }
            }
        )
    }

    clearing?.let { place ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Delete the old copy?") },
            text = { Text("The archive files in ${place.label} are deleted. First the app checks that none is missing in ${current?.label}.") },
            confirmButton = {
                TextButton(onClick = {
                    clearing = null
                    ArchivePlaces.clearPrevious(place)
                }) { Text("DELETE", color = PocketColors.Error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { clearing = null }) { Text("KEEP", color = PocketColors.Muted) } }
        )
    }
}

/** An account that holds photos and mail as well must not run full because of the archive. */
@Composable
private fun DriveReserve(state: PlacesState) {
    SectionLabel("Keep free in Google Drive")
    SpacerH(10)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (bytes in DRIVE_RESERVES) {
            Chip("${bytes / 1_000_000_000} GB", state.driveReserve == bytes, { ArchivePlaces.chooseDriveReserve(bytes) }, Modifier.weight(1f))
        }
    }
    SpacerH(8)
    Muted("When only this much is free, the node stops taking blocks and says so. Nothing is deleted, and it goes on when there is room again.")
}

/** How much of the chain stays on the phone. The sizes are estimates for today's chain. */
@Composable
private fun PhoneCard(state: PlacesState) {
    CardBox {
        SectionLabel("Readable without a connection")
        SpacerH(10)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("A week", state.history == PhoneHistory.WEEK, { ArchivePlaces.chooseHistory(PhoneHistory.WEEK) }, Modifier.weight(1f))
            Chip("A month", state.history == PhoneHistory.MONTH, { ArchivePlaces.chooseHistory(PhoneHistory.MONTH) }, Modifier.weight(1f))
        }
        SpacerH(14)
        SectionLabel("Limit on this phone")
        SpacerH(10)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (limit in PhoneBudget.LIMITS) {
                Chip("${limit / 1_000_000_000} GB", state.limitBytes == limit, { ArchivePlaces.chooseLimit(limit) }, Modifier.weight(1f))
            }
        }
        SpacerH(10)
        InfoRow("Needed at the end", "about ${formatSize(PhoneBudget.usual(state.history))} (estimate)", mono = false)
        InfoRow("At most needed", "about ${formatSize(PhoneBudget.most(state.history))} (estimate)", mono = false)
        if (state.limitBytes < PhoneBudget.least) {
            SpacerH(6)
            NoteBanner(
                "This is enough for most of the way. Near the end the node stops taking blocks and says so, and continues when the limit is raised. " +
                    "Nothing is lost.",
                PocketColors.Accent
            )
        } else if (state.history == PhoneHistory.MONTH && PhoneBudget.most(PhoneHistory.MONTH) > state.limitBytes) {
            val days = PhoneBudget.days(state.limitBytes)
            SpacerH(6)
            NoteBanner("A month does not fit into this limit. About ${days.first} to ${days.last} days do.", PocketColors.Warning)
        }
        SpacerH(8)
        Muted(
            "About 30 GB of it is the part of the archive that stays here: when, how much and from where to where. The rest of every older block goes to " +
                "the chosen place, and neither part can be read without the other. While the place has plenty of room, a copy of this part lies there too. " +
                "Uninstalling the app or clearing its data deletes what is here."
        )
        SpacerH(8)
        Muted(
            "Near the limit, copies of what is already there are deleted first, then blocks go there early. " +
                "The newest two days always stay. If files cannot be moved off the phone, the node stops taking blocks; it deletes nothing to make room."
        )
    }
}

/** Archives that another phone of the owner made in the same place. */
@Composable
private fun OtherPhones(state: PlacesState, idle: Boolean, onUse: (OtherArchive) -> Unit) {
    CardBox {
        SectionLabel("From another phone")
        SpacerH(8)
        Muted(
            "A phone that has piled up the chain leaves the state of its node here once. This phone can go on from it instead of beginning at the " +
                "first block. Bitcoin Core checks it here first, against a hash that is part of Bitcoin Core itself."
        )
        state.taking?.let {
            SpacerH(10)
            ProgressLine(if (it.total == 0L) 0.0 else it.bytes.toDouble() / it.total)
            InfoRow("Fetched", "${formatSize(it.bytes)} of ${formatSize(it.total)}")
            Muted("It goes on only while this screen is open, and continues where it stopped.")
            SpacerH(12)
            ActionButton("STOP", ArchivePlaces::stopTaking, modifier = Modifier.fillMaxWidth())
            return@CardBox
        }
        for (other in state.others.orEmpty()) {
            SpacerH(10)
            val offer = other.offer
            InfoRow("Archive", other.folder.removePrefix(ARCHIVE_PREFIX))
            InfoRow("State of its node", if (offer == null) "not saved yet" else "block ${formatCount(offer.height)}, ${formatSize(offer.bytes)}")
            if (offer != null) {
                SpacerH(8)
                ActionButton("CHECK AND USE", { onUse(other) }, modifier = Modifier.fillMaxWidth(), enabled = idle, filled = true)
            }
        }
        SpacerH(12)
        ActionButton("LOOK FOR ARCHIVES", ArchivePlaces::lookForOthers, modifier = Modifier.fillMaxWidth(), enabled = idle)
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
    PlaceProblem.OTHER_PHONE -> "OTHER PHONE"
}

@Composable
private fun Word(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color)
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
    }
}

@Composable
private fun Option(title: String, text: String, chosen: Boolean, actions: @Composable () -> Unit) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), color = PocketColors.Text, fontSize = 14.sp)
            if (chosen) Word("IN USE", PocketColors.Running)
        }
        SpacerH(6)
        Muted(text, size = 11)
        SpacerH(12)
        actions()
    }
}
