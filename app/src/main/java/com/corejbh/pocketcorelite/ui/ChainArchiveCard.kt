package com.corejbh.pocketcorelite.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.chain.ArchiverState
import com.corejbh.pocketcorelite.chain.Hold
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.place.ArchivePlaceActivity
import com.corejbh.pocketcorelite.place.ArchivePlaces
import com.corejbh.pocketcorelite.place.adviceFor
import com.corejbh.pocketcorelite.place.formatSize
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** SYNC: how far the chain has been archived, where it is, and why it waits when it does. */
@Composable
fun ChainArchiveCard(state: NodeUiState) {
    val context = LocalContext.current
    val places by ArchivePlaces.state.collectAsStateWithLifecycle()
    val now = state.archive.state
    val place = places.status?.place
    val headers = state.headers
    CardBox {
        CardHeader(
            "Archive",
            tag = when {
                state.config.follows -> "ANOTHER PHONE"
                !state.config.archives -> "MAINNET ONLY"
                !state.archive.running -> "STOPPED"
                now?.hold == Hold.PLACE || now?.hold == Hold.LIMIT || now?.hold == Hold.GAPS || state.archive.failure != null -> "WAITING"
                else -> "WORKING"
            }
        )
        SpacerH(10)
        if (!state.config.archives) {
            Muted(
                if (state.config.follows) "Another phone adds to the archive. This one went on from what it had saved, after Bitcoin Core checked it here, " +
                    "and validates every new block itself. It keeps only the newest blocks."
                else "Only mainnet is archived. ${state.config.network.label} keeps its newest blocks on the phone."
            )
            return@CardBox
        }
        Muted(
            "Each block that Bitcoin Core has validated here is compressed, rebuilt from the compressed form and compared, " +
                "then brought to the archive's place. It leaves the phone after it was read back from there. " +
                "Nothing is left out: every block can be given back exactly as it was. Signatures, addresses, pictures and texts are in the place. " +
                "When, how much and from where to where stays on this phone."
        )
        SpacerH(12)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Archived", formatCount(now?.archived ?: 0L), "blocks", Modifier.weight(1f))
            StatTile("In place", formatSize(now?.storedBytes ?: 0L), "read back", Modifier.weight(1f))
            StatTile("Phone", formatSize(now?.phoneBytes ?: 0L), "of ${formatSize(places.limitBytes)}", Modifier.weight(1f))
        }
        SpacerH(14)
        // Of the whole chain: the first years are small blocks, so this is a share of blocks and not of bytes.
        val share = if (headers > 0 && now != null) (now.stored.toDouble() / headers).coerceIn(0.0, 1.0) else 0.0
        GradientProgress(fraction = share, active = state.archive.running)
        SpacerH(8)
        Muted(
            if (headers > 0 && now != null) "${formatCount(now.stored)} of ${formatCount(headers)} blocks are in their place" else "Nothing archived yet",
            size = 11
        )
        note(state, now, places.limitBytes)?.let { (text, serious) ->
            SpacerH(10)
            NoteBanner(text, if (serious) PocketColors.Warning else PocketColors.Accent)
        }
        GapsNote(state)
        SpacerH(10)
        InfoRow("Place", place?.label ?: "not chosen yet", mono = false, truncate = true)
        InfoRow("Validated here", if (state.blockchain != null) formatCount(state.blocks) else "-")
        InfoRow("Stays on this phone", formatSize(now?.flowBytes ?: 0L))
        InfoRow("Waiting to be sent", formatSize(now?.waitingBytes ?: 0L))
        InfoRow("Blocks as they came", formatSize(now?.originalBytes ?: 0L))
        InfoRow("In the archive", archivedSize(now))
        InfoRow("Bitcoin Core on the phone", formatSize(now?.coreBytes ?: 0L))
        SpacerH(12)
        ActionButton(
            "ARCHIVE LOCATION",
            onClick = { context.startActivity(Intent(context, ArchivePlaceActivity::class.java)) },
            modifier = Modifier.fillMaxWidth(),
            filled = place == null
        )
    }
}

/**
 * Blocks are missing in the place. The owner decides, because the one way takes long
 * and the other leaves them missing. Shown before the node runs as well, so that
 * nobody adds to such an archive for a day first.
 */
