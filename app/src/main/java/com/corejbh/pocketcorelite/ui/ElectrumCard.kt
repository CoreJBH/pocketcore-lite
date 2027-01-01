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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.node.ElectrumState
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.node.ServerPhase

/**
 * The local Electrum server, as one card in SETTINGS.
 *
 * It sits directly under the watch-only descriptor because it is the same idea
 * taken further: a public descriptor that can be looked at in this app can also
 * be *served* to a wallet app on the same phone. The card keeps the four things
 * a user needs in one place - the switch, the address a wallet connects to, what
 * the server is doing, and the wallets it answers for - and nothing else, so
 * SETTINGS does not grow a fifth screen for it.
 */
@Composable
fun ElectrumCard(state: NodeUiState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val electrum by LiteNode.electrum.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf("") }

    CardBox(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Electrum server", Modifier.weight(1f))
            val tone = when (electrum.phase) {
                ServerPhase.RUNNING -> PocketColors.Running
                ServerPhase.ERROR -> PocketColors.Error
                ServerPhase.SCANNING, ServerPhase.WAITING_NODE -> PocketColors.Accent
                ServerPhase.OFF -> PocketColors.Faint
            }
            BreathingDot(
                color = tone,
                size = 6,
                active = electrum.phase == ServerPhase.RUNNING || electrum.phase == ServerPhase.SCANNING
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = when (electrum.phase) {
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
            title = "Serve wallets on this phone",
            description = "BlueWallet, Sparrow and Nunchuk can connect to this node over 127.0.0.1. " +
                "No key leaves the phone: only public descriptors are served.",
            checked = electrum.enabled,
            enabled = state.included,
            onCheckedChange = { LiteNode.actions?.setElectrumEnabled(it) }
        )

        if (!electrum.enabled) {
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

        when (electrum.phase) {
            ServerPhase.WAITING_NODE -> {
                StatusLine(electrum.detail ?: "Waiting for the node", PocketColors.Warning)
            }
            ServerPhase.SCANNING -> {
                ProgressLine(electrum.progress)
                SpacerH(6)
                Text(
                    text = "${formatPercent(electrum.progress)} of the UTXO set. The first scan takes as long as a full walk of it.",
                    color = PocketColors.Muted,
                    fontSize = 10.sp
                )
            }
            ServerPhase.ERROR -> {
                NoteBanner(electrum.error ?: "The Electrum server stopped.", PocketColors.Error)
            }
            ServerPhase.RUNNING -> Unit
            ServerPhase.OFF -> Unit
        }

        if (electrum.listening) {
            SpacerH(10)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PocketColors.CardElevated)
                    .padding(12.dp)
                    .clickable { copyToClipboard(context, "Electrum address", electrum.address) }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(text = "LISTENING ON", color = PocketColors.Muted, fontSize = 8.sp, letterSpacing = 1.sp)
                        SpacerH(4)
                        Text(
                            text = electrum.address,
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
                    label = "SATOSHIS",
                    value = formatCount(electrum.satoshis),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "UTXOS",
                    value = formatCount(electrum.utxoCount.toLong()),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "CLIENTS",
                    value = formatCount(electrum.clients.toLong()),
                    sub = null,
                    modifier = Modifier.weight(1f)
                )
            }
            SpacerH(10)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Indexed at block ${formatCount(electrum.scanHeight)}, tip ${formatCount(electrum.tipHeight)}",
                    color = PocketColors.Muted,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    modifier = Modifier.weight(1f)
                )
                if (electrum.phase == ServerPhase.RUNNING && state.status == NodeStatus.RUNNING) {
                    Text(
                        text = "RESCAN",
                        color = PocketColors.Accent,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier
                            .clickable { LiteNode.actions?.rescanElectrum() }
                            .padding(6.dp)
                    )
                }
            }
        }

        SpacerH(10)
        NoteBanner(ElectrumState.PRUNED_NOTE, PocketColors.Warning)

        electrum.note?.let { note ->
            SpacerH(8)
            Muted(note, color = PocketColors.Faint)
        }

        SpacerH(18)
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Served wallets", Modifier.weight(1f))
            Text(
                text = "${electrum.wallets.size}",
                color = PocketColors.Muted,
                fontSize = 10.sp,
                fontFamily = Mono
            )
        }
        SpacerH(6)

        if (electrum.wallets.isEmpty()) {
            EmptyNote("No wallet yet. Paste an xpub, ypub, zpub or a descriptor below.")
        } else {
            electrum.wallets.forEach { wallet ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = wallet.shortForm,
                            color = PocketColors.Text,
                            fontSize = 10.sp,
                            fontFamily = Mono,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                wallet.error != null -> wallet.error
                                !wallet.ready -> "Waiting for the node to read this descriptor"
                                wallet.utxoCount == 0 -> "No coins in the current UTXO set"
                                else -> "${formatCount(wallet.utxoCount.toLong())} UTXO" +
                                    (if (wallet.utxoCount == 1) "" else "s")
                            },
                            color = if (wallet.error != null) PocketColors.Error else PocketColors.Faint,
                            fontSize = 9.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = formatBtc(wallet.satoshis, withUnit = false),
                        color = PocketColors.Text,
                        fontSize = 10.sp,
                        fontFamily = Mono
                    )
                    Text(
                        text = "REMOVE",
                        color = PocketColors.Error,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier
                            .clickable { LiteNode.actions?.removeElectrumWallet(wallet.id) }
                            .padding(8.dp)
                    )
                }
                Divider()
            }
        }

        SpacerH(10)
        MonoField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = "xpub / ypub / zpub / wpkh(xpub.../0/*) / tr(xpub.../0/*)",
            singleLine = false,
            minLines = 3,
            maxLines = 5,
            enabled = true
        )
        SpacerH(8)
        ActionButton(
            "ADD WALLET",
            onClick = {
                // The field is cleared only when the input was read: a paste the
                // parser refused stays where it is, with the reason in a toast.
                if (LiteNode.actions?.addElectrumWallet(draft) == true) draft = ""
            },
            enabled = draft.isNotBlank(),
            filled = true,
            modifier = Modifier.fillMaxWidth()
        )
        SpacerH(8)
        Muted(
            "Private keys are rejected before anything leaves the app. " +
                "Each wallet is watched on its receive and change branches, 1000 addresses each.",
            color = PocketColors.Faint
        )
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
            Text(text = text, color = PocketColors.OnTone, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
