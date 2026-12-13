package com.corejbh.pocketcorelite.ui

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
import com.corejbh.pocketcorelite.core.formatBytes

@Composable
fun ExploreScreen(
    state: LiteUiState,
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
            text = "EXPLORE",
            color = Lite.Text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp
        )
        SpacerH(3)
        Muted("What the archive holds", size = 11)
        SpacerH(16)

        CardBox {
            SectionLabel("Sample blocks")
            SpacerH(6)
            Muted(
                "Sample positions 0 to 3, filled with four real blocks shipped with the app. " +
                    "The heights are archive slots, not chain heights.",
                size = 10
            )
            SpacerH(8)
            Divider()
            if (state.blocks.isEmpty()) {
                EmptyNote("Loading the sample...")
            }
            state.blocks.forEach { block ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusDot(
                        color = if (block.verified) Lite.Running else Lite.Faint,
                        size = 6,
                        breathing = block.verified
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = block.label,
                            color = Lite.Text,
                            fontSize = 12.sp
                        )
                        SpacerH(2)
                        MonoText(
                            text = "slot ${block.height}  ·  ${formatBytes(block.rawBytes.toLong())}  ·  " +
                                shortHash(block.sha256Hex, 8, 6),
                            size = 9,
                            color = Lite.Faint
                        )
                    }
                    Text(
                        text = if (block.verified) "ARCHIVED" else "NOT STORED",
                        color = if (block.verified) Lite.Running else Lite.Faint,
                        fontSize = 8.sp,
                        letterSpacing = 1.sp
                    )
                }
                if (block != state.blocks.last()) Divider()
            }
            SpacerH(10)
            ActionButton(
                text = "VERIFY EVERY STORED BLOCK",
                onClick = onVerify,
                enabled = state.blocks.any { it.verified },
                primary = false
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("What a frame keeps")
            SpacerH(8)
            InfoRow("Block header", "80 bytes, verbatim")
            InfoRow("Outpoint", "height + tx index + vout")
            InfoRow("Script or witness", "dictionary id")
            InfoRow("DER signature", "r + s + sighash, or raw")
            SpacerH(8)
            Muted(
                "A parent transaction in the store is referenced, not repeated. A txid outside " +
                    "the store (the sample's block 170 spends block 9) is kept verbatim, so the " +
                    "block still rebuilds exactly.",
                size = 10
            )
        }
        SpacerH(20)
    }
}
