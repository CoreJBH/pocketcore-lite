package com.corejbh.pocketcorelite.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * PocketCore's two wallet servers. They answer from the newest blocks and the coin
 * list, and this app does not have them yet, so the cards are drawn switched off.
 */
@Composable
fun ElectrumCard(modifier: Modifier = Modifier) {
    CardBox(modifier) {
        CardHeader("Electrum server", later = true)
        SpacerH(6)
        ToggleRow(
            title = "Serve wallets on this phone",
            description = "BlueWallet, Sparrow and Nunchuk can connect to this node over 127.0.0.1. " +
                "No key leaves the phone: only public descriptors are served.",
            checked = false,
            enabled = false,
            onCheckedChange = {}
        )
        SpacerH(4)
        Muted("Off. PocketCore has it, this app does not yet. No port is open.", color = PocketColors.Faint)
    }
}

@Composable
fun EsploraCard(modifier: Modifier = Modifier) {
    CardBox(modifier) {
        CardHeader("Esplora server", later = true)
        SpacerH(6)
        ToggleRow(
            title = "Serve this node over HTTP",
            description = "Wallets that speak Esplora - ldk-node and the lightning wallets built on it - " +
                "read blocks, transactions and UTXOs from this phone at 127.0.0.1. No key leaves the phone.",
            checked = false,
            enabled = false,
            onCheckedChange = {}
        )
        SpacerH(4)
        Muted("Off. PocketCore has it, this app does not yet. No port is open.", color = PocketColors.Faint)
    }
}
