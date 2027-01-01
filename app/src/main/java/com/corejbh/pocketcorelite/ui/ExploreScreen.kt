package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.corejbh.pocketcorelite.core.LiteUiState
import com.corejbh.pocketcorelite.node.BlockInfo
import com.corejbh.pocketcorelite.node.BroadcastReview
import com.corejbh.pocketcorelite.node.DescriptorState
import com.corejbh.pocketcorelite.node.ExplorerState
import com.corejbh.pocketcorelite.node.LiteNode
import com.corejbh.pocketcorelite.node.NodeStatus
import com.corejbh.pocketcorelite.node.NodeUiState
import com.corejbh.pocketcorelite.node.RawTransaction
import com.corejbh.pocketcorelite.node.ScanResult
import com.corejbh.pocketcorelite.node.TxSummary

@Composable
fun ExploreScreen(
    state: NodeUiState,
    archive: LiteUiState,
    onVerifyArchive: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val explorer by LiteNode.explorer.collectAsStateWithLifecycle()
    val scan by LiteNode.descriptor.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        ScreenHeader(
            title = "Explore",
            subtitle = "Blocks and transactions, read from this phone's own node"
        )
        SpacerH(12)

        ChainStatusCard(state, onLatestBlock = { LiteNode.actions?.lookupBlock(null) })

        // Every action on this screen is an RPC request. They are only offered
        // while the node is RUNNING, which the poll loop reaches after this
        // start's listening socket was proved to be the app's own daemon; a node
        // that is still STARTING has no client, so the buttons answer that fact instead of failing behind them.
        val nodeReady = state.status == NodeStatus.RUNNING
        if (!nodeReady) {
            SpacerH(10)
            NoteBanner(
                when (state.status) {
                    NodeStatus.NOT_INCLUDED ->
                        "There is no node in this build yet. Lookups and broadcast work once it has one."
                    NodeStatus.STARTING ->
                        "The node is starting. Lookups and broadcast work once it reports running."
                    else ->
                        "The node is not running. Lookups work as soon as START NODE reports running."
                },
                PocketColors.Warning
            )
        }

        SpacerH(12)
        BlockLookupCard(explorer, context, ready = nodeReady)
        SpacerH(12)
        TransactionCard(explorer, context, ready = nodeReady)
        SpacerH(12)
        BroadcastCard(explorer, context, ready = nodeReady)
        scan.result?.let { result ->
            SpacerH(12)
            WatchOnlySummary(scan, result, onOpenSettings)
        }

        SpacerH(12)
        SampleBlocksCard(archive, onVerifyArchive)

        SpacerH(24)
    }
}

