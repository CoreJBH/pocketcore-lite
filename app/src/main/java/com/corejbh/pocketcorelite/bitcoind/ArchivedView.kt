package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.archive.OutlineOutput
import com.corejbh.pocketcorelite.archive.OutlineTransaction
import com.corejbh.pocketcorelite.archive.StoredTransaction
import com.corejbh.pocketcorelite.chain.OwnTransaction
import com.corejbh.pocketcorelite.chain.OwnTransactions
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput as RawOutput
import com.corejbh.pocketcorelite.core.TxRef

/** Where the addresses of a transaction that has left Bitcoin Core are. */
enum class Addresses {
    /** On the screen, or not in question because Core gave the whole transaction. */
    HERE,
    LOADING,

    /** In the archive's place, which could not be reached. */
    AWAY,

    /** In the archive's place. So many that they are only fetched when asked for. */
    ASK
}

/** One of the registered wallets' transactions in a list. */
data class OwnEntry(val place: TxRef, val txid: String, val time: Long, val changeSats: Long)

/** The registered wallets' transactions, for the list on EXPLORE. */
data class OwnList(
    /** False when no wallet is registered. */
    val registered: Boolean = false,
    /** Every block from here on was looked through. */
    val since: Long = -1,
    val entries: List<OwnEntry> = emptyList()
)

/** Reads "800000:5", the place of a transaction in the chain. */
internal fun placeOf(text: String): TxRef? {
    val match = Regex("^\\s*#?([0-9]{1,8})\\s*[:/ ]\\s*#?([0-9]{1,6})\\s*$").find(text) ?: return null
    return TxRef(match.groupValues[1].toLong(), match.groupValues[2].toInt())
}

private fun txidText(bytes: ByteArray?): String = bytes?.let { Hashes.hex(it.reversedArray()) }.orEmpty()

/** The fee is known when every spent coin is. */
private fun fee(inputs: List<TxInput>, out: Long): Long? =
    if (inputs.isNotEmpty() && inputs.all { it.valueSats != null && !it.coinbase }) inputs.sumOf { it.valueSats!! } - out else null

/**
 * A transaction as the phone knows it without the archive's place: amounts, and
 * which coins it spent. [coins] are those coins, or null in a list, where nobody looks at them.
 */
internal fun outlined(transaction: OutlineTransaction, coins: List<OutlineOutput?>?, place: TxRef, confirmations: Long, time: Long, blockHash: String): TxSummary {
    val inputs = transaction.inputs.mapIndexed { i, input ->
        TxInput(
            prevTxid = "", previousOutput = input.vout, address = null, valueSats = coins?.getOrNull(i)?.value, coinbase = place.txIndex == 0,
            from = input.parent, type = coins?.getOrNull(i)?.kind?.label
        )
    }
    val outputs = transaction.outputs.mapIndexed { i, output -> TxOutput(i, null, output.value, output.kind.label, null) }
    val total = outputs.sumOf { it.valueSats }
    return TxSummary(
        txid = "", version = 0, size = 0, vsize = 0, weight = 0, locktime = 0, confirmations = confirmations, blockHash = blockHash,
        blockTime = time, inMempool = false, inputs = inputs, outputs = outputs, totalOutSats = total, feeSats = fee(inputs, total),
        isCoinbase = place.txIndex == 0, place = place
    )
}

private fun addressOf(script: ByteArray, network: BitcoinNetwork): String? = AddressCodec.fromScriptPubKey(Hashes.hex(script), network)

/** [view] with the addresses that the archive's place had. */
internal fun withAddresses(view: TxSummary, stored: StoredTransaction, coins: List<RawOutput?>, network: BitcoinNetwork): TxSummary = view.copy(
    inputs = view.inputs.mapIndexed { i, input -> input.copy(address = coins.getOrNull(i)?.let { addressOf(it.scriptPubKey, network) }) },
    outputs = view.outputs.mapIndexed { i, output ->
        output.copy(address = addressOf(stored.outputs[i].scriptPubKey, network), scriptHex = Hashes.hex(stored.outputs[i].scriptPubKey))
    },
    version = stored.version.toLong() and 0xffffffffL,
    locktime = stored.lockTime.toLong() and 0xffffffffL,
    complete = true
)

/** One of the wallet's transactions. All of it is on the phone. [time] is that of the block when the record has none. */
internal fun owned(own: OwnTransaction, tip: Long, time: Long, network: BitcoinNetwork): TxSummary {
    val inputs = own.inputs.map { input ->
        TxInput(
            prevTxid = txidText(input.prevTxid), previousOutput = input.vout, address = input.coin?.let { addressOf(it.scriptPubKey, network) },
            valueSats = input.coin?.value, coinbase = own.place.txIndex == 0, from = input.parent
        )
    }
    val outputs = own.outputs.mapIndexed { i, output -> TxOutput(i, addressOf(output.scriptPubKey, network), output.value, null, Hashes.hex(output.scriptPubKey)) }
    val total = outputs.sumOf { it.valueSats }
    return TxSummary(
        txid = txidText(own.txid), version = own.version.toLong() and 0xffffffffL, size = own.size.toLong(), vsize = (own.weight + 3L) / 4, weight = own.weight.toLong(),
        locktime = own.lockTime.toLong() and 0xffffffffL, confirmations = maxOf(0, tip - own.place.height + 1), blockHash = null,
        blockTime = (if (own.time > 0) own.time else time).takeIf { it > 0 }, inMempool = false, inputs = inputs, outputs = outputs,
        totalOutSats = total, feeSats = fee(inputs, total), isCoinbase = own.place.txIndex == 0, place = own.place
    )
}

internal fun ownList(own: OwnTransactions): OwnList = OwnList(
    registered = own.knows(),
    since = own.since,
    entries = own.all().map { tx ->
        val came = tx.outputs.filter { own.owns(it.scriptPubKey) }.sumOf { it.value }
        val went = tx.inputs.sumOf { input -> input.coin?.takeIf { own.owns(it.scriptPubKey) }?.value ?: 0L }
        OwnEntry(tx.place, txidText(tx.txid), tx.time, came - went)
    }
)
