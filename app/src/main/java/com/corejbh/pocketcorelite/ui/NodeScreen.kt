package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.node.ElectrumState
import com.corejbh.pocketcorelite.node.EsploraState
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.node.LivePulse
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.node.PeerInfo
import com.corejbh.pocketcorelite.node.ThermalGuard

@Composable
fun NodeScreen(
    state: NodeUiState,
    onStart: (Boolean) -> Unit,
    onStop: () -> Unit
) {
    var expandedPeer by remember { mutableStateOf<String?>(null) }
    var pendingBan by remember { mutableStateOf<PeerInfo?>(null) }
    // The two loopback servers are read here, not owned here: the hero's telemetry
    // strip says whether a wallet on this phone could reach them right now.
    val electrum by LiteNode.electrum.collectAsStateWithLifecycle()
    val esplora by LiteNode.esplora.collectAsStateWithLifecycle()

    // The pulse is sampled once a second only while this tab is on screen and the
    // app is in the foreground: the controller slows it down otherwise. The
    // screen leaving composition is one way for the card to go away (another
    // tab), and so is the app going behind the home button or the lock screen,
    // which leaves this composable in place - hence the resume effect rather
    // than a bare disposable one. A card nobody is looking at is not worth two
    // RPC calls and a debug.log read every second.
    LifecycleResumeEffect(Unit) {
        LiteNode.actions?.setPulseVisible(true)
        onPauseOrDispose { LiteNode.actions?.setPulseVisible(false) }
    }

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
                    text = "PocketCore Archive",
                    color = PocketColors.Text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                SpacerH(3)
                Text(
                    text = if (state.included) "${state.config.network.label} full node" else "Storage engine prototype",
                    color = PocketColors.Muted,
                    fontSize = 11.sp
                )
            }
            StatusPill(state.status, state.detail, state.isSyncing)
        }
        SpacerH(16)

        HeroCard(state, electrum, esplora)
        SpacerH(12)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // START and STOP are the only controls: each is enabled in the states
            // it applies to, and the other stays visible but inert. The one that
            // applies is the gradient button; the inert one keeps the inset
            // surface, so which of the two is live is read before the label.
            // STOP keeps a quiet surface of its own in every state. Without a node
            // neither applies, so both are inert.
            val canStart = state.status == NodeStatus.STOPPED ||
                state.status == NodeStatus.ERROR ||
                state.status == NodeStatus.WAITING
            val canStop = state.status == NodeStatus.RUNNING ||
                state.status == NodeStatus.STARTING ||
                state.status == NodeStatus.WAITING
            val startPrimary = canStart && state.status != NodeStatus.RUNNING
            ActionButton(
                text = if (state.status == NodeStatus.WAITING) "START NOW" else "START",
                onClick = { onStart(state.status == NodeStatus.WAITING) },
                enabled = canStart,
                outlineGlow = canStart && startPrimary,
                tint = if (canStart) PocketColors.Text else PocketColors.Faint,
                modifier = Modifier.weight(1f)
            )
            ActionButton(
                text = if (state.status == NodeStatus.STOPPING) "STOPPING" else "STOP",
                onClick = onStop,
                enabled = canStop,
                tint = if (canStop) PocketColors.Text else PocketColors.Faint,
                modifier = Modifier.weight(1f)
            )
        }

        if (state.detail != null && state.status != NodeStatus.RUNNING) {
            SpacerH(10)
            Muted(state.detail, color = if (state.status == NodeStatus.ERROR) PocketColors.Error else PocketColors.Muted, size = 11)
        }

        state.portNote?.let { note ->
            SpacerH(10)
            NoteBanner(note, PocketColors.Warning)
        }

        // A node without its foreground service is still running, but Android may
        // stop it as soon as the screen is off. Said here rather than in a log so
        // the user knows what the app is not doing for them.
        state.serviceError?.let { error ->
            SpacerH(10)
            NoteBanner(error, PocketColors.Error)
        }

        SpacerH(12)
        LivePulseCard(
            pulse = state.pulse,
            running = state.status == NodeStatus.RUNNING,
            reducedMotion = state.thermalActive,
            idleNote = if (state.included) "Start the node to see live traffic." else "No traffic: this build has no node yet."
        )

        SpacerH(12)
        CardBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Peers (${state.peers.size})", Modifier.weight(1f))
                Text(
                    text = "OFFLINE FLAGS",
                    color = PocketColors.Faint,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }
            SpacerH(8)
            if (state.peers.isEmpty()) {
                EmptyNote(
                    when (state.status) {
                        NodeStatus.RUNNING -> "No peers connected yet."
                        NodeStatus.NOT_INCLUDED -> "No peers: this build has no node yet."
                        else -> "Start the node to connect to the network."
                    }
                )
            } else {
                // Every connected peer is listed, not just the first few: the
                // card scrolls with the screen, and a peer list that stops at an
                // arbitrary row makes the connection count in the header wrong
                // about what it is showing.
                state.peers.forEach { peer ->
                    PeerRow(
                        peer = peer,
                        pulse = state.pulse,
                        expanded = expandedPeer == peer.address,
                        onToggle = { expandedPeer = if (expandedPeer == peer.address) null else peer.address },
                        onDisconnect = {
                            LiteNode.actions?.disconnectPeer(peer.address)
                            expandedPeer = null
                        },
                        onBan = { pendingBan = peer }
                    )
                }
                SpacerH(6)
                Muted(
                    "Country flags come from a table bundled in this app (DB-IP country lite). " +
                        "No address ever leaves the phone for a lookup.",
                    color = PocketColors.Faint
                )
            }
        }

        SpacerH(12)
        CardBox {
            SectionLabel("Node")
            SpacerH(8)
            InfoRow("Network", state.config.network.label, mono = false)
            InfoRow("Chain", state.blockchain?.chain ?: "-", mono = false)
            InfoRow(
                "Best block",
                state.blockchain?.bestBlockHash?.let { shortHash(it) } ?: "-",
                copyValue = state.blockchain?.bestBlockHash?.ifBlank { null }
            )
            InfoRow("Difficulty", state.blockchain?.let { String.format(java.util.Locale.US, "%.3f T", it.difficulty / 1_000_000_000_000.0) } ?: "-")
            InfoRow("Protocol", state.network?.protocolVersion?.toString() ?: "-")
            InfoRow("Subversion", state.network?.subversion ?: "-")
            InfoRow("bitcoind", state.binaryVersion.ifBlank { if (state.included) "bundled Core" else "not included" }, mono = false)
            if (state.pid != null) InfoRow("Process id", state.pid.toString())
            InfoRow("Sync profile", if (state.included) state.config.syncProfile.label else "-", mono = false)
            InfoRow(
                "Battery",
                ThermalGuard.temperatureText(state.thermal),
                mono = false
            )
            InfoRow("Thermal guard", ThermalGuard.phaseLabel(state.thermal), mono = false)
        }

        SpacerH(24)
    }

    pendingBan?.let { peer ->
        AlertDialog(
            onDismissRequest = { pendingBan = null },
            containerColor = PocketColors.CardElevated,
            titleContentColor = PocketColors.Text,
            textContentColor = PocketColors.Muted,
            title = { Text("Ban this peer?") },
            text = {
                Text(
                    "${peer.host} will be banned for 24 hours and disconnected. " +
                        "The ban list is kept by this node only."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingBan = null
                    expandedPeer = null
                    LiteNode.actions?.banPeer(peer.address, peer.host)
                }) {
                    Text("BAN 24H", color = PocketColors.Error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBan = null }) {
                    Text("CANCEL", color = PocketColors.Muted)
                }
            }
        )
    }
}