@Composable
private fun ChainStatusCard(state: NodeUiState, onLatestBlock: () -> Unit) {
    val chain = state.blockchain
    val context = LocalContext.current
    HeroSurface {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Chain status", Modifier.weight(1f))
            val pruned = chain?.pruned == true
            // Lit only for a node that really keeps the whole chain.
            val full = chain?.pruned == false || (chain == null && state.included)
            val shape = RoundedCornerShape(50)
            Row(
                Modifier
                    .clip(shape)
                    .background(if (full) PocketColors.Accent.copy(alpha = 0.14f) else PocketColors.CardElevated)
                    .border(
                        1.dp,
                        if (full) PocketColors.Accent.copy(alpha = 0.38f) else PocketColors.Hairline,
                        shape
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDot(if (full) PocketColors.Accent else PocketColors.Muted, 5)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (pruned) "PRUNED" else if (full) "FULL" else "NO NODE",
                    color = if (full) PocketColors.Accent else PocketColors.Muted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp
                )
            }
        }
        SpacerH(12)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = chain?.let { formatCount(it.blocks) } ?: "\u2014",
                color = PocketColors.Text,
                fontSize = 34.sp,
                fontFamily = Mono,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp,
                maxLines = 1
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (chain != null) "of ${formatCount(chain.headers)} headers" else "",
                color = PocketColors.Muted,
                fontSize = 10.sp,
                modifier = Modifier.padding(bottom = 5.dp)
            )
        }
        SpacerH(12)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(text = "DIFFICULTY", color = PocketColors.Faint, fontSize = 7.sp, letterSpacing = 1.sp)
                SpacerH(3)
                Text(
                    text = chain?.let { String.format(java.util.Locale.US, "%.2f T", it.difficulty / 1_000_000_000_000.0) } ?: "-",
                    color = PocketColors.Text,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
            }
            Column(Modifier.weight(1f)) {
                Text(text = "CHAIN SIZE", color = PocketColors.Faint, fontSize = 7.sp, letterSpacing = 1.sp)
                SpacerH(3)
                Text(
                    text = chain?.let { formatBytes(it.sizeOnDisk) } ?: "-",
                    color = PocketColors.Text,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
            }
            Column(Modifier.weight(1f)) {
                Text(text = "VALIDATED", color = PocketColors.Faint, fontSize = 7.sp, letterSpacing = 1.sp)
                SpacerH(3)
                Text(
                    text = chain?.let { formatCount(it.blocks) } ?: "-",
                    color = PocketColors.Text,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    maxLines = 1
                )
            }
        }
        SpacerH(12)
        Text(text = "BEST BLOCK", color = PocketColors.Faint, fontSize = 7.sp, letterSpacing = 1.sp)
        SpacerH(4)
        // The head and tail of the hash carry the accent; the middle stays dim,
        // so a row of hex reads as one figure with two ends instead of a wall.
        Text(
            text = chain?.bestBlockHash?.takeIf { it.isNotBlank() }
                ?.let { emphasizedHash(it) }
                ?: buildAnnotatedString { append("No best block yet") },
            color = PocketColors.Muted,
            fontSize = 10.sp,
            fontFamily = Mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(enabled = chain?.bestBlockHash?.isNotBlank() == true) {
                chain?.bestBlockHash?.let { copyToClipboard(context, "Best block", it) }
            }
        )
        SpacerH(14)
        ActionButton(
            "VIEW LATEST BLOCK",
            onClick = onLatestBlock,
            filled = true,
            enabled = state.status == NodeStatus.RUNNING,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** A block hash with its head and tail lit and its middle dimmed. */
@Composable
private fun emphasizedHash(hash: String): AnnotatedString {
    val head = 8
    val tail = 8
    if (hash.length <= head + tail) return AnnotatedString(hash)
    return buildAnnotatedString {
        withStyle(SpanStyle(color = PocketColors.Accent, fontWeight = FontWeight.SemiBold)) {
            append(hash.take(head))
        }
        withStyle(SpanStyle(color = PocketColors.Faint)) {
            append(hash.substring(head, hash.length - tail))
        }
        withStyle(SpanStyle(color = PocketColors.Accent, fontWeight = FontWeight.SemiBold)) {
            append(hash.takeLast(tail))
        }
    }
}

@Composable
private fun BlockLookupCard(explorer: ExplorerState, context: android.content.Context, ready: Boolean) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Block lookup", Modifier.weight(1f))
            Text(
                text = "HEIGHT OR HASH",
                color = PocketColors.Faint,
                fontSize = 7.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(10)
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoField(
                value = explorer.blockQuery,
                onValueChange = { LiteNode.setBlockQuery(it) },
                placeholder = "840000  \u00b7  000000000019d668...",
                singleLine = true,
                glow = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            ActionButton(
                if (explorer.blockBusy) "..." else "GO",
                onClick = { LiteNode.actions?.lookupBlock(explorer.blockQuery) },
                enabled = ready && !explorer.blockBusy,
                filled = true,
                modifier = Modifier.width(64.dp)
            )
        }
        SpacerH(8)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            QuickChip(
                text = "#0 Genesis",
                enabled = ready && !explorer.blockBusy,
                onClick = {
                    LiteNode.setBlockQuery("0")
                    LiteNode.actions?.lookupBlock("0")
                }
            )
            QuickChip(
                text = "#840,000",
                enabled = ready && !explorer.blockBusy,
                onClick = {
                    LiteNode.setBlockQuery("840000")
                    LiteNode.actions?.lookupBlock("840000")
                }
            )
            QuickChip(
                text = "Latest",
                enabled = ready && !explorer.blockBusy,
                onClick = { LiteNode.actions?.lookupBlock(null) }
            )
        }
        explorer.blockError?.let { error ->
            SpacerH(10)
            NoteBanner(error, PocketColors.Error)
        }
        explorer.blockNote?.let { note ->
            SpacerH(10)
            NoteBanner(note, PocketColors.Accent)
        }
        explorer.block?.let { block ->
            SpacerH(14)
            BlockDetail(block, context)
        }
    }
}

