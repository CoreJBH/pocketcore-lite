package com.corejbh.pocketcorelite.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.node.BitcoinNetwork
import com.corejbh.pocketcorelite.node.ChainStateInfo
import com.corejbh.pocketcorelite.node.Checkpoints
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState

@Composable
fun SyncScreen(
    state: NodeUiState,
    onPickSnapshot: (Uri, String?) -> Unit,
    onLoadSnapshot: () -> Unit,
    onClearSnapshot: () -> Unit,
    onExportSnapshot: (Uri, String?) -> Unit,
    onClearExport: () -> Unit,
    archive: LiteUiState,
    onBuildArchive: () -> Unit,
    onPruneArchive: () -> Unit,
    onVerifyArchive: () -> Unit
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri)
            onPickSnapshot(uri, name)
        }
    }
    // A snapshot written by this node: the name suggests what the file is, and
    // the user can still rename it in the system picker.
    val exportName = remember(state.config.network, state.blocks) {
        val day = java.time.LocalDate.now()
            .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        "pocketcore-${state.config.network.chainArg}-${state.blocks}-$day.dat"
    }
    val creator = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) onExportSnapshot(uri, queryDisplayName(context, uri) ?: exportName)
    }
    // The newest official checkpoint of each network, for the LOAD note: those are
    // the heights a file from another phone has to be at.
    val checkpoints = remember {
        BitcoinNetwork.entries.joinToString(", ") { network ->
            "${network.label.lowercase()} ${formatCount(Checkpoints.latest(network))}"
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        ScreenHeader(
            title = "Sync",
            subtitle = "Initial block download and AssumeUTXO snapshots"
        )
        SpacerH(12)

        // The tab's one hero: the chain states and the bar that fills as they
        // are verified. It carries no sweep, as in PocketCore.
        HeroSurface(sweep = false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Chain states", Modifier.weight(1f))
                Text(
                    text = when (state.chainStates.size) {
                        0 -> "NO STATE"
                        1 -> "1 STATE"
                        else -> "${state.chainStates.size} STATES"
                    },
                    color = PocketColors.Faint,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }
            SpacerH(12)
            if (state.chainStates.isEmpty()) {
                EmptyNote(
                    if (state.included) {
                        "No chain state reported. Start the node to see sync progress."
                    } else {
                        "No chain state reported. This build has no node yet, so there is no sync progress."
                    }
                )
            } else {
                state.chainStates.forEachIndexed { index, chainState ->
                    if (index > 0) SpacerH(16)
                    val baseHeight = if (chainState.snapshot) {
                        state.chainStates.firstOrNull { !it.snapshot }?.blocks
                    } else {
                        null
                    }
                    ChainStateRow(chainState, baseHeight)
                }
            }
            SpacerH(16)
            GradientProgress(
                fraction = state.progress,
                active = state.blockchain?.initialBlockDownload == true || state.status == NodeStatus.RUNNING
            )
            SpacerH(8)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatPercent(state.progress),
                    color = PocketColors.Text,
                    fontSize = 11.sp,
                    fontFamily = Mono
                )
                Text(
                    text = "  \u00b7  ${formatCount(state.blocks)} / ${formatCount(state.headers)} blocks",
                    color = PocketColors.Muted,
                    fontSize = 11.sp,
                    fontFamily = Mono
                )
            }
        }

        SpacerH(12)
        CardBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("AssumeUTXO snapshot", Modifier.weight(1f))
                Text(
                    text = if (!state.included) NEEDS_NODE else if (state.snapshot.path != null) "READY" else "NO FILE",
                    color = if (state.snapshot.path != null) PocketColors.Running else PocketColors.Faint,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }
            SpacerH(10)
            Muted(
                "Reach a recent height in minutes instead of downloading every block from genesis. " +
                    "Full validation still runs in the background.",
                size = 9
            )
            SpacerH(12)

            val snapshot = state.snapshot
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(InsetShape)
                    .background(PocketColors.CardElevated)
                    .border(1.dp, PocketColors.Hairline, InsetShape)
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(PocketColors.Accent.copy(alpha = 0.12f))
                        .border(1.dp, PocketColors.Accent.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "DAT",
                        color = PocketColors.Accent,
                        fontSize = 7.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = snapshot.label ?: "No snapshot selected",
                        color = if (snapshot.path != null) PocketColors.Text else PocketColors.Muted,
                        fontSize = 11.sp,
                        fontFamily = if (snapshot.path != null) Mono else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (snapshot.path != null) {
                            formatBytes(snapshot.sizeBytes) + "  \u00b7  dumptxoutset file"
                        } else {
                            "Pick a .dat file dumped with dumptxoutset"
                        },
                        color = PocketColors.Faint,
                        fontSize = 9.sp
                    )
                }
                if (snapshot.path != null) {
                    // The removal lives on the file it removes, not on a full
                    // width button below it.
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .border(1.dp, PocketColors.Hairline, RoundedCornerShape(9.dp))
                            .clickable(enabled = !snapshot.busy, onClick = onClearSnapshot),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "\u2715",
                            color = if (snapshot.busy) PocketColors.Faint else PocketColors.Error,
                            fontSize = 11.sp,
                            fontFamily = Mono
                        )
                    }
                }
            }

            SpacerH(12)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(
                    "CHOOSE .DAT",
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                    enabled = state.included && !snapshot.busy
                )
                ActionButton(
                    "LOAD SNAPSHOT",
                    onClick = onLoadSnapshot,
                    modifier = Modifier.weight(1f),
                    filled = true,
                    enabled = snapshot.path != null && !snapshot.busy && state.status == NodeStatus.RUNNING
                )
            }

            if (snapshot.busy) {
                SpacerH(12)
                Muted("Working on the snapshot file...", color = PocketColors.Accent, size = 11)
            }
            snapshot.result?.let { result ->
                SpacerH(12)
                NoteBanner(result, PocketColors.Running)
            }
            snapshot.error?.let { error ->
                SpacerH(12)
                NoteBanner(error, PocketColors.Error)
            }

            SpacerH(14)
            Muted(
                "The file must come from the same network. A file made by another phone has to be " +
                    "one of Core's official checkpoints ($checkpoints), because loadtxoutset compares " +
                    "it with the checkpoints built into the daemon.",
                color = PocketColors.Faint,
                size = 9
            )
            SpacerH(4)
            Muted(
                "On mainnet a snapshot can only be loaded while the node is below the snapshot height.",
                color = PocketColors.Faint,
                size = 9
            )
        }

        SpacerH(12)
        CardBox {
            ExportSnapshotSection(
                state = state,
                onExport = { creator.launch(exportName) },
                onClearExport = onClearExport
            )
        }

        SpacerH(12)
        CardBox {
            CardHeader("Storage", needsNode = !state.included)
            SpacerH(8)
            InfoRow(
                "Prune target",
                if (state.included) "${formatCount(state.config.pruneMb.toLong())} MB" else "-",
                mono = true
            )
            InfoRow(
                "Chain data on disk",
                state.blockchain?.let { formatBytes(it.sizeOnDisk) } ?: "-"
            )
            InfoRow(
                "Prune height",
                state.blockchain?.let { if (it.pruned) formatCount(it.pruneHeight) else "not pruned" } ?: "-"
            )
            SpacerH(8)
            Muted(
                if (state.included) {
                    "Pruning keeps the last ~${formatCount(state.config.pruneMb.toLong())} MB of blocks and validates everything else on the fly."
                } else {
                    "No chain is stored on this phone. The sample archive below is the only block data in the app."
                }
            )
        }

        SpacerH(12)
        ArchiveCard(archive, onBuildArchive, onPruneArchive, onVerifyArchive)

        SpacerH(24)
    }
}

