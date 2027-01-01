package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.node.EsploraState
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.node.ServerPhase

/**
 * The local Esplora server, as one card in SETTINGS.
 *
 * It sits under the Electrum card because it is the same wallet session served a
 * different way: an HTTP API for wallets that speak Esplora (`ldk-node`, and the
 * mobile wallets built on it) instead of Electrum's line protocol over TCP. What
 * a user needs is the switch, the URL to paste, the state, and the one sentence
 * about what a pruned node cannot answer - nothing else, so SETTINGS does not
 * grow another screen.
 */
@Composable
fun EsploraCard(state: NodeUiState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val esplora by LiteNode.esplora.collectAsStateWithLifecycle()

    CardBox(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Esplora server", Modifier.weight(1f))
            val tone = when (esplora.phase) {
                ServerPhase.RUNNING -> PocketColors.Running
                ServerPhase.ERROR -> PocketColors.Error
                ServerPhase.SCANNING, ServerPhase.WAITING_NODE -> PocketColors.Accent
                ServerPhase.OFF -> PocketColors.Faint
            }
            BreathingDot(
                color = tone,
                size = 6,
                active = esplora.phase == ServerPhase.RUNNING || esplora.phase == ServerPhase.SCANNING
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = when (esplora.phase) {
                    ServerPhase.RUNNING -> "LISTENING"
                    ServerPhase.SCANNING -> "SCANNING"
                    ServerPhase.WAITING_NODE -> "WAITING"
                    ServerPhase.ERROR -> "ERROR"
                    ServerPhase.OFF -> "OFF"
                },
                color = tone,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(6)

        ToggleRow(
            title = "Serve this node over HTTP",
            description = "Wallets that speak Esplora - ldk-node and the lightning wallets built on it - " +
                "read blocks, transactions and UTXOs from this phone at 127.0.0.1. No key leaves the phone.",
            checked = esplora.enabled,
            enabled = state.included,
            onCheckedChange = { LiteNode.actions?.setEsploraEnabled(it) }
        )

        if (!esplora.enabled) {
            SpacerH(4)
            Muted(
                if (state.included) {
                    "Off. Turning this on opens one loopback port while the node runs and closes it when the node stops."
                } else {
                    "Off. It needs a node to answer from, and this build has none yet. No port is open."
                },
                color = PocketColors.Faint
            )
            return@CardBox
        }

        SpacerH(12)

        when (esplora.phase) {
            ServerPhase.WAITING_NODE -> StatusLine(
                esplora.detail ?: "Waiting for the node",
                PocketColors.Warning
            )
            ServerPhase.SCANNING -> {
                Text(
                    text = esplora.detail ?: "Building the wallet index",
                    color = PocketColors.Muted,
                    fontSize = 10.sp
                )
                SpacerH(4)
                Muted(
                    "The server is listening: chain endpoints answer now, and wallet queries answer " +
                        "once the UTXO scan finishes.",
                    color = PocketColors.Faint
                )
            }
            ServerPhase.ERROR -> NoteBanner(esplora.error ?: "The Esplora server stopped.", PocketColors.Error)
            ServerPhase.RUNNING, ServerPhase.OFF -> Unit
        }

        if (esplora.phase == ServerPhase.ERROR) {
            SpacerH(8)
            Text(
                text = "TRY AGAIN",
                color = PocketColors.Accent,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
                modifier = Modifier
                    .clickable { LiteNode.actions?.retryEsplora() }
                    .padding(6.dp)
            )
        }

        if (esplora.listening) {
            SpacerH(10)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PocketColors.CardElevated)
                    .padding(12.dp)
                    .clickable { copyToClipboard(context, "Esplora endpoint", esplora.url) }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "ESPLORA ENDPOINT",
                            color = PocketColors.Muted,
                            fontSize = 8.sp,
                            letterSpacing = 1.sp
                        )
                        SpacerH(4)
                        Text(
                            text = esplora.url,
                            color = PocketColors.Text,
                            fontSize = 16.sp,
                            fontFamily = Mono
                        )
                    }
                    Text(
                        text = "COPY",
                        color = PocketColors.Accent,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    )
                }
            }
            SpacerH(10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(
                    label = "REQUESTS",
                    value = formatCount(esplora.requests),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "CLIENTS",
                    value = formatCount(esplora.clients.toLong()),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "TIP",
                    value = formatCount(esplora.tipHeight),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
            }
            SpacerH(10)
            Muted(
                "Paste the endpoint into the Esplora server field of your wallet: " +
                    "/blocks/tip/height, /block/{hash}, /tx/{txid}, /scripthash/{hash}/utxo " +
                    "and /fee-estimates are served, plus a plain-text list at /.",
                color = PocketColors.Faint
            )
        }

        SpacerH(10)
        NoteBanner(EsploraState.PRUNED_NOTE, PocketColors.Warning)
    }
}

@Composable
private fun StatusLine(text: String, tone: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(tone)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = text,
                color = PocketColors.OnTone,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
