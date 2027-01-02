package com.corejbh.pocketcorelite.node

/** One block, either fully loaded or header-only when its body was pruned. */
data class BlockInfo(
    val hash: String,
    val height: Long,
    val confirmations: Long,
    val time: Long,
    val version: Long,
    val merkleRoot: String,
    val nonce: Long,
    val bits: String,
    val difficulty: Double,
    val previousHash: String?,
    val nextHash: String?,
    val size: Long?,
    val strippedSize: Long?,
    val weight: Long?,
    val txCount: Int,
    val headerOnly: Boolean,
    val transactions: List<TxSummary>,
    /** It has left Bitcoin Core: what is shown is what the phone keeps of every archived block. */
    val archived: Boolean = false
)

/** A transaction's block and its number there, counted from 0. */
data class TxPlace(val height: Long, val index: Int)

/** Whether the addresses of an archived transaction are on the screen, or still in the archive's place. */
enum class Addresses { HERE, LOADING, AWAY, ASK }

/** One of the registered descriptor's transactions. */
data class OwnTx(val place: TxPlace, val txid: String, val time: Long, val changeSats: Long)

data class OwnTxs(val registered: Boolean = false, val since: Long = -1, val entries: List<OwnTx> = emptyList())

data class TxInput(
    val prevTxid: String,
    val address: String?,
    val valueSats: Long?,
    val coinbase: Boolean,
    /** Output [vout] of the transaction at [from], when the place is what is known of it. */
    val from: TxPlace? = null,
    val vout: Int = -1,
    val type: String? = null
)

data class TxOutput(
    val index: Int,
    val address: String?,
    val valueSats: Long,
    val type: String?
)

/** A transaction as the explorer shows it. Amounts are satoshis. */
data class TxSummary(
    val txid: String,
    val version: Long,
    val size: Long,
    val vsize: Long,
    val weight: Long,
    val locktime: Long,
    val confirmations: Long,
    val blockTime: Long?,
    val inMempool: Boolean,
    val inputs: List<TxInput>,
    val outputs: List<TxOutput>,
    val totalOutSats: Long,
    val feeSats: Long?,
    val place: TxPlace? = null,
    val complete: Boolean = true
) {
    val inputCount: Int get() = inputs.size
    val outputCount: Int get() = outputs.size
}

/** What the user checks before a raw transaction is sent. */
data class BroadcastReview(
    val txid: String,
    val outputs: List<TxOutput>,
    val totalOutSats: Long,
    val feeSats: Long?,
    val vsize: Long
)

/** The three cards of the EXPLORE tab: their fields, and the node's answers. */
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
    val txAddresses: Addresses = Addresses.HERE,
    val own: OwnTxs = OwnTxs(),
    val broadcastInput: String = "",
    val broadcastBusy: Boolean = false,
    val broadcastReview: BroadcastReview? = null,
    val broadcastReviewBusy: Boolean = false,
    val broadcastTxid: String? = null,
    val broadcastError: String? = null,
    val broadcastNote: String? = null
)