@Composable
private fun BlockDetail(block: BlockInfo, context: android.content.Context) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Block #${formatCount(block.height)}",
            color = PocketColors.Text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (block.headerOnly) "HEADER ONLY" else "${formatCount(block.confirmations.toLong())} conf",
            color = if (block.headerOnly) PocketColors.Warning else PocketColors.Muted,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp
        )
    }
    SpacerH(8)
    InfoRow("Hash", middleHash(block.hash), copyValue = block.hash)
    InfoRow("Time", formatDateTime(block.time), mono = false)
    InfoRow("Transactions", formatCount(block.txCount.toLong()))
    block.size?.let { InfoRow("Size", formatBytes(it)) }
    block.weight?.let { InfoRow("Weight", formatCount(it)) }
    block.strippedSize?.let { InfoRow("Stripped size", formatBytes(it)) }
    InfoRow("Version", block.version.toString())
    InfoRow("Nonce", formatCount(block.nonce))
    InfoRow("Bits", block.bits)
    InfoRow("Difficulty", String.format(java.util.Locale.US, "%.3f T", block.difficulty / 1_000_000_000_000.0))
    InfoRow("Merkle root", middleHash(block.merkleRoot, 12, 8), copyValue = block.merkleRoot)
    block.previousHash?.let { InfoRow("Previous block", middleHash(it, 10, 6), copyValue = it) }
    block.nextHash?.let { InfoRow("Next block", middleHash(it, 10, 6), copyValue = it) }

    if (block.headerOnly) {
        SpacerH(8)
        NoteBanner(
            "Block body pruned (header verified). The block index still proves this header is part of " +
                "the validated chain.",
            PocketColors.Warning
        )
    } else if (block.transactions.isNotEmpty()) {
        SpacerH(12)
        SectionLabel("Transactions")
        SpacerH(4)
        block.transactions.take(12).forEach { transaction ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        LiteNode.setTxQuery(transaction.txid)
                        LiteNode.actions?.lookupTransaction(transaction.txid, block.hash)
                    }
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = shortHash(transaction.txid),
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatBtc(transaction.totalOutSats, withUnit = false),
                    color = PocketColors.Muted,
                    fontSize = 10.sp,
                    fontFamily = Mono
                )
                Spacer(Modifier.width(8.dp))
                Text(text = "\u2192", color = PocketColors.Accent, fontSize = 12.sp)
            }
            Divider()
        }
        if (block.transactions.size > 12) {
            SpacerH(6)
            Muted("and ${block.transactions.size - 12} more transactions in this block")
        }
    }
}

@Composable
private fun TransactionCard(explorer: ExplorerState, context: android.content.Context, ready: Boolean) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Transaction lookup", Modifier.weight(1f))
            Text(
                text = "TXID",
                color = PocketColors.Faint,
                fontSize = 7.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(10)
        Row(verticalAlignment = Alignment.Top) {
            MonoField(
                value = explorer.txQuery,
                onValueChange = { LiteNode.setTxQuery(it) },
                placeholder = "4a5e1e4baab89f3a...  (64-char txid)",
                singleLine = true,
                showCounter = true,
                glow = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            ActionButton(
                if (explorer.txBusy) "..." else "GO",
                onClick = { LiteNode.actions?.lookupTransaction(explorer.txQuery, null) },
                enabled = ready && !explorer.txBusy,
                filled = true,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .width(64.dp)
            )
        }
        explorer.txError?.let { error ->
            SpacerH(10)
            NoteBanner(error, PocketColors.Error)
        }
        explorer.txNote?.let { note ->
            SpacerH(10)
            NoteBanner(note, PocketColors.Accent)
        }
        explorer.tx?.let { transaction ->
            SpacerH(14)
            SpacerH(2)
            TransactionDetail(transaction, context)
        }
        SpacerH(10)
        Muted(
            "A wallet-free node keeps no transaction index, so confirmed transactions are found " +
                "through their block. Tap a transaction in a block above to open it here.",
            color = PocketColors.Faint
        )
    }
}

