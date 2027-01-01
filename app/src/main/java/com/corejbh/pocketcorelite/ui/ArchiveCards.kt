package com.corejbh.pocketcorelite.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.core.StorageMode
import com.corejbh.pocketcorelite.core.TransitionPhase
import com.corejbh.pocketcorelite.core.formatRatio
import com.corejbh.pocketcorelite.place.ArchivePlaceActivity

/*
 * What Lite has and PocketCore does not: the block archive.
 *
 * One card at the end of SYNC, EXPLORE and SETTINGS, built from PocketCore's own
 * parts, so the rest of each tab stays PocketCore's card for card. Every figure
 * here is measured on the sample archive, and every button works.
 */

private val LiteUiState.archived: Boolean get() = mode == StorageMode.REENCODED_ARCHIVE

/** SYNC: build the archive, check it, drop it, and what it takes on disk. */
@Composable
fun ArchiveCard(state: LiteUiState, onBuild: () -> Unit, onPrune: () -> Unit, onVerify: () -> Unit) {
    val stats = state.stats
    val stored = (stats?.blockCount ?: 0L) > 0L
    CardBox {
        CardHeader("Re-encoded archive", tag = "4 SAMPLE BLOCKS")
        SpacerH(10)
        Muted(
            "Four real blocks ship with the app. BUILD re-encodes them on this phone, rebuilds each one " +
                "and compares it with the original before it counts."
        )
        SpacerH(12)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Original", formatBytes(stats?.rawBytes ?: 0L), null, Modifier.weight(1f))
            StatTile("Archive", formatBytes(stats?.storedBytes ?: 0L), null, Modifier.weight(1f))
            StatTile("Ratio", formatRatio(stats?.compressionRatio ?: 0.0), null, Modifier.weight(1f))
        }
        SpacerH(14)
        GradientProgress(fraction = if (state.archived) 1.0 else state.progressPercent / 100.0)
        SpacerH(8)
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoText(if (state.archived) "100%" else "${state.progressPercent}%", size = 11)
            Spacer(Modifier.width(8.dp))
            Muted(
                when {
                    state.backfillRunning -> "re-encoding"
                    state.archived -> "every block archived"
                    else -> "pruned, nothing archived"
                },
                size = 11
            )
        }
        SpacerH(12)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(
                if (state.backfillRunning) "ENCODING..." else "BUILD ARCHIVE",
                onClick = onBuild,
                modifier = Modifier.weight(1f),
                filled = true,
                enabled = !state.busy && !state.archived
            )
            ActionButton(
                "PRUNE",
                onClick = onPrune,
                modifier = Modifier.weight(1f),
                enabled = !state.busy && state.archived
            )
        }
        SpacerH(10)
        ActionButton(
            "VERIFY ARCHIVE",
            onClick = onVerify,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && stored
        )
        VerificationNote(state)
        state.lastError?.let { error ->
            SpacerH(10)
            NoteBanner(error, PocketColors.Error)
        }
        SpacerH(10)
        InfoRow("Phase", phaseLabel(state.phase), mono = false)
        InfoRow("Frames", "${state.completedFrames} of ${state.plannedFrames}")
        InfoRow("Failed attempts", formatCount(state.failureCount.toLong()))
        InfoRow("Payload", formatBytes(stats?.payloadBytes ?: 0L))
        InfoRow("Frame index", formatBytes(stats?.indexBytes ?: 0L))
        InfoRow("Service flag in this mode", state.serviceFlag)
        SpacerH(6)
        Muted(
            "The sample is not offered to anyone. The node on the NODE tab advertises what it really keeps.",
            color = PocketColors.Faint
        )
    }
}

@Composable
private fun VerificationNote(state: LiteUiState) {
    val run = state.verification ?: return
    SpacerH(10)
    val failed = run.failedHeight
    if (failed == null && run.matched == run.checked) {
        NoteBanner(
            "${run.matched} of ${run.checked} blocks rebuilt to their original SHA-256.",
            PocketColors.Running
        )
    } else {
        NoteBanner(
            "${run.matched} of ${run.checked} blocks matched" + (failed?.let { ", slot $it did not." } ?: "."),
            PocketColors.Error
        )
    }
}