@Composable
private fun PeerRow(
    peer: PeerInfo,
    pulse: LivePulse,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDisconnect: () -> Unit,
    onBan: () -> Unit
) {
    val peerPulse = pulse.peers[peer.nodeId]
    val now = pulse.updatedAt
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.Top
        ) {
            // The flag sits on the address line, not between the two: two lines
            // of text this short would centre it on the gap between them.
            PeerFlag(peer.network, peer.country, Modifier.padding(top = 1.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = peer.address,
                    color = PocketColors.Text,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                SpacerH(1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${peer.countryLabel} \u00b7 ${peer.countryName}",
                        color = PocketColors.Accent.copy(alpha = 0.85f),
                        fontSize = 9.sp,
                        fontFamily = Mono,
                        maxLines = 1
                    )
                    if (peer.userAgent.isNotBlank()) {
                        Text(
                            text = "  \u00b7  ",
                            color = PocketColors.Faint,
                            fontSize = 9.sp
                        )
                        Text(
                            text = peer.userAgent,
                            color = PocketColors.Muted,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            // Two lines on this side as well, so the row is two lines tall and a
            // screen holds as many peers as the design does: the rates beside the
            // address, the direction and the round trip beside the country. The
            // side used to stack three (direction, rates, ping) and every row grew
            // to fit them.
            Column(horizontalAlignment = Alignment.End) {
                PeerPulseCell(peerPulse, now)
                SpacerH(2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (peer.inbound) "IN" else "OUT",
                        color = if (peer.inbound) PocketColors.Muted else PocketColors.Accent,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    )
                    Spacer(Modifier.width(4.dp))
                    PeerActivityDot(peerPulse, now)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${peer.pingMs.toInt()} ms",
                        color = PocketColors.Muted,
                        fontSize = 9.sp,
                        fontFamily = Mono
                    )
                }
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 23.dp, bottom = 10.dp)) {
                InfoRow("Country", "${peer.countryLabel} \u00b7 ${peer.countryName}", mono = false)
                InfoRow("Services", peer.services.ifBlank { "-" }, mono = true)
                InfoRow("Version", if (peer.version > 0) peer.version.toString() else "-")
                InfoRow("Received", formatBytes(peer.bytesReceived))
                InfoRow("Sent", formatBytes(peer.bytesSent))
                InfoRow("Connected", formatRelative(peer.connectionSeconds))
                if (peer.permissions.isNotBlank()) InfoRow("Permissions", peer.permissions)
                SpacerH(8)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(
                        "DISCONNECT",
                        onClick = onDisconnect,
                        modifier = Modifier.weight(1f)
                    )
                    ActionButton(
                        "BAN 24H",
                        onClick = onBan,
                        modifier = Modifier.weight(1f),
                        tint = PocketColors.Error
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroCard(state: NodeUiState, electrum: ElectrumState, esplora: EsploraState) {
    val chain = state.blockchain
    val syncing = state.isSyncing
    HeroSurface {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Block height", Modifier.weight(1f))
            HeroBadge(
                label = when {
                    !state.included -> "NO NODE"
                    state.status == NodeStatus.ERROR -> "ERROR"
                    state.status == NodeStatus.STOPPED -> "IDLE"
                    state.status == NodeStatus.STARTING -> "STARTING"
                    syncing -> "IBD"
                    else -> "SYNCED"
                },
                color = when {
                    state.status == NodeStatus.ERROR -> PocketColors.Error
                    syncing -> PocketColors.Accent
                    state.status == NodeStatus.RUNNING -> PocketColors.Running
                    else -> PocketColors.Faint
                },
                breathing = state.status == NodeStatus.RUNNING && !syncing
            )
        }
        SpacerH(12)
        Text(
            text = if (chain != null) formatCount(chain.blocks) else "\u2014",
            color = PocketColors.Text,
            fontSize = 34.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
            maxLines = 1
        )
        SpacerH(3)
        Text(
            text = if (chain != null) {
                "of ${formatCount(chain.headers)} headers \u00b7 ${state.network?.connections ?: 0} peers"
            } else {
                "No chain data yet"
            },
            color = PocketColors.Muted,
            fontSize = 11.sp
        )
        SpacerH(14)
        GradientProgress(
            fraction = state.progress,
            active = syncing || state.status == NodeStatus.RUNNING
        )
        SpacerH(8)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = formatPercent(state.progress),
                color = PocketColors.Text,
                fontSize = 11.sp,
                fontFamily = Mono
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (syncing) "verifying blocks" else if (state.status == NodeStatus.RUNNING) "fully validated view" else if (state.included) "waiting" else "no chain to verify",
                color = PocketColors.Muted,
                fontSize = 11.sp
            )
            Spacer(Modifier.weight(1f))
            if (chain != null) {
                Text(
                    text = formatBytes(chain.sizeOnDisk),
                    color = PocketColors.Muted,
                    fontSize = 11.sp,
                    fontFamily = Mono
                )
            }
        }
        SpacerH(16)
        // The last four blocks, each with its full height, sliding one step left
        // when a new one arrives.
        BlockTrack(
            blocks = chain?.blocks ?: 0L
        )
        SpacerH(14)
        // One line, three readings: a dot and its figure, the way the strip is
        // meant to be read at a glance. The dot is what carries
        // whether a loopback server is listening - lit green while it is - so the
        // line stays a line instead of growing a second row of OFF/LISTENING.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TelemetryItem(
                text = ThermalGuard.temperatureText(state.thermal),
                dot = if (state.thermalActive) PocketColors.Warning else if (state.status == NodeStatus.RUNNING) PocketColors.Running else PocketColors.Faint,
                breathing = state.status == NodeStatus.RUNNING,
                modifier = Modifier.weight(1f)
            )
            TelemetryItem(
                text = "ELECTRUM :50001",
                dot = if (electrum.listening) PocketColors.Running else PocketColors.Faint,
                breathing = electrum.listening,
                modifier = Modifier.weight(1f)
            )
            TelemetryItem(
                text = "ESPLORA :3000",
                dot = if (esplora.listening) PocketColors.Running else PocketColors.Faint,
                breathing = esplora.listening,
                modifier = Modifier.weight(1f)
            )
        }
        // The phone's own temperature, next to the work that heats it up: the
        // guard's state and the reading it decided on, so a node that slowed down
        // says why instead of looking stuck.
        SpacerH(12)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "GUARD",
                color = PocketColors.Faint,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = ThermalGuard.phaseLabel(state.thermal),
                color = if (state.thermalActive) PocketColors.Warning else PocketColors.Muted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (state.thermal.enabled) "ENABLED" else "OFF",
                color = PocketColors.Faint,
                fontSize = 8.sp,
                letterSpacing = 1.sp
            )
        }
        ThermalGuard.detailLine(state.thermal)?.let { line ->
            SpacerH(10)
            NoteBanner(line, PocketColors.Warning)
        }
        if (state.status == NodeStatus.WAITING) {
            SpacerH(10)
            NoteBanner(
                (state.detail ?: "Waiting") + " \u00b7 the node starts automatically when the condition is met",
                PocketColors.Warning
            )
        }
        if (state.status == NodeStatus.ERROR && state.detail != null) {
            SpacerH(10)
            NoteBanner(state.detail, PocketColors.Error)
        }
        if (state.snapshotActive) {
            SpacerH(10)
            Row(verticalAlignment = Alignment.CenterVertically) {
                BreathingDot(PocketColors.Accent, size = 6)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "AssumeUTXO snapshot active \u00b7 background validation running",
                    color = PocketColors.Accent,
                    fontSize = 11.sp
                )
            }
        }
    }
}

/** The one badge a hero card carries: dot, word, and a tinted outline. */
@Composable
private fun HeroBadge(label: String, color: Color, breathing: Boolean = false) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.38f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BreathingDot(color, size = 6, active = breathing)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
    }
}
