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
import com.corejbh.pocketcorelite.core.formatBytes
import com.corejbh.pocketcorelite.core.formatCount
import com.corejbh.pocketcorelite.core.formatPercent

@Composable
fun SyncScreen(
    state: LiteUiState,
    onBuild: () -> Unit,
    onVerify: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        SpacerH(10)
        Text(
            text = "SYNC",
            color = Lite.Text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp
        )
        SpacerH(3)
        Muted("Backfill and frame integrity", size = 11)
        SpacerH(16)

        CardBox {
            SectionLabel("Backfill")
            SpacerH(10)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${state.progressPercent}%",
                    color = Lite.Text,
                    fontSize = 26.sp,
                    fontFamily = Lite.Mono,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(10.dp))
                Muted(
                    if (state.mode == StorageMode.REENCODED_ARCHIVE) {
                        "archive complete"
                    } else {
                        "re-encode the pruned past"
                    },
                    size = 11
                )
                Spacer(Modifier.weight(1f))
                MonoText("${state.completedFrames}/${state.plannedFrames}", size = 11, color = Lite.Muted)
            }
            SpacerH(10)
            GradientProgress(
                fraction = if (state.mode == StorageMode.REENCODED_ARCHIVE) 1.0 else state.progressPercent / 100.0,
                active = state.phase == com.corejbh.pocketcorelite.core.TransitionPhase.BACKFILLING
            )
            SpacerH(12)
            InfoRow("Planned frames", formatCount(state.plannedFrames.toLong()))
            InfoRow("Completed frames", formatCount(state.completedFrames.toLong()))
            InfoRow("Failed attempts", formatCount(state.failureCount.toLong()))
            InfoRow("Service flag", state.serviceFlag, mono = true)
            state.lastError?.let { InfoRow("Last error", it, valueColor = Lite.Error) }
            SpacerH(8)
            Muted(
                "Each frame is fetched, re-encoded and hashed before it counts. A failed frame " +
                    "is queued again; the mode does not switch over a hole.",
                size = 10
            )
            SpacerH(12)
            ActionButton(
                text = if (state.mode == StorageMode.REENCODED_ARCHIVE) "ARCHIVE IS COMPLETE" else "START BACKFILL",
                onClick = onBuild,
                enabled = !state.busy && state.mode != StorageMode.REENCODED_ARCHIVE,
                primary = true
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Frame index")
            SpacerH(8)
            Muted(
                "One entry per frame: the compressed frame's offset and size, then the offset " +
                    "of each block inside the uncompressed payload. A block is reached by frame " +
                    "seek and a decode up to its slot, not by reading the chain.",
                size = 11
            )
            SpacerH(10)
            Divider()
            SpacerH(8)
            InfoRow("Blocks per frame", "16")
            InfoRow("Entry", "8 + 4 + 16 x 4 = 76 bytes")
            InfoRow("Index on disk", formatBytes(state.stats?.indexBytes ?: 0))
            InfoRow("Frames on disk", formatCount((state.stats?.frameCount ?: 0).toLong()))
            InfoRow("Blocks archived", formatCount(state.stats?.blockCount ?: 0))
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Integrity")
            SpacerH(8)
            val run = state.verification
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = "Checked",
                    value = run?.checked?.toString() ?: "\u2014",
                    sub = "blocks",
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "Matched",
                    value = run?.matched?.toString() ?: "\u2014",
                    sub = "SHA-256",
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "Failed",
                    value = run?.failedHeight?.let { "h$it" } ?: "0",
                    sub = "blocks",
                    modifier = Modifier.weight(1f)
                )
            }
            SpacerH(10)
            Muted(
                "The check rebuilds every stored block, hashes it and compares the result with " +
                    "the hash measured before it was encoded. A match also re-derives the merkle " +
                    "root from the rebuilt transactions.",
                size = 11
            )
            SpacerH(10)
            ActionButton(
                text = "VERIFY ARCHIVE",
                onClick = onVerify,
                enabled = (state.stats?.blockCount ?: 0) > 0,
                primary = false
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Room")
            SpacerH(8)
            val stats = state.stats
            InfoRow("Original blocks", formatBytes(stats?.rawBytes ?: 0))
            InfoRow("Re-encoded payload", formatBytes(stats?.payloadBytes ?: 0))
            InfoRow("Frames + index", formatBytes(stats?.storedBytes ?: 0))
            InfoRow(
                "Frame fill",
                formatPercent(
                    if ((state.plannedFrames) > 0) state.completedFrames.toDouble() / state.plannedFrames else 0.0
                )
            )
        }
        SpacerH(20)
    }
}