@Composable
fun GapsNote(state: NodeUiState) {
    val places by ArchivePlaces.state.collectAsStateWithLifecycle()
    val now = state.archive.state
    val gaps = (if (state.archive.running) now?.gaps else places.status?.gaps) ?: return
    var asking by remember { mutableStateOf(false) }
    val waits = !state.archive.running || now?.hold == Hold.GAPS
    SpacerH(10)
    NoteBanner(
        if (gaps.all) "The archive is not in its place any more: none of its files is there. If its folder is in the trash, take it out, and the " +
            "archive goes on by itself. Otherwise start over, with a new archive in a new folder."
        else "${formatCount(gaps.blocks)} blocks are missing from the archive, the first at block ${formatCount(gaps.firstHeight)}. " +
            "Versions 0.3.0 and 0.3.1 could leave blocks out when they sent them. Every block was validated before, so the coins on this phone " +
            "are right. But only an archive that is made again from the first block has all of them.",
        PocketColors.Warning
    )
    SpacerH(10)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton("START OVER", onClick = { asking = true }, modifier = Modifier.weight(1f), filled = waits, enabled = places.busy == null)
        if (waits && state.archive.running) {
            ActionButton("GO ON WITHOUT", onClick = ArchivePlaces::goOnWithGaps, modifier = Modifier.weight(1f), enabled = places.busy == null)
        }
    }
    (places.busy ?: places.error)?.let {
        SpacerH(8)
        Muted(it, size = 11)
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        containerColor = PocketColors.CardElevated,
        titleContentColor = PocketColors.Text,
        textContentColor = PocketColors.Muted,
        title = { Text("Start over?") },
        text = {
            Text(
                "The node stops and deletes its blocks and coins from this phone. It then begins again by itself, at the first block, and archives into a " +
                    "new folder. The old folder is not touched. You can delete it yourself."
            )
        },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                ArchivePlaces.startOver()
            }) { Text("START OVER", color = PocketColors.Warning, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("CANCEL", color = PocketColors.Accent, fontWeight = FontWeight.SemiBold) } }
    )
}

private fun archivedSize(state: ArchiverState?): String {
    val share = state?.takeIf { it.originalBytes > 0 }?.let { it.archivedBytes * 100.0 / it.originalBytes } ?: return formatSize(0)
    return String.format(Locale.US, "%s (%.0f%%)", formatSize(state.archivedBytes), share)
}

/** What the owner should know now, and whether something is to be done about it. */
private fun note(state: NodeUiState, now: ArchiverState?, limit: Long): Pair<String, Boolean>? {
    if (state.status == NodeStatus.STOPPED && now == null) {
        return Pair("Choose the archive's place, then press START on the NODE tab. It begins at the first block.", false)
    }
    if (!state.archive.running) return null
    state.archive.failure?.let { return Pair("Something went wrong and is tried again: $it. Nothing was lost.", true) }
    val problem = now?.problem
    if (problem != null) {
        val waiting = if (now.hold == Hold.PLACE) " No new blocks are taken until then." else " It is tried again by itself."
        return Pair("${now.message ?: "The place cannot be reached"}. ${adviceFor(problem)}$waiting", true)
    }
    if (now != null && now.withoutFlow > 0) {
        return Pair(
            "${formatCount(now.withoutFlow)} old blocks cannot be read here: the part of the archive that stays on a phone is not on this one. If there are " +
                "copies of it in the archive's place, they are fetched by themselves. New blocks are validated and archived all the same.",
            true
        )
    }
    return when (now?.hold) {
        Hold.LIMIT -> Pair(
            "The limit of ${formatSize(limit)} is reached, and nothing more can leave the phone: what is left is what Bitcoin Core " +
                "needs to go on. Nothing was deleted. Choose a higher limit in ARCHIVE LOCATION to continue.",
            true
        )
        Hold.BEHIND -> Pair("New blocks are paused until the ones on the phone have reached the archive. They go on by themselves.", false)
        else -> null
    }
}

/** The licences of what other people made and this app contains. */
@Composable
fun LicensesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        text = withContext(Dispatchers.IO) {
            listOf("licenses/bitcoin-core.txt", "licenses/libsecp256k1.txt", "ip-country_NOTICE.txt").joinToString("\n\n\n") { name ->
                context.assets.open(name).use { it.readBytes().decodeToString().trim() }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PocketColors.CardElevated,
        titleContentColor = PocketColors.Text,
        textContentColor = PocketColors.Muted,
        title = { Text("Licenses") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(text = text, color = PocketColors.Muted, fontSize = 9.sp, fontFamily = Mono, lineHeight = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("CLOSE", color = PocketColors.Accent, fontWeight = FontWeight.SemiBold) }
        }
    )
}
