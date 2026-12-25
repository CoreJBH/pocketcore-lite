package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.core.StorageMode
import com.corejbh.pocketcorelite.core.formatBytes

@Composable
fun SettingsScreen(
    state: LiteUiState,
    onBuild: () -> Unit,
    onPrune: () -> Unit
) {
    val archived = state.mode == StorageMode.REENCODED_ARCHIVE
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        SpacerH(10)
        Text(
            text = "SETTINGS",
            color = Lite.Text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp
        )
        SpacerH(3)
        Muted("Storage and format", size = 11)
        SpacerH(16)

        CardBox {
            SectionLabel("Storage mode")
            SpacerH(8)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(
                    text = "Pruned",
                    selected = !archived,
                    onClick = onPrune,
                    enabled = archived && !state.busy
                )
                Chip(
                    text = "Re-encoded archive",
                    selected = archived,
                    onClick = onBuild,
                    enabled = !archived && !state.busy
                )
            }
            SpacerH(10)
            Muted(
                if (archived) {
                    "Keeping every block. Pruning deletes whole frames below the recent window."
                } else {
                    "Keeping the chainstate and the recent window. Building the archive " +
                        "re-encodes every block that was pruned."
                },
                size = 11
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Re-encoding")
            SpacerH(8)
            InfoRow("Blocks per frame", "16")
            InfoRow("Frame index entry", "76 bytes")
            InfoRow("Chainstate key", "26-bit bucket + 38-bit prefix")
            InfoRow("Chainstate script", "4-byte id, de-duplicated")
            InfoRow("Undo data", "not stored")
            SpacerH(8)
            Muted(
                "Unspent outputs are addressed by a 64-bit prefix, the output number, the height " +
                    "and a script id; the full txid is recovered from the block archive. A key " +
                    "shared by two transactions keeps both txids in an exception table.",
                size = 10
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("This build")
            SpacerH(8)
            InfoRow("Version", "0.1.2 prototype")
            InfoRow("Frame codec", "DEFLATE (zstd reserved)")
            InfoRow("Node", "not bundled")
            InfoRow("Archive on disk", formatBytes(state.stats?.storedBytes ?: 0))
            SpacerH(8)
            Muted(
                "PocketCore Lite is a prototype of the archive format. It ships no daemon, keeps " +
                    "no home page and makes no release here; its job is to prove the storage " +
                    "engine on real block bytes.",
                size = 10
            )
        }
        SpacerH(20)
    }
}
