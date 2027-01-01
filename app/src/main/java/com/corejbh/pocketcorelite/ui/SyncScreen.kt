package com.corejbh.pocketcorelite.ui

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.node.ChainStateInfo
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState

@Composable
fun SyncScreen(
    state: NodeUiState,
    archive: LiteUiState,
    onBuildArchive: () -> Unit,
    onPruneArchive: () -> Unit,
    onVerifyArchive: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        ScreenHeader(
            title = "Sync",
            subtitle = "Initial block download and the archive"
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
                    "No chain state reported. Start the node to see sync progress."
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
        ChainArchiveCard(state)

        SpacerH(12)
        CardBox {
            CardHeader("AssumeUTXO snapshot", later = true)
            SpacerH(10)
            Muted(
                "Reach a recent height in minutes instead of downloading every block from genesis. " +
                    "Full validation still runs in the background.",
                size = 9
            )
            SpacerH(12)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton("CHOOSE .DAT", onClick = {}, modifier = Modifier.weight(1f), enabled = false)
                ActionButton("LOAD SNAPSHOT", onClick = {}, modifier = Modifier.weight(1f), filled = true, enabled = false)
            }
            SpacerH(12)
            Muted(
                "Not in this app: a chain that starts from a snapshot has no older blocks to archive.",
                color = PocketColors.Faint,
                size = 9
            )
        }

        SpacerH(12)
        CardBox {
            CardHeader("Storage")
            SpacerH(8)
            InfoRow(
                "Prune target",
                if (state.config.archives) "by the archive" else "${formatCount(state.config.pruneMb.toLong())} MB",
                mono = false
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
                if (state.config.archives) {
                    "Every block is validated here. It leaves the phone only after the archive was read back " +
                        "from its place, and the newest week stays as it came."
                } else {
                    "Pruning keeps the last ~${formatCount(state.config.pruneMb.toLong())} MB of blocks and validates everything else on the fly."
                }
            )
        }

        SpacerH(12)
        ArchiveCard(archive, onBuildArchive, onPruneArchive, onVerifyArchive)

        SpacerH(24)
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
