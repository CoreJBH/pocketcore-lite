package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.archive.ArchiveFormatException
import com.corejbh.pocketcorelite.archive.OutlineBlock
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxRef
import com.corejbh.pocketcorelite.place.ArchivePlaces
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Everything the EXPLORE tab shows. */
data class ExplorerState(
    val blockQuery: String = "",
    val blockBusy: Boolean = false,
    val block: BlockInfo? = null,
    val blockError: String? = null,
    val blockNote: String? = null,
    val txQuery: String = "",
    val txBusy: Boolean = false,
    val tx: TxSummary? = null,
    val txError: String? = null,
    val txNote: String? = null,
    /** Of a transaction that has left Bitcoin Core: whether its addresses are on the screen. */
    val txAddresses: Addresses = Addresses.HERE,
    /** The registered wallets' transactions. All of them are on the phone. */
    val own: OwnList = OwnList(),
    val broadcastInput: String = "",
    val broadcastBusy: Boolean = false,
    /** Set while the confirmation dialog is open; null when nothing awaits a yes. */
    val broadcastReview: BroadcastReview? = null,
    val broadcastReviewBusy: Boolean = false,
    val broadcastTxid: String? = null,
    val broadcastError: String? = null,
    val broadcastNote: String? = null
)

/**
 * Block, transaction and broadcast lookups against the local node.
 *
 * Every answer comes from this phone's own bitcoind; nothing is sent to an
 * explorer service.
 */