/** EXPLORE: the blocks the archive is built from, and what a frame keeps of one. */
@Composable
fun SampleBlocksCard(state: LiteUiState, onVerify: () -> Unit) {
    CardBox {
        CardHeader("Archived blocks", tag = "SAMPLE")
        SpacerH(6)
        if (state.blocks.isEmpty()) EmptyNote("Loading the sample...")
        state.blocks.forEach { block ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDot(if (block.verified) PocketColors.Running else PocketColors.Faint, 6)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = block.label,
                        color = PocketColors.Text,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    SpacerH(1)
                    Text(
                        text = "slot ${block.height} \u00b7 ${formatBytes(block.rawBytes.toLong())} \u00b7 " +
                            shortHash(block.sha256Hex),
                        color = PocketColors.Muted,
                        fontSize = 9.sp,
                        fontFamily = Mono,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = if (block.verified) "ARCHIVED" else "NOT STORED",
                    color = if (block.verified) PocketColors.Running else PocketColors.Faint,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }
            Divider()
        }
        SpacerH(12)
        ActionButton(
            "VERIFY STORED BLOCKS",
            onClick = onVerify,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && state.blocks.any { it.verified }
        )
        VerificationNote(state)
        SpacerH(12)
        SectionLabel("What a frame keeps")
        SpacerH(4)
        InfoRow("Block header", "80 bytes, verbatim", mono = false)
        InfoRow("Outpoint", "height, tx index, vout", mono = false)
        InfoRow("Script or witness", "dictionary id", mono = false)
        InfoRow("DER signature", "r, s, sighash, or raw", mono = false)
        SpacerH(6)
        Muted(
            "Slots are places in the archive, not chain heights. A parent transaction outside the archive " +
                "is kept by its full txid, so a block always rebuilds to the same bytes.",
            color = PocketColors.Faint
        )
    }
}

/** SETTINGS: the storage mode of the archive, and the format it is written in. */
@Composable
fun ArchiveSettingsCard(state: LiteUiState, onBuild: () -> Unit, onPrune: () -> Unit) {
    CardBox {
        CardHeader("Archive storage", tag = "4 SAMPLE BLOCKS")
        SpacerH(10)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(
                text = "Pruned",
                selected = !state.archived,
                onClick = { if (state.archived && !state.busy) onPrune() },
                modifier = Modifier.weight(1f)
            )
            Chip(
                text = "Re-encoded archive",
                selected = state.archived,
                onClick = { if (!state.archived && !state.busy) onBuild() },
                modifier = Modifier.weight(1f)
            )
        }
        SpacerH(10)
        Muted(
            if (state.archived) {
                "Every sample block is kept, re-encoded. Pruned deletes the archive again."
            } else {
                "No block is kept. Re-encoded archive builds the archive from the sample blocks."
            }
        )
        SpacerH(10)
        InfoRow("Archive on disk", formatBytes(state.stats?.storedBytes ?: 0L))
        InfoRow("Blocks per frame", "16")
        InfoRow("Frame index entry", "8 + 4 + 16 x 4 = 76 bytes")
        InfoRow("Frame codec", "DEFLATE (zstd reserved)", mono = false)
        InfoRow("Chainstate key", "26-bit bucket + 38-bit prefix", mono = false)
        InfoRow("Chainstate script", "4-byte id, de-duplicated", mono = false)
        InfoRow("Undo data", "not stored", mono = false)
        SpacerH(12)
        val context = LocalContext.current
        ActionButton(
            "ARCHIVE LOCATION",
            onClick = { context.startActivity(Intent(context, ArchivePlaceActivity::class.java)) },
            modifier = Modifier.fillMaxWidth(),
            filled = true
        )
        SpacerH(8)
        Muted("Google Drive, a folder, a USB disk or this phone, and how much of the history stays here.")
    }
}

private fun phaseLabel(phase: TransitionPhase): String = when (phase) {
    TransitionPhase.IDLE -> "idle"
    TransitionPhase.BACKFILLING -> "backfilling"
    TransitionPhase.SWEEPING -> "sweeping old frames"
}
