package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.corejbh.pocketcorelite.BuildConfig
import com.corejbh.pocketcorelite.core.LiteSettingsState
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.node.AppTheme
import com.corejbh.pocketcorelite.node.BitcoinNetwork
import com.corejbh.pocketcorelite.node.DescriptorState
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.node.NodeSettingsState
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.node.SyncProfile
import com.corejbh.pocketcorelite.node.ThermalGuard
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    state: NodeUiState,
    settings: LiteSettingsState,
    archive: LiteUiState,
    onChange: ((NodeSettingsState) -> NodeSettingsState) -> Unit,
    onScreenPrivacyChange: (Boolean) -> Unit,
    onThemeChange: (AppTheme) -> Unit,
    onRebuildAsFull: () -> Unit,
    onWipeData: () -> Unit,
    onBuildArchive: () -> Unit,
    onPruneArchive: () -> Unit
) {
    val config = state.config
    // False in this build. What needs a node keeps its place and its wording and
    // is drawn inert; the theme, the screen privacy switch and the archive work.
    val included = state.included
    val context = LocalContext.current
    var confirmWipe by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var freeBytes by remember { mutableStateOf(-1L) }
    var confirmFull by remember { mutableStateOf(false) }
    var confirmTor by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scan by LiteNode.descriptor.collectAsStateWithLifecycle()

    LaunchedEffect(archive.stats) {
        freeBytes = withContext(Dispatchers.IO) { context.filesDir.usableSpace }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        ScreenHeader(title = "Settings", subtitle = "Node, wallets, storage and background policy")
        SpacerH(12)

        CardBox {
            SectionLabel("Appearance")
            SpacerH(10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppTheme.entries.forEach { theme ->
                    Chip(
                        text = theme.label,
                        selected = settings.theme == theme,
                        onClick = { onThemeChange(theme) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            SpacerH(10)
            Muted(
                "Dark is the black night room; Light is the green daylight room. " +
                    "Both draw the same screens, and the choice is kept across restarts."
            )
        }

        SpacerH(12)

        CardBox {
            CardHeader("Network", needsNode = !included)
            SpacerH(10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BitcoinNetwork.entries.forEach { network ->
                    Chip(
                        text = network.label,
                        selected = config.network == network,
                        onClick = { onChange { it.copy(network = network) } },
                        modifier = Modifier.weight(1f),
                        enabled = included
                    )
                }
            }
            SpacerH(10)
            Muted(
                "Mainnet is the real chain. Signet and Testnet4 are public test networks with their own data. " +
                    "Changing the network restarts the node; each chain keeps its own data directory."
            )
        }

        SpacerH(12)
        DescriptorCard(scan, state)

        SpacerH(18)
        SectionLabel("Local wallet servers (127.0.0.1)")
        SpacerH(6)
        Muted(
            "Two loopback servers a wallet on this phone can connect to. Both answer only " +
                "while the node runs, and neither leaves the phone.",
            color = PocketColors.Faint
        )
        SpacerH(10)
        ElectrumCard(state)

        SpacerH(12)
        EsploraCard(state)

        SpacerH(12)
        CardBox {
            CardHeader("Storage", needsNode = !included)
            SpacerH(10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 0 means no pruning at all: the full chain is kept.
                listOf(550, 2048, 5120, 0).forEach { value ->
                    Chip(
                        text = when {
                            value == 0 -> "Full"
                            value < 1024 -> "$value MB"
                            else -> "${value / 1024} GB"
                        },
                        selected = config.pruneMb == value,
                        onClick = {
                            // Once a block file has been deleted Core will not
                            // re-open the chain as unpruned, so Full on a chain
                            // that already outgrew its prune target needs the
                            // data rebuilt first.
                            val prunedAlready = config.pruneMb != 0 &&
                                (state.blockchain?.sizeOnDisk ?: 0L) >= config.pruneMb.toLong() * 1024L * 1024L
                            if (value == 0 && prunedAlready) confirmFull = true
                            else onChange { it.copy(pruneMb = value) }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = included
                    )
                }
            }
            SpacerH(10)
            if (config.pruneMb == 0) {
                Muted(
                    "Full keeps every block, so the whole chain has to fit on the phone: about " +
                        "890-900 GB on mainnet, and it has to stay free while the chain is verified."
                )
                if (config.network == BitcoinNetwork.MAINNET && freeBytes >= 0 && freeBytes < FULL_CHAIN_BYTES) {
                    SpacerH(8)
                    NoteBanner(
                        "This phone has ${formatBytes(freeBytes)} free and a full mainnet chain needs " +
                            "about 900 GB. Pick a pruned size unless that storage is really there.",
                        PocketColors.Warning
                    )
                }
            } else {
                Muted(
                    if (included) {
                        "The chain is pruned to this size. A pruned node still validates every block and serves wallets normally."
                    } else {
                        "No chain is stored yet, so there is nothing to prune to these sizes. The archive card at the end of this tab is live."
                    }
                )
            }
            SpacerH(10)
            InfoRow("Data directory", context.filesDir.absolutePath, mono = false, truncate = true)
            InfoRow(
                "Used by ${config.network.label} chain",
                state.blockchain?.let { formatBytes(it.sizeOnDisk) } ?: "no chain data"
            )
            InfoRow("bitcoin.conf", if (included) File(context.filesDir, "bitcoin.conf").absolutePath else "none", mono = false, truncate = true)
        }

        SpacerH(12)
        CardBox {
            CardHeader("Background policy", needsNode = !included)
            SpacerH(6)
            ToggleRow(
                title = "Wi-Fi only",
                description = "Pause the node on mobile data and resume it when Wi-Fi returns.",
                checked = config.wifiOnly,
                onCheckedChange = { value -> onChange { it.copy(wifiOnly = value) } },
                enabled = included
            )
            SpacerH(4)
            ToggleRow(
                title = "Charging only",
                description = "Run the node only while the phone is plugged in.",
                checked = config.chargingOnly,
                onCheckedChange = { value -> onChange { it.copy(chargingOnly = value) } },
                enabled = included
            )
            SpacerH(8)
            // Read only for the two switches above, so not read while they are inert.
            InfoRow("Connection", "-", mono = false)
            InfoRow("Power", "-", mono = false)
            SpacerH(6)
            Muted(
                "Pausing sends a graceful stop RPC so the chain state on disk stays consistent.",
                color = PocketColors.Faint
            )
        }

        SpacerH(12)
        CardBox {
            CardHeader("Sync profile", needsNode = !included)
            SpacerH(10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncProfile.entries.forEach { profile ->
                    Chip(
                        text = profile.label,
                        selected = config.syncProfile == profile,
                        onClick = { onChange { it.copy(syncProfile = profile) } },
                        modifier = Modifier.weight(1f),
                        enabled = included
                    )
                }
            }
            SpacerH(10)
            Muted(config.syncProfile.summary)
            SpacerH(6)
            Muted(config.syncProfile.toggles(), color = PocketColors.Faint)
            SpacerH(10)
            Muted(
                "These are bitcoind's own start options, written into bitcoin.conf. A running node " +
                    "restarts to pick them up; a stopped one uses them at its next start. The chain, " +
                    "the peer cache and your descriptor are not touched.",
                color = PocketColors.Faint
            )
        }

        SpacerH(12)
        CardBox {
            CardHeader("Thermal guard", needsNode = !included)
            SpacerH(6)
            ToggleRow(
                title = "Automatic thermal guard",
                description = "Watch the battery temperature and Android's thermal status while the node " +
                    "runs. From ${ThermalGuard.WARM_CELSIUS.toInt()} \u00b0C it syncs in bursts, and from " +
                    "${ThermalGuard.HOT_CELSIUS.toInt()} \u00b0C it pauses the network until the phone " +
                    "cools to ${ThermalGuard.COOL_CELSIUS.toInt()} \u00b0C. The node keeps running and " +
                    "verifying what it already has.",
                checked = included && config.thermalGuard,
                onCheckedChange = { value -> onChange { it.copy(thermalGuard = value) } },
                enabled = included
            )
            SpacerH(8)
            InfoRow("Battery", ThermalGuard.temperatureText(state.thermal), mono = false)
            InfoRow("Guard", ThermalGuard.phaseLabel(state.thermal), mono = false)
            SpacerH(6)
            Muted(
                "The guard only undoes its own pause. A node you stopped, or a network you switched " +
                    "off yourself, is never turned back on by it.",
                color = PocketColors.Faint
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Privacy")
            SpacerH(6)
            ToggleRow(
                title = "Hide screens from recent apps",
                description = "Mark every screen of this app as sensitive, so Android keeps it out of " +
                    "the recent-apps thumbnail and a screenshot or screen recording of it comes out " +
                    "blank. On by default; turn it off when you want to capture the app.",
                checked = settings.screenPrivacy,
                onCheckedChange = onScreenPrivacyChange
            )
            SpacerH(4)
            ToggleRow(
                title = "Route through Tor (Orbot)",
                description = "Send peer connections through Orbot's SOCKS5 proxy at 127.0.0.1:9050, " +
                    "so no peer learns this phone's address. PocketCore Archive checks that Orbot is listening " +
                    "before turning this on; the node restarts when it changes.",
                checked = config.torProxy,
                onCheckedChange = { wanted ->
                    if (!wanted) {
                        onChange { it.copy(torProxy = false) }
                    } else {
                        // Orbot is the only thing that can carry the traffic,
                        // so it is probed before the node is restarted with a
                        // proxy nothing is listening on.
                        scope.launch {
                            val reachable = LiteNode.actions?.torProxyReachable() == true
                            if (reachable) onChange { it.copy(torProxy = true) } else confirmTor = true
                        }
                    }
                },
                enabled = included
            )
            SpacerH(8)
            Muted(
                "The node's RPC stays on 127.0.0.1 and is never proxied. With Tor on, connecting and " +
                    "downloading blocks run through the proxy and are slower than a direct connection.",
                color = PocketColors.Faint
            )
            SpacerH(6)
            Muted(
                "Tor also turns incoming connections off (listen=0) and stops the node asking public " +
                    "DNS seeds for peers (dnsseed=0), so the phone's address never leaves in the clear. " +
                    "The node then reaches the peers it already knows through the proxy.",
                color = PocketColors.Faint
            )
            SpacerH(6)
            Muted(
                "Core can be narrowed further with onlynet=onion, which keeps Tor hidden-service peers " +
                    "only. PocketCore Archive does not set it: the clearnet-addressed peers the node reaches " +
                    "through the proxy still hide this phone, and onion-only would drop them.",
                color = PocketColors.Faint
            )
        }

        SpacerH(12)
        CardBox {
            CardHeader("Diagnostics", needsNode = !included)
            SpacerH(8)
            Muted(
                "bitcoind writes its detailed startup messages to debug.log. Open it when the node " +
                    "reports an error and you want the exact line Core wrote.",
                color = PocketColors.Muted
            )
            SpacerH(10)
            ActionButton(
                "VIEW DEBUG LOG",
                onClick = { showLog = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = included
            )
            SpacerH(8)
            InfoRow("Log file", if (included) File(context.filesDir, "debug.log").absolutePath else "none", mono = true, truncate = true)
        }

        SpacerH(12)
        CardBox {
            CardHeader("Danger zone", needsNode = !included)
            SpacerH(8)
            Muted("Deleting node data removes the chain, the peer cache and the log. Settings, RPC credentials and your descriptor are kept.")
            SpacerH(12)
            ActionButton(
                "DELETE NODE DATA",
                onClick = { confirmWipe = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = included && state.status != NodeStatus.STOPPING,
                tint = PocketColors.Error
            )
        }

        SpacerH(12)
        CardBox {
            SectionLabel("About")
            SpacerH(8)
            InfoRow("App", "PocketCore Archive ${BuildConfig.VERSION_NAME}", mono = false)
            InfoRow("Package", BuildConfig.APPLICATION_ID, mono = true, truncate = true)
            InfoRow("bitcoind", state.binaryVersion.ifBlank { "not included" }, mono = false)
            InfoRow("Binary", "none", mono = true)
            SpacerH(6)
            Muted(
                "A prototype of the storage engine. It has no node. It uses the network for one thing only, " +
                    "an archive in your Google Drive, after you have chosen that."
            )
            SpacerH(6)
            Muted("Keys stay in your own wallet. The figures on the archive cards are measured on this phone from real blocks.")
        }

        SpacerH(12)
        ArchiveSettingsCard(archive, onBuildArchive, onPruneArchive)

        SpacerH(24)
    }

    if (confirmFull) {
        AlertDialog(
            onDismissRequest = { confirmFull = false },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Keep every block?") },
            text = {
                Text(
                    "This chain was built with pruning, and Bitcoin Core will not re-open it as a " +
                        "full node. Choosing Full deletes the chain data of ${config.network.label} - " +
                        "the other networks' chains keep theirs - and downloads the whole chain " +
                        "again: about 890-900 GB and a long download."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmFull = false
                    onRebuildAsFull()
                }) {
                    Text("REBUILD AS FULL", color = PocketColors.Warning, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmFull = false }) {
                    Text("KEEP PRUNED", color = PocketColors.Muted)
                }
            }
        )
    }

    if (confirmTor) {
        AlertDialog(
            onDismissRequest = { confirmTor = false },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Orbot is not reachable") },
            text = {
                Text(
                    "Nothing is listening on 127.0.0.1:9050, so with Tor on the node cannot reach any " +
                        "peer until Orbot runs. Start Orbot (SOCKS5 on port 9050) first, or enable " +
                        "Tor anyway and the node stays without peers until it is running."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmTor = false
                    onChange { it.copy(torProxy = true) }
                }) {
                    Text("ENABLE ANYWAY", color = PocketColors.Warning, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmTor = false }) {
                    Text("CANCEL", color = PocketColors.Muted)
                }
            }
        )
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Delete node data?") },
            text = { Text("The whole chain and its logs are deleted from this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmWipe = false
                    onWipeData()
                }) {
                    Text("DELETE", color = PocketColors.Error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) {
                    Text("CANCEL", color = PocketColors.Muted)
                }
            }
        )
    }

    if (showLog) {
        DebugLogDialog(onDismiss = { showLog = false })
    }
}

@Composable
private fun DescriptorCard(scan: DescriptorState, state: NodeUiState) {
    val context = LocalContext.current
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Watch-only descriptor", Modifier.weight(1f))
            Text(
                text = "NO KEYS",
                color = PocketColors.Running,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(10)

        val saved = scan.normalized?.takeIf { it.isNotBlank() }
        if (saved != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(InsetShape)
                    .background(PocketColors.CardElevated)
                    .border(1.dp, PocketColors.Hairline, InsetShape)
                    .padding(12.dp)
                    .clickable { copyToClipboard(context, "Descriptor", saved, isSensitive = true) }
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "SAVED DESCRIPTOR",
                            color = PocketColors.Accent,
                            fontSize = 7.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "COPY",
                            color = PocketColors.Accent,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp
                        )
                    }
                    SpacerH(6)
                    Text(
                        text = saved,
                        color = PocketColors.Muted,
                        fontSize = 9.sp,
                        fontFamily = Mono,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            SpacerH(10)
            if (!clipboardHidesSensitiveCopies()) {
                // Android 12 and below cannot mark the copy sensitive, so the app
                // clears it on a timer; the card says so before the first copy.
                ClipboardNote()
                SpacerH(10)
            }
        }

        MonoField(
            value = scan.input,
            onValueChange = { LiteNode.setDescriptorInput(it) },
            placeholder = "wpkh(xpub.../0/*)  ·  tr(xpub.../0/*)  ·  xpub / zpub / ypub",
            singleLine = false,
            minLines = 3,
            maxLines = 5,
            enabled = !scan.busy
        )
        SpacerH(4)
        Muted(
            "Accepts public keys (xpub, zpub, ypub) or a full descriptor. " +
                "Private keys are not supported and are rejected before anything is sent to the node.",
            color = PocketColors.Faint
        )

        SpacerH(12)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(
                if (scan.busy) "SCANNING..." else "SCAN UTXO SET",
                onClick = { LiteNode.actions?.scanDescriptor(scan.input) },
                enabled = !scan.busy && state.status == NodeStatus.RUNNING,
                filled = true,
                modifier = Modifier.weight(1f)
            )
            if (scan.busy) {
                ActionButton(
                    "CANCEL",
                    onClick = { LiteNode.actions?.abortScan() },
                    modifier = Modifier.weight(1f),
                    tint = PocketColors.Error
                )
            } else if (scan.result != null || scan.error != null) {
                ActionButton(
                    "CLEAR",
                    onClick = { LiteNode.actions?.clearScan() },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (scan.busy) {
            SpacerH(10)
            ProgressLine(scan.progress)
            SpacerH(6)
            Text(
                text = "${formatPercent(scan.progress)} of the UTXO set",
                color = PocketColors.Muted,
                fontSize = 10.sp,
                fontFamily = Mono
            )
        }

        scan.error?.let { error ->
            SpacerH(10)
            NoteBanner(error, PocketColors.Error)
        }

        scan.note?.let { note ->
            SpacerH(10)
            NoteBanner(note, PocketColors.Accent)
        }

        scan.result?.let { result ->
            SpacerH(16)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(text = "Scanned balance", color = PocketColors.Muted, fontSize = 10.sp)
                    SpacerH(3)
                    Text(
                        text = formatBtc(result.totalAmountSats),
                        color = PocketColors.Text,
                        fontSize = 22.sp,
                        fontFamily = Mono
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(text = "${result.utxos.size} UTXO" + (if (result.utxos.size == 1) "" else "s"), color = PocketColors.Muted, fontSize = 10.sp)
                    SpacerH(3)
                    Text(
                        text = "at block ${formatCount(result.height)}",
                        color = PocketColors.Muted,
                        fontSize = 10.sp,
                        fontFamily = Mono
                    )
                }
            }
            SpacerH(10)
            if (result.utxos.isEmpty()) {
                EmptyNote("No unspent output of this descriptor is in the current UTXO set.")
            } else {
                result.utxos.take(10).forEach { utxo ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = utxo.address ?: "no address form",
                                color = PocketColors.Text,
                                fontSize = 10.sp,
                                fontFamily = Mono,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${shortHash(utxo.txid)}:${utxo.vout}",
                                color = PocketColors.Faint,
                                fontSize = 9.sp,
                                fontFamily = Mono,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = formatBtc(utxo.amountSats, withUnit = false),
                            color = PocketColors.Text,
                            fontSize = 10.sp,
                            fontFamily = Mono
                        )
                    }
                    Divider()
                }
                if (result.utxos.size > 10) {
                    SpacerH(4)
                    Muted("and ${result.utxos.size - 10} more unspent outputs")
                }
            }
            SpacerH(10)
            Muted(
                "The scan reads the confirmed UTXO set with scantxoutset. The node keeps no wallet " +
                    "database and never sees a private key.",
                color = PocketColors.Faint
            )
        }
    }
}

@Composable
private fun DebugLogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var log by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        log = LiteNode.actions?.debugLog(400).orEmpty()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PocketColors.CardElevated,
        titleContentColor = PocketColors.Text,
        textContentColor = PocketColors.Muted,
        title = { Text("Debug log") },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (!clipboardHidesSensitiveCopies()) {
                    ClipboardNote()
                    SpacerH(8)
                }
                Text(
                    text = if (log.isBlank()) "No log lines yet." else log,
                    color = PocketColors.Muted,
                    fontSize = 9.sp,
                    fontFamily = Mono,
                    lineHeight = 12.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                copyToClipboard(context, "debug.log", log, isSensitive = true)
            }) {
                Text("COPY LOG", color = PocketColors.Accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", color = PocketColors.Muted)
            }
        }
    )
}

/** Rough size of the full mainnet chain, used for the Full storage warning. */
private const val FULL_CHAIN_BYTES = 890L * 1024L * 1024L * 1024L