object ExplorerController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ExplorerState())
    val state: StateFlow<ExplorerState> = _state.asStateFlow()

    // One lookup per area at a time: a second tap or a new query cancels the
    // previous request, so the answer that lands last is always the one asked
    // for last.
    private var blockJob: Job? = null
    private var txJob: Job? = null
    private var broadcastJob: Job? = null

    fun setBlockQuery(text: String) {
        _state.update { it.copy(blockQuery = text) }
    }

    fun setTxQuery(text: String) {
        _state.update { it.copy(txQuery = text) }
    }

    fun setBroadcastInput(text: String) {
        _state.update {
            it.copy(
                broadcastInput = text,
                broadcastError = null,
                broadcastTxid = null,
                // A different transaction needs a different confirmation: the
                // dialog belongs to the hex it described.
                broadcastReview = null
            )
        }
    }

    /** Looks at the kept transactions again, when they have changed. */
    fun refreshOwn() {
        if (ownSeen == ArchivePlaces.own.changes) return
        scope.launch {
            ownSeen = ArchivePlaces.own.changes
            val list = ownList(ArchivePlaces.own)
            _state.update { it.copy(own = list) }
        }
    }

    @Volatile
    private var ownSeen = -1

    fun clearBlock() {
        _state.update { it.copy(block = null, blockError = null, blockNote = null) }
    }

    fun clearTransaction() {
        _state.update { it.copy(tx = null, txError = null, txNote = null, txAddresses = Addresses.HERE) }
    }

    fun openLatestBlock() {
        val hash = NodeController.state.value.blockchain?.bestBlockHash
        if (hash.isNullOrBlank()) {
            _state.update { it.copy(blockError = "The node has no best block yet. Wait for a header first.") }
            return
        }
        _state.update { it.copy(blockQuery = hash) }
        lookupBlock(hash)
    }

    fun lookupBlock(query: String = _state.value.blockQuery) {
        val text = query.trim()
        val parsed = blockQueryOf(text)
        if (parsed is BlockQuery.Invalid) {
            _state.update { it.copy(blockError = parsed.reason, block = null) }
            return
        }
        val client = NodeController.client()
        if (client == null) {
            _state.update { it.copy(blockError = "Start the node before looking up blocks.", block = null) }
            return
        }
        blockJob?.cancel()
        blockJob = scope.launch {
            _state.update { it.copy(blockBusy = true, blockError = null, blockNote = null, blockQuery = text) }
            try {
                val hash = when (parsed) {
                    is BlockQuery.Hash -> parsed.hash
                    is BlockQuery.Height -> client.blockHash(parsed.height)
                    is BlockQuery.Invalid -> throw RpcException(0, parsed.reason)
                }
                val block = try {
                    BlockInfo.fromBlock(client.block(hash))
                } catch (error: RpcException) {
                    if (isPruned(error)) {
                        val header = BlockInfo.fromHeader(client.blockHeader(hash))
                        val outline = outlineOf(header.height)
                        _state.update {
                            it.copy(
                                block = if (outline == null) header else header.copy(
                                    headerOnly = false, archived = true,
                                    transactions = outline.transactions.mapIndexed { index, tx ->
                                        outlined(tx, null, TxRef(header.height, index), header.confirmations, header.time, header.hash)
                                    }
                                ),
                                blockBusy = false,
                                blockError = null,
                                blockNote = if (outline != null) null else
                                    "This block has left the phone, and the list of its transactions is not here yet. " +
                                        "It is fetched from the archive's place while the node runs. SYNC shows how far that is."
                            )
                        }
                        return@launch
                    }
                    throw error
                }
                _state.update {
                    it.copy(
                        block = block,
                        blockBusy = false,
                        blockError = null,
                        blockNote = if (block.transactions.isEmpty()) "This block has no transactions in its body." else null
                    )
                }
            } catch (error: RpcException) {
                _state.update {
                    it.copy(block = null, blockBusy = false, blockError = describeBlockError(error, text))
                }
            } catch (error: CancellationException) {
                // A newer query replaced this one. Cancellation is not an answer
                // to show, and it must keep propagating.
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(block = null, blockBusy = false, blockError = error.message ?: "Block lookup failed.")
                }
            }
        }
    }

    /** What this phone keeps of an archived block. Null when it is not archived, or not outlined yet. */
    private fun outlineOf(height: Long): OutlineBlock? {
        val archive = ArchivePlaces.opened ?: return null
        return if (height in archive.firstHeight until archive.nextHeight) archive.outline(height) else null
    }

    /**
     * Opens a transaction by its place in the chain. One of an archived block comes from
     * what the phone keeps, and its addresses after that from the archive's place.
     */
    fun lookupPlaced(place: TxRef) {
        val client = NodeController.client()
        val query = "${place.height}:${place.txIndex}"
        if (client == null) {
            _state.update { it.copy(txError = "Start the node before looking up transactions.", tx = null) }
            return
        }
        txJob?.cancel()
        txJob = scope.launch {
            _state.update { it.copy(txBusy = true, txError = null, txNote = null, txQuery = query, txAddresses = Addresses.HERE) }
            try {
                val header = BlockInfo.fromHeader(client.blockHeader(client.blockHash(place.height)))
                val own = ArchivePlaces.own.at(place)
                // As long as Core has the block, its answer is the whole one.
                val body = if (own != null) null else try {
                    client.block(header.hash)
                } catch (error: RpcException) {
                    if (!isPruned(error)) throw error
                    null
                }
                val outline = if (own == null && body == null) outlineOf(place.height) else null
                if (own == null && body == null && outline == null) {
                    _state.update { it.copy(tx = null, txBusy = false, txError = "Block ${formatNumber(place.height)} has left the phone, and the list of its transactions is not here yet.") }
                    return@launch
                }
                val tx = when {
                    own != null -> owned(own, header.height + header.confirmations - 1, header.time, network())
                    outline != null -> outline.transactions.getOrNull(place.txIndex)?.let {
                        outlined(it, ArchivePlaces.opened!!.outlineCoins(it), place, header.confirmations, header.time, header.hash)
                    }
                    else -> BlockInfo.fromBlock(body!!).transactions.getOrNull(place.txIndex)
                        ?.copy(confirmations = header.confirmations, blockTime = header.time)
                }
                if (tx == null) {
                    _state.update { it.copy(tx = null, txBusy = false, txError = "Block ${formatNumber(place.height)} has ${formatNumber(header.txCount.toLong())} transactions, counted from 0.") }
                    return@launch
                }
                ensureActive()
                val many = tx.inputCount + tx.outputCount > MANY_ADDRESSES
                _state.update {
                    it.copy(
                        tx = tx, txBusy = false,
                        txAddresses = if (outline == null) Addresses.HERE else if (many) Addresses.ASK else Addresses.LOADING
                    )
                }
                if (outline != null && !many) fetchAddresses(tx)
            } catch (error: RpcException) {
                _state.update { it.copy(tx = null, txBusy = false, txError = describeBlockError(error, place.height.toString())) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(tx = null, txBusy = false, txError = error.message ?: "Lookup failed.") }
            }
        }
    }

    /** Fetches the addresses of the transaction on the screen, after it was not done by itself or did not work. */
    fun loadAddresses() {
        val tx = _state.value.tx?.takeIf { it.place != null && !it.complete } ?: return
        txJob?.cancel()
        txJob = scope.launch {
            _state.update { it.copy(txAddresses = Addresses.LOADING) }
            fetchAddresses(tx)
        }
    }

    /** Everything else about [tx] is on the screen already, so a place that cannot be reached is no failure. */
    private suspend fun fetchAddresses(tx: TxSummary) {
        val place = tx.place!!
        val whole = try {
            val archive = ArchivePlaces.opened!!
            val stored = archive.transaction(place.height, place.txIndex)
            withAddresses(tx, stored, archive.spentCoins(stored), network())
        } catch (_: IOException) {
            null
        } catch (_: ArchiveFormatException) {
            null
        }
        currentCoroutineContext().ensureActive()
        _state.update { if (whole != null) it.copy(tx = whole, txAddresses = Addresses.HERE) else it.copy(txAddresses = Addresses.AWAY) }
    }

    private fun network() = NodeController.settings.state.value.network

    fun lookupTransaction(txid: String = _state.value.txQuery, blockHash: String? = null) {
        placeOf(txid)?.let { return lookupPlaced(it) }
        val text = txid.trim().lowercase()
        if (text.isEmpty()) {
            _state.update { it.copy(txError = "Enter a transaction id.", tx = null) }
            return
        }
        if (text.length != 64 || !RawTransaction.isHex(text)) {
            _state.update {
                it.copy(
                    tx = null,
                    txError = "A transaction id is 64 hexadecimal characters (${text.length} entered)."
                )
            }
            return
        }
        // When the lookup is pinned to a block, that block's hash is held to the
        // same rule: the value goes into an RPC as the block to look in, and a
        // truncated hash would be a lookup that fails with a message about the
        // node rather than about the input (versionCode 29).
        val pinned = blockHash?.trim()?.takeIf { it.isNotEmpty() }
        if (pinned != null && (pinned.length != 64 || !RawTransaction.isHex(pinned))) {
            _state.update {
                it.copy(
                    tx = null,
                    txError = "A block hash is 64 hexadecimal characters (${pinned.length} entered)."
                )
            }
            return
        }
        val client = NodeController.client()
        if (client == null) {
            _state.update { it.copy(txError = "Start the node before looking up transactions.", tx = null) }
            return
        }
        txJob?.cancel()
        txJob = scope.launch {
            _state.update { it.copy(txBusy = true, txError = null, txNote = null, txQuery = text, txAddresses = Addresses.HERE) }
            try {
                ArchivePlaces.own.withTxid(Hashes.fromHex(text).reversedArray())?.let { own ->
                    val tx = owned(own, client.blockCount(), 0, network())
                    _state.update { it.copy(tx = tx, txBusy = false) }
                    return@launch
                }
                val json = client.rawTransaction(text, pinned?.lowercase())
                val tx = TxSummary.from(json)
                _state.update {
                    it.copy(
                        tx = tx,
                        txBusy = false,
                        txError = null,
                        txNote = if (tx.inMempool) "Unconfirmed: this transaction is in the mempool." else null
                    )
                }
            } catch (error: RpcException) {
                _state.update { it.copy(tx = null, txBusy = false, txError = describeTransactionError(error)) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(tx = null, txBusy = false, txError = error.message ?: "Lookup failed.") }
            }
        }
    }

    /**
     * Decodes the pasted transaction and asks the node whether it would accept
     * it - and opens the confirmation instead of sending it.
     *
     * Nothing leaves the app on this call: BROADCAST now ends with a dialog that
     * shows every output, the total, the fee and the virtual size, and
     * [confirmBroadcast] is the only path to `sendrawtransaction`. That is the
     * difference between the button the user pressed and the transaction that
     * spends their coins (versionCode 29).
     */
    fun broadcast(input: String = _state.value.broadcastInput) {
        val parsed = RawTransaction.parse(input)
        if (parsed is RawTransaction.Parsed.Invalid) {
            _state.update { it.copy(broadcastError = parsed.reason, broadcastTxid = null, broadcastReview = null) }
            return
        }
        val hex = (parsed as RawTransaction.Parsed.Valid).hex
        val client = NodeController.client()
        if (client == null) {
            _state.update { it.copy(broadcastError = "Start the node before broadcasting.", broadcastTxid = null) }
            return
        }
        broadcastJob?.cancel()
        broadcastJob = scope.launch {
            _state.update {
                it.copy(
                    broadcastBusy = true,
                    broadcastReviewBusy = true,
                    broadcastError = null,
                    broadcastTxid = null,
                    broadcastNote = null,
                    broadcastReview = null,
                    broadcastInput = hex
                )
            }
            try {
                val decoded = client.decodeRawTransaction(hex)
                val accept = client.testMempoolAccept(hex)
                val review = BroadcastReview.from(hex, decoded, accept)
                if (!review.accepted) {
                    // The node has already said it will not take this transaction:
                    // sending it would only return the same reason, so the reason
                    // is the answer and no confirmation is offered.
                    _state.update {
                        it.copy(
                            broadcastBusy = false,
                            broadcastReviewBusy = false,
                            broadcastReview = null,
                            broadcastError = review.rejectReason ?: "This node would not accept the transaction."
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastReviewBusy = false,
                        broadcastReview = review
                    )
                }
            } catch (error: RpcException) {
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastReviewBusy = false,
                        broadcastReview = null,
                        broadcastError = error.message ?: "The node could not read this transaction."
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastReviewBusy = false,
                        broadcastReview = null,
                        broadcastError = error.message ?: "The transaction could not be checked."
                    )
                }
            }
        }
    }

    /** Closes the confirmation without sending anything. */
    fun cancelBroadcastReview() {
        _state.update { it.copy(broadcastReview = null) }
    }

    /** Sends the transaction the open confirmation describes. */
    fun confirmBroadcast() {
        val review = _state.value.broadcastReview ?: return
        val client = NodeController.client()
        if (client == null) {
            _state.update {
                it.copy(broadcastReview = null, broadcastError = "Start the node before broadcasting.")
            }
            return
        }
        broadcastJob?.cancel()
        broadcastJob = scope.launch {
            _state.update {
                it.copy(
                    broadcastReview = null,
                    broadcastBusy = true,
                    broadcastError = null,
                    broadcastTxid = null,
                    broadcastNote = null
                )
            }
            try {
                val txid = client.sendRawTransaction(review.hex)
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastTxid = txid,
                        broadcastError = null,
                        broadcastNote = "Accepted by this node and relayed to its peers."
                    )
                }
                NodeController.refreshOnceNow()
            } catch (error: RpcException) {
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastTxid = null,
                        broadcastError = error.message ?: "The node rejected this transaction."
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        broadcastBusy = false,
                        broadcastTxid = null,
                        broadcastError = error.message ?: "Broadcast failed."
                    )
                }
            }
        }
    }

    /** So many addresses are fetched without being asked. Each can take a request of its own. */
    private const val MANY_ADDRESSES = 60

    private fun isPruned(error: RpcException): Boolean {
        val message = error.message.orEmpty()
        return (error.code == -1 && message.contains("pruned", true)) ||
            message.contains("Block not available", true)
    }

    private fun describeBlockError(error: RpcException, query: String): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("pruned", true) ->
                "That block is no longer on the phone, and its header could not be read either. Try a recent block."
            message.contains("Block not found", true) ->
                "This node does not know block $query. It may not have reached that height yet."
            message.contains("out of range", true) ->
                "Height $query is above this node's chain tip. The newest block is " +
                    formatNumber(NodeController.state.value.blocks) + "."
            message.contains("not in active chain", true) ||
                message.contains("not on the main chain", true) ->
                "Block $query is not part of the active chain (a stale block of an old fork)."
            else -> message.ifBlank { "Block lookup failed." }
        }
    }

    private fun describeTransactionError(error: RpcException): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("No such mempool transaction", true) || message.contains("-txindex", true) ->
                "This node cannot find that transaction by id alone. It keeps no list of all ids. Unconfirmed " +
                    "transactions and those of your registered descriptor are found by id, any other through its " +
                    "block: open the block and tap the transaction there, or enter its place, for example 800000:5."
            message.contains("No such mempool or blockchain transaction", true) ->
                "The node has no transaction with that id. Check the id, or look it up from its block."
            message.contains("hash must be of length 64", true) ->
                "A transaction id is 64 hexadecimal characters."
            else -> message.ifBlank { "Transaction lookup failed." }
        }
    }

    private fun formatNumber(value: Long): String =
        java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(value)
}