/**
 * `dumptxoutset` for this node: writes the current UTXO set and hands it to the
 * file the user picked.
 *
 * Disabled unless the node is running and no snapshot is being imported or
 * exported, because Core is busy with the dump while it runs.
 */
@Composable
private fun ExportSnapshotSection(
    state: NodeUiState,
    onExport: () -> Unit,
    onClearExport: () -> Unit
) {
    val export = state.snapshotExport
    val checkpoint = Checkpoints.latest(state.config.network)
    CardHeader("Export this node's snapshot", needsNode = !state.included)
    SpacerH(8)
    Muted(
        "Bitcoin Core writes a UTXO set to a .dat file (dumptxoutset), and the other phone starts " +
            "from LOAD SNAPSHOT instead of downloading every block from genesis. The dump is taken at " +
            "the newest official checkpoint of ${state.config.network.label} " +
            "(block ${formatCount(checkpoint)}), because loadtxoutset accepts only the " +
            "checkpoints compiled into Core: a file dumped at the tip loads on this phone alone. " +
            "The file is written inside the app first and copied to the one you pick; it never " +
            "leaves the phone except through that file."
    )
    SpacerH(10)
    ActionButton(
        if (export.busy) "EXPORTING..." else "EXPORT SNAPSHOT",
        onClick = onExport,
        modifier = Modifier.fillMaxWidth(),
        filled = true,
        enabled = state.status == NodeStatus.RUNNING && !state.snapshot.busy && !export.busy
    )

    if (export.busy) {
        SpacerH(10)
        Muted(export.stage ?: "Working...", color = PocketColors.Accent, size = 11)
        SpacerH(4)
        Muted(
            "The dump runs inside the node and takes minutes on a phone. The node stays online " +
                "and keeps validating while it works.",
            color = PocketColors.Faint
        )
    }

    export.dump?.let { dump ->
        SpacerH(12)
        InfoRow("Exported file", export.fileName ?: "-", mono = false, truncate = true)
        InfoRow("File size", export.bytesWritten?.let { formatBytes(it) } ?: "-")
        InfoRow("Base height", formatCount(dump.baseHeight), mono = true)
        InfoRow("Coins written", formatCount(dump.coinsWritten), mono = true)
        InfoRow("Transactions to base", formatCount(dump.chainTx), mono = true)
        InfoRow("UTXO set hash", shortHash(dump.txoutsetHash), mono = true, truncate = true)
        SpacerH(8)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(PocketColors.CardElevated)
                .padding(10.dp)
        ) {
            Text(text = "Snapshot at block ${formatCount(dump.baseHeight)}: ${formatCount(dump.coinsWritten)} coins, " +
                    "UTXO set hash ${shortHash(dump.txoutsetHash)}.", color = PocketColors.Running, fontSize = 11.sp)
        }
        if (dump.baseHash.isNotEmpty()) {
            SpacerH(6)
            Muted("Base block ${shortHash(dump.baseHash)}", color = PocketColors.Faint)
        }
        export.checkpointHeight?.let { verifiedAgainst ->
            SpacerH(8)
            if (export.checkpointVerified == true) {
                NoteBanner(
                    "Official checkpoint ${formatCount(verifiedAgainst)}: the UTXO set hash " +
                        "matches the value Core carries, so another phone with PocketCore can LOAD this file.",
                    PocketColors.Running
                )
            } else {
                NoteBanner(
                    "The dump does not match the official checkpoint ${formatCount(verifiedAgainst)}. " +
                        "Another phone's LOAD SNAPSHOT will reject it; this file only loads on this phone.",
                    PocketColors.Warning
                )
            }
        }
        SpacerH(8)
        ActionButton("CLEAR EXPORT", onClick = onClearExport, modifier = Modifier.fillMaxWidth())
    }

    export.error?.let { error ->
        SpacerH(12)
        NoteBanner(error, PocketColors.Error)
    }
}

@Composable
private fun ChainStateRow(chainState: ChainStateInfo, baseHeight: Long?) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BreathingDot(
                color = if (chainState.snapshot) PocketColors.Accent else PocketColors.Running,
                size = 6,
                active = !chainState.validated
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = chainState.name,
                color = PocketColors.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatPercent(chainState.verificationProgress),
                color = PocketColors.Muted,
                fontSize = 11.sp,
                fontFamily = Mono
            )
        }
        SpacerH(8)
        // A validated state keeps the lit bar: 100% of a grey bar reads as a
        // dead one. At 0% the fraction draws nothing, so a state that has not
        // started yet shows no filled bar either way.
        GradientProgress(
            fraction = chainState.verificationProgress,
            active = true,
            height = 5.dp
        )
        SpacerH(6)
        Text(
            text = buildString {
                append("${formatCount(chainState.blocks)} blocks")
                if (baseHeight != null) append(" \u00b7 base at ${formatCount(baseHeight)}")
                if (chainState.baseHash.isNotEmpty()) append(" \u00b7 ${shortHash(chainState.baseHash)}")
            },
            color = PocketColors.Faint,
            fontSize = 10.sp,
            fontFamily = Mono
        )
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()
}
