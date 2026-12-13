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
import com.corejbh.pocketcorelite.core.StorageMode
import com.corejbh.pocketcorelite.core.TransitionPhase
import com.corejbh.pocketcorelite.core.formatBytes
import com.corejbh.pocketcorelite.core.formatCount
import com.corejbh.pocketcorelite.core.formatRatio

@Composable
fun NodeScreen(
    state: LiteUiState,
    onBuild: () -> Unit,
    onPrune: () -> Unit
) {
    val stats = state.stats
    val archived = state.mode == StorageMode.REENCODED_ARCHIVE
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        SpacerH(10)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "PocketCore Lite",
                    color = Lite.Text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                SpacerH(3)
                Muted("Storage engine prototype", size = 11)
            }
            StatusPill(
                text = if (archived) "ARCHIVE" else "PRUNED",
                color = if (archived) Lite.Running else Lite.Accent,
                breathing = state.backfillRunning
            )
        }
        SpacerH(16)

        HeroSurface {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Archive footprint", Modifier.weight(1f))
                Text(
                    text = formatCount(stats?.blockCount ?: 0) + " blocks",
                    color = Lite.Muted,
                    fontSize = 9.sp,
                    fontFamily = Lite.Mono
                )
            }
            SpacerH(12)
            Text(
                text = stats?.takeIf { it.blockCount > 0 }?.let { formatBytes(it.storedBytes) } ?: "\u2014",
                color = Lite.Text,
                fontSize = 34.sp,
                fontFamily = Lite.Mono,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp,
                maxLines = 1
            )
            SpacerH(3)
            Muted(
                if (stats != null && stats.blockCount > 0) {
                    "of ${formatBytes(stats.rawBytes)} of original blocks, ${stats.frameCount} frame(s)"
                } else {
                    "nothing archived yet"
                },
                size = 11
            )
            SpacerH(14)
            GradientProgress(
                fraction = if (archived) 1.0 else (state.progressPercent / 100.0),
                active = state.backfillRunning || archived
            )
            SpacerH(8)
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoText(
                    if (state.backfillRunning) "${state.progressPercent}%" else if (archived) "100%" else "0%",
                    size = 11
                )
                Spacer(Modifier.width(8.dp))
                Muted(
                    when {
                        state.backfillRunning -> "re-encoding pruned blocks"
                        archived -> "fully archived, every block verified"
                        else -> "pruned: no old blocks kept"
                    },
                    size = 11
                )
                Spacer(Modifier.weight(1f))
                MonoText(
                    text = formatRatio(stats?.compressionRatio ?: 0.0),
                    size = 11,
                    color = Lite.Muted
                )
            }
            SpacerH(16)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TelemetryItem(
                    text = "MODE " + if (archived) "ARCHIVE" else "PRUNED",
                    dot = Lite.Accent,
                    breathing = state.backfillRunning,
                    modifier = Modifier.weight(1f)
                )
                TelemetryItem(
                    text = "FRAMES ${stats?.frameCount ?: 0}",
                    dot = if ((stats?.frameCount ?: 0) > 0) Lite.Running else Lite.Faint,
                    modifier = Modifier.weight(1f)
                )
                TelemetryItem(
                    text = "16-BLK ${formatRatio(stats?.compressionRatio ?: 0.0)}",
                    dot = Lite.AccentDeep,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        SpacerH(12)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(
                text = if (state.backfillRunning) "ENCODING" else "BUILD ARCHIVE",
                onClick = onBuild,
                enabled = !state.busy && !archived,
                primary = !archived,
                modifier = Modifier.weight(1f)
            )
            ActionButton(
                text = "PRUNE",
                onClick = onPrune,
                enabled = !state.busy && archived,
                modifier = Modifier.weight(1f)
            )
        }
        SpacerH(16)

        StorageModeCard(state)
        SpacerH(12)
        FrameFormatCard(state)
        SpacerH(12)
        CardBox {
            SectionLabel("About this build")
            SpacerH(6)
            Muted(
                "No node runs in this prototype. The archive is built from four real " +
                    "blocks shipped with the app (sample positions 0-3), so the sizes, the " +
                    "frame and the compression ratio on these screens are measured, not invented.",
                size = 11
            )
        }
        SpacerH(20)
    }
}

@Composable
private fun StorageModeCard(state: LiteUiState) {
    val archived = state.mode == StorageMode.REENCODED_ARCHIVE
    CardBox {
        SectionLabel("Storage mode")
        SpacerH(8)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Pruned", selected = !archived, onClick = {}, enabled = false)
            Chip("Re-encoded archive", selected = archived, onClick = {}, enabled = false)
        }
        SpacerH(10)
        Muted(
            if (archived) {
                "Every block is kept, re-encoded into 16-block frames. Peers can fetch any " +
                    "height; the node advertises NODE_NETWORK."
            } else {
                "Only the compact chainstate and the recent window are kept. Validation is " +
                    "unchanged; the node advertises NODE_NETWORK_LIMITED."
            },
            size = 11
        )
        SpacerH(8)
        Divider()
        SpacerH(8)
        InfoRow("Phase", phaseLabel(state.phase))
        InfoRow("Frames", "${state.completedFrames} of ${state.plannedFrames}")
        InfoRow("Service flag", state.serviceFlag, mono = true)
        if (state.failureCount > 0) {
            InfoRow("Failed frames", state.failureCount.toString(), valueColor = Lite.Warning)
        }
        state.lastError?.let { InfoRow("Last error", it, valueColor = Lite.Error) }
        SpacerH(6)
        Muted(
            "Pruned to archive fetches only the pruned blocks and re-encodes them while the " +
                "node keeps serving; archive to pruned deletes whole past frames at once.",
            size = 10
        )
    }
}

@Composable
private fun FrameFormatCard(state: LiteUiState) {
    val stats = state.stats
    CardBox {
        SectionLabel("16-block frame")
        SpacerH(8)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                label = "Payload",
                value = formatBytes(stats?.payloadBytes ?: 0),
                sub = "re-encoded",
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = "Index",
                value = formatBytes(stats?.indexBytes ?: 0),
                sub = "76 B per frame",
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = "Ratio",
                value = formatRatio(stats?.compressionRatio ?: 0.0),
                sub = "raw / stored",
                modifier = Modifier.weight(1f)
            )
        }
        SpacerH(10)
        Divider()
        SpacerH(8)
        InfoRow("Frame offset", "8 bytes")
        InfoRow("Frame size", "4 bytes")
        InfoRow("Block offsets", "4 bytes x 16")
        InfoRow("Codec", "DEFLATE prototype")
        InfoRow("Undo files", "none")
    }
}

private fun phaseLabel(phase: TransitionPhase): String = when (phase) {
    TransitionPhase.IDLE -> "idle"
    TransitionPhase.BACKFILLING -> "backfilling"
    TransitionPhase.SWEEPING -> "sweeping old frames"
}