@Composable
private fun TransactionDetail(transaction: TxSummary, context: android.content.Context) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Transaction",
            color = PocketColors.Text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (transaction.inMempool) "MEMPOOL" else "${formatCount(transaction.confirmations)} conf",
            color = if (transaction.inMempool) PocketColors.Warning else PocketColors.Running,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp
        )
    }
    SpacerH(8)
    InfoRow("Txid", middleHash(transaction.txid, 12, 8), copyValue = transaction.txid)
    InfoRow("Size", "${formatCount(transaction.size)} B")
    InfoRow("Virtual size", "${formatCount(transaction.vsize)} vB")
    InfoRow("Weight", formatCount(transaction.weight))
    InfoRow("Version", transaction.version.toString())
    InfoRow("Locktime", transaction.locktime.toString())
    transaction.blockTime?.let { InfoRow("Block time", formatDateTime(it), mono = false) }
    InfoRow("Outputs total", formatBtc(transaction.totalOutSats))
    transaction.feeSats?.let { InfoRow("Fee", "${formatBtc(it)} (${formatSats(it)})") }

    SpacerH(12)
    SectionLabel("Inputs (${transaction.inputCount})")
    SpacerH(4)
    transaction.inputs.take(8).forEach { input ->
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (input.coinbase) "Coinbase (newly minted coins)" else shortHash(input.prevTxid),
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    fontStyle = if (input.coinbase) androidx.compose.ui.text.font.FontStyle.Italic else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = input.address ?: "unknown address",
                    color = PocketColors.Muted,
                    fontSize = 9.sp,
                    fontFamily = Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = input.valueSats?.let { formatBtc(it, withUnit = false) } ?: "-",
                color = PocketColors.Muted,
                fontSize = 10.sp,
                fontFamily = Mono
            )
        }
        Divider()
    }
    if (transaction.inputCount > 8) {
        SpacerH(4)
        Muted("and ${transaction.inputCount - 8} more inputs")
    }

    SpacerH(10)
    SectionLabel("Outputs (${transaction.outputCount})")
    SpacerH(4)
    transaction.outputs.take(8).forEach { output ->
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = output.address ?: "non-standard script",
                    color = PocketColors.Text,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (output.address != null) {
                        Modifier.clickable { copyToClipboard(context, "Address", output.address!!) }
                    } else {
                        Modifier
                    }
                )
                Text(
                    text = "#${output.index}${output.type?.let { " \u00b7 $it" } ?: ""}",
                    color = PocketColors.Faint,
                    fontSize = 9.sp
                )
            }
            Text(
                text = formatBtc(output.valueSats, withUnit = false),
                color = PocketColors.Text,
                fontSize = 10.sp,
                fontFamily = Mono
            )
        }
        Divider()
    }
    if (transaction.outputCount > 8) {
        SpacerH(4)
        Muted("and ${transaction.outputCount - 8} more outputs")
    }
}