/** What the block field means. The tests ask this directly. */
internal sealed class BlockQuery {
    data class Height(val height: Long) : BlockQuery()
    data class Hash(val hash: String) : BlockQuery()
    data class Invalid(val reason: String) : BlockQuery()
}

/**
 * Reads the block field: a height, a 64-character hash, or neither.
 *
 * The hash is tested first and on its own (versionCode 29). A 64-character
 * string made only of hexadecimal digits is a block hash even when every one of
 * them is a decimal digit, and the height test came first before this: such a
 * hash was read as a height, failed to fit in a `Long`, and was answered "that
 * height is too large" for input that was never a height.
 */
internal fun blockQueryOf(text: String): BlockQuery {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return BlockQuery.Invalid("Enter a block height or a block hash.")
    if (trimmed.length == 64 && RawTransaction.isHex(trimmed)) {
        return BlockQuery.Hash(trimmed.lowercase())
    }
    if (trimmed.all(Char::isDigit)) {
        val height = trimmed.toLongOrNull()
        return if (height == null) {
            BlockQuery.Invalid("That height is too large.")
        } else {
            BlockQuery.Height(height)
        }
    }
    return BlockQuery.Invalid(
        "A block hash is 64 hexadecimal characters. Enter a height (for example 976721) " +
            "or a full hash."
    )
}