@Composable
private fun BroadcastCard(explorer: ExplorerState, context: android.content.Context, ready: Boolean) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "\u27a4", color = PocketColors.Accent, fontSize = 15.sp)
            Spacer(Modifier.width(8.dp))
            SectionLabel("Broadcast transaction")
        }
        SpacerH(10)
        MonoField(
            value = explorer.broadcastInput,
            onValueChange = { LiteNode.setBroadcastInput(it) },
            placeholder = "020000000001...  (raw signed tx hex)",
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            showCounter = true
        )
        SpacerH(4)
        Muted(
            "Whitespace, line breaks and a 0x prefix are removed before sending. " +
                "The transaction must be fully signed.",
            color = PocketColors.Faint
        )
        SpacerH(10)
        val parsed = RawTransaction.parse(explorer.broadcastInput)
        val bytes = RawTransaction.byteLength(explorer.broadcastInput)
        ActionButton(
            when {
                explorer.broadcastBusy || explorer.broadcastReviewBusy -> "CHECKING..."
                else -> "BROADCAST"
            },
            // The press checks the transaction and opens the confirmation; it
            // never sends anything by itself.
            onClick = { LiteNode.actions?.reviewBroadcast(explorer.broadcastInput) },
            enabled = ready && !explorer.broadcastBusy && !explorer.broadcastReviewBusy &&
                parsed is RawTransaction.Parsed.Valid,
            filled = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (explorer.broadcastInput.isNotBlank()) {
            SpacerH(6)
            Muted(
                when (parsed) {
                    is RawTransaction.Parsed.Invalid -> parsed.reason
                    is RawTransaction.Parsed.Valid ->
                        "$bytes bytes. BROADCAST shows the outputs and the fee for you to check before it is sent."
                },
                color = if (parsed is RawTransaction.Parsed.Invalid) PocketColors.Warning else PocketColors.Faint
            )
        }
        explorer.broadcastError?.let { error ->
            SpacerH(10)
            NoteBanner("The node rejected this transaction: $error", PocketColors.Error)
        }
        explorer.broadcastTxid?.let { txid ->
            SpacerH(10)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PocketColors.CardElevated)
                    .padding(12.dp)
            ) {
                Column {
                    Text(text = "Accepted by the node", color = PocketColors.Running, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    SpacerH(6)
                    Text(
                        text = txid,
                        color = PocketColors.Text,
                        fontSize = 10.sp,
                        fontFamily = Mono
                    )
                    SpacerH(8)
                    ActionButton(
                        "COPY TXID",
                        onClick = { copyToClipboard(context, "Transaction id", txid) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            explorer.broadcastNote?.let { note ->
                SpacerH(6)
                Muted(note, color = PocketColors.Muted)
            }
        }
        explorer.broadcastReview?.let { review ->
            BroadcastConfirmDialog(review)
        }
    }
}

/**
 * What the user is asked to check before a raw transaction leaves the app.
 *
 * Every number in it is the node's own answer ([BroadcastReview]): the outputs
 * with the addresses the transaction pays, the total, the fee and the virtual
 * size, and the txid the node computed. A transaction a wallet hands over as hex
 * is not something to send on a button press.
 */
@Composable
private fun BroadcastConfirmDialog(review: BroadcastReview) {
    AlertDialog(
        onDismissRequest = { LiteNode.actions?.cancelBroadcastReview() },
        title = { Text(text = "Send this transaction?", color = PocketColors.Text, fontSize = 16.sp) },
        text = {
            Column {
                Text(
                    text = if (review.outputs.size == 1) "1 output" else "${review.outputs.size} outputs",
                    color = PocketColors.Muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp
                )
                SpacerH(6)
                review.outputs.take(6).forEach { output ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(
                            text = output.address ?: "non-standard script",
                            color = PocketColors.Text,
                            fontSize = 10.sp,
                            fontFamily = Mono,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatBtc(output.valueSats, withUnit = false),
                            color = PocketColors.Text,
                            fontSize = 10.sp,
                            fontFamily = Mono
                        )
                    }
                }
                if (review.outputs.size > 6) {
                    Muted("and ${review.outputs.size - 6} more outputs", color = PocketColors.Faint)
                }
                SpacerH(8)
                Divider()
                SpacerH(8)
                InfoRow("Total out", formatBtc(review.totalOutSats))
                InfoRow(
                    "Fee",
                    review.feeSats?.let { "${formatBtc(it)} (${formatSats(it)})" } ?: "not reported"
                )
                InfoRow("Virtual size", "${formatCount(review.vsize)} vB")
                InfoRow("Txid", middleHash(review.txid, 10, 8), copyValue = review.txid)
                SpacerH(8)
                Muted(
                    "Checked by this phone's own node. Once it is sent it cannot be taken back.",
                    color = PocketColors.Faint
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { LiteNode.actions?.confirmBroadcast() }) {
                Text(text = "BROADCAST", color = PocketColors.Accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = { LiteNode.actions?.cancelBroadcastReview() }) {
                Text(text = "CANCEL", color = PocketColors.Muted)
            }
        },
        containerColor = PocketColors.CardElevated
    )
}

@Composable
private fun WatchOnlySummary(
    scan: DescriptorState,
    result: ScanResult,
    onOpenSettings: () -> Unit
) {
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Watch-only balance", Modifier.weight(1f))
            Text(
                text = "SCAN",
                color = PocketColors.Accent,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
        SpacerH(8)
        Text(
            text = formatBtc(result.totalAmountSats),
            color = PocketColors.Text,
            fontSize = 24.sp,
            fontFamily = Mono
        )
        SpacerH(3)
        Text(
            text = "${result.utxos.size} unspent output" + (if (result.utxos.size == 1) "" else "s") +
                " at block ${formatCount(result.height)}",
            color = PocketColors.Muted,
            fontSize = 11.sp
        )
        if (result.utxos.isNotEmpty()) {
            SpacerH(10)
            result.utxos.take(4).forEach { utxo ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = utxo.address ?: shortHash(utxo.txid),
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
            if (result.utxos.size > 4) {
                SpacerH(4)
                Muted("and ${result.utxos.size - 4} more in Settings")
            }
        }
        SpacerH(10)
        ActionButton("DESCRIPTOR SETTINGS", onClick = onOpenSettings, modifier = Modifier.fillMaxWidth())
        scan.note?.let { note ->
            SpacerH(8)
            Muted(note, color = PocketColors.Faint)
        }
    }
}

