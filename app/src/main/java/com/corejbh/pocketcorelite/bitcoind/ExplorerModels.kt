package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.core.TxRef
import org.json.JSONArray
import org.json.JSONObject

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
    /** The block has left Bitcoin Core. What is shown of it is what the phone keeps of every archived block. */
    val archived: Boolean = false
) {
    companion object {
        fun fromBlock(json: JSONObject): BlockInfo {
            val transactions = json.optJSONArray("tx")
            return BlockInfo(
                hash = json.optString("hash"),
                height = json.optLong("height"),
                confirmations = json.optLong("confirmations"),
                time = json.optLong("time"),
                version = json.optLong("version"),
                merkleRoot = json.optString("merkleroot"),
                nonce = json.optLong("nonce"),
                bits = json.optString("bits"),
                difficulty = json.optDouble("difficulty", 0.0),
                previousHash = json.optStringOrNull("previousblockhash"),
                nextHash = json.optStringOrNull("nextblockhash"),
                size = json.optLongOrNull("size"),
                strippedSize = json.optLongOrNull("strippedsize"),
                weight = json.optLongOrNull("weight"),
                txCount = json.optInt("nTx", transactions?.length() ?: 0),
                headerOnly = false,
                // Every transaction listed here is part of this confirmed block:
                // `getblock` does not repeat the block hash or the confirmation
                // count inside each entry, so [TxSummary.from] alone would read
                // them as mempool transactions and the explorer would label a
                // block's contents "MEMPOOL".
                transactions = TxSummary.list(transactions).map { it.copy(inMempool = false) }
            )
        }

        fun fromHeader(json: JSONObject): BlockInfo = BlockInfo(
            hash = json.optString("hash"),
            height = json.optLong("height"),
            confirmations = json.optLong("confirmations"),
            time = json.optLong("time"),
            version = json.optLong("version"),
            merkleRoot = json.optString("merkleroot"),
            nonce = json.optLong("nonce"),
            bits = json.optString("bits"),
            difficulty = json.optDouble("difficulty", 0.0),
            previousHash = json.optStringOrNull("previousblockhash"),
            nextHash = json.optStringOrNull("nextblockhash"),
            size = null,
            strippedSize = null,
            weight = null,
            txCount = json.optInt("nTx", 0),
            headerOnly = true,
            transactions = emptyList()
        )
    }
}

/**
 * One input of a transaction, resolved as far as the node can resolve it.
 *
 * [valueSats] is the amount in satoshis, the unit the fee is computed in (see
 * [BtcAmount]); [value] is the same amount in BTC for the screen.
 */
data class TxInput(
    val prevTxid: String,
    val previousOutput: Int,
    val address: String?,
    val valueSats: Long?,
    val coinbase: Boolean,
    /** Where the coin was made, when that is what is known of it. */
    val from: TxRef? = null,
    val type: String? = null
) {
    /** Amount of the spent output in BTC, or null when Core did not resolve it. */
    val value: Double? get() = valueSats?.let { BtcAmount.toBtc(it) }

    companion object {
        fun from(json: JSONObject): TxInput {
            val coinbase = json.has("coinbase") || json.optBoolean("is_coinbase", false)
            val prevout = json.optJSONObject("prevout")
            val script = prevout?.optJSONObject("scriptPubKey")
            return TxInput(
                prevTxid = json.optString("txid", if (coinbase) "Coinbase" else ""),
                previousOutput = json.optInt("vout", -1),
                address = script?.addressText(),
                valueSats = prevout?.let { BtcAmount.fromJson(it, "value") },
                coinbase = coinbase
            )
        }
    }
}

/**
 * One output of a transaction.
 *
 * Like [TxInput], the amount is kept in satoshis ([valueSats]) and shown in BTC
 * ([value]): a `Double` per output added up across a transaction is where the
 * total and the fee used to drift.
 */
data class TxOutput(
    val index: Int,
    val address: String?,
    val valueSats: Long,
    val type: String?,
    val scriptHex: String?
) {
    /** Amount in BTC. */
    val value: Double get() = BtcAmount.toBtc(valueSats)

    companion object {
        fun from(json: JSONObject): TxOutput {
            val script = json.optJSONObject("scriptPubKey")
            return TxOutput(
                index = json.optInt("n"),
                address = script?.addressText(),
                // An output without a readable value counts as zero: the total
                // then understates rather than inventing an amount.
                valueSats = BtcAmount.fromJson(json, "value") ?: 0L,
                type = script?.optStringOrNull("type"),
                scriptHex = script?.optStringOrNull("hex")
            )
        }
    }
}

/** A transaction as shown in the explorer. */
data class TxSummary(
    val txid: String,
    val version: Long,
    val size: Long,
    val vsize: Long,
    val weight: Long,
    val locktime: Long,
    val confirmations: Long,
    val blockHash: String?,
    val blockTime: Long?,
    val inMempool: Boolean,
    val inputs: List<TxInput>,
    val outputs: List<TxOutput>,
    /** Sum of the outputs, in satoshis - the total the fee is subtracted from. */
    val totalOutSats: Long,
    /** Input total minus output total, in satoshis; null when a prevout is missing. */
    val feeSats: Long?,
    val isCoinbase: Boolean,
    /** Its block and its number there, for a transaction that has left Bitcoin Core. */
    val place: TxRef? = null,
    /** False while version and locktime are not known either. */
    val complete: Boolean = place == null || txid.isNotEmpty()
) {
    val inputCount: Int get() = inputs.size
    val outputCount: Int get() = outputs.size

    /** Sum of the outputs, in BTC. */
    val totalOut: Double get() = BtcAmount.toBtc(totalOutSats)

    /** Fee in BTC, derived from [feeSats]. */
    val fee: Double? get() = feeSats?.let { BtcAmount.toBtc(it) }

    companion object {
        fun from(json: JSONObject): TxSummary {
            val inputs = buildList {
                val array = json.optJSONArray("vin") ?: JSONArray()
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { add(TxInput.from(it)) }
                }
            }
            val outputs = buildList {
                val array = json.optJSONArray("vout") ?: JSONArray()
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { add(TxOutput.from(it)) }
                }
            }
            // Integer satoshi arithmetic ([BtcAmount]): outputs are summed, and
            // the fee is the inputs' total minus that sum, with no binary
            // fraction to round. A transaction whose prevouts are exactly its
            // outputs therefore has a fee of 0 sat, not of -5e-17 BTC.
            val totalOutSats = outputs.sumOf { it.valueSats }
            val feeSats = if (inputs.isNotEmpty() && inputs.all { it.valueSats != null && !it.coinbase }) {
                inputs.sumOf { it.valueSats!! } - totalOutSats
            } else {
                // A prevout the node could not resolve leaves the inputs' total
                // unknown, so there is no fee to show rather than a wrong one.
                null
            }
            val confirmations = json.optLong("confirmations")
            val blockHash = json.optStringOrNull("blockhash")
            return TxSummary(
                txid = json.optString("txid"),
                version = json.optLong("version"),
                size = json.optLong("size"),
                vsize = json.optLong("vsize", json.optLong("size")),
                weight = json.optLong("weight"),
                locktime = json.optLong("locktime"),
                confirmations = confirmations,
                blockHash = blockHash,
                blockTime = json.optLongOrNull("blocktime") ?: json.optLongOrNull("time"),
                // "No block hash" and "zero confirmations" both mean the node is
                // not calling this transaction confirmed. The old test asked only
                // whether both keys were *absent*, so a reply that carried
                // `"blockhash": null` or `"confirmations": 0` was labelled a
                // confirmed transaction with no block - and the screen showed it
                // as a mined one (versionCode 29).
                inMempool = blockHash == null || confirmations <= 0L,
                inputs = inputs,
                outputs = outputs,
                totalOutSats = totalOutSats,
                feeSats = feeSats,
                isCoinbase = inputs.any { it.coinbase }
            )
        }

        /** Verbatim list order is the block's transaction order. */
        fun list(array: JSONArray?): List<TxSummary> {
            if (array == null) return emptyList()
            return buildList {
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { add(from(it)) }
                }
            }
        }
    }
}

/** One unspent output found by a watch-only descriptor scan. */
data class ScannedUtxo(
    val txid: String,
    val vout: Int,
    val scriptHex: String?,
    /** The output's value in satoshis: the arithmetic the balance is made of. */
    val amountSats: Long,
    val height: Long,
    val descriptor: String?
) {
    /**
     * The same amount in BTC, for the display helpers.
     *
     * The value itself is never kept as a `Double`: `scantxoutset` reports a
     * decimal text, it is parsed once into satoshis ([BtcAmount]), and the total
     * the card shows is a sum of those integers. Summing the doubles instead left
     * a balance that could differ from the wallet's own by a satoshi or two
     * (versionCode 29).
     */
    val amount: Double get() = BtcAmount.toBtc(amountSats)

    /**
     * `scantxoutset` reports the script as hex, so the address is rendered here
     * for the network the node runs on.
     */
    fun address(network: BitcoinNetwork): String? {
        val resolved = scriptHex?.let { AddressCodec.fromScriptPubKey(it, network) }
        if (resolved != null) return resolved
        val desc = descriptor ?: return null
        if (desc.startsWith("addr(")) return desc.removePrefix("addr(").substringBefore(')')
        return null
    }

    companion object {
        fun list(array: JSONArray?): List<ScannedUtxo> {
            if (array == null) return emptyList()
            return buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val script = item.opt("scriptPubKey")
                    val hex = when (script) {
                        is String -> script
                        is JSONObject -> script.optStringOrNull("hex")
                        else -> null
                    }
                    add(
                        ScannedUtxo(
                            txid = item.optString("txid"),
                            vout = item.optInt("vout"),
                            scriptHex = hex,
                            amountSats = BtcAmount.fromJson(item, "amount") ?: 0L,
                            height = item.optLong("height"),
                            descriptor = item.optStringOrNull("desc")
                        )
                    )
                }
            }.sortedByDescending { it.amountSats }
        }
    }
}

/** Result of `scantxoutset` for one or more watch-only descriptors. */
data class ScanResult(
    val success: Boolean,
    val txouts: Long,
    val height: Long,
    val bestBlock: String,
    /** Total of the unspent outputs, in satoshis; the card's figure is derived from it. */
    val totalAmountSats: Long,
    val utxos: List<ScannedUtxo>
) {
    /** The same total in BTC, for the display helpers. */
    val totalAmount: Double get() = BtcAmount.toBtc(totalAmountSats)

    companion object {
        fun from(json: JSONObject): ScanResult {
            val utxos = ScannedUtxo.list(json.optJSONArray("unspents"))
            // Core reports `total_amount` as a decimal; when it is missing, the
            // sum of the outputs it did report is the same figure counted here, in
            // satoshis rather than in a sum of doubles.
            val total = BtcAmount.fromJson(json, "total_amount")
                ?: BtcAmount.fromJson(json, "total_unspent_amount")
                ?: utxos.sumOf { it.amountSats }
            return ScanResult(
                success = json.optBoolean("success", true),
                txouts = json.optLong("txouts"),
                height = json.optLong("height"),
                bestBlock = json.optString("bestblock"),
                totalAmountSats = total,
                utxos = utxos
            )
        }
    }
}

/**
 * What the broadcast card shows before anything is sent.
 *
 * BROADCAST used to call `sendrawtransaction` on the press: a pasted raw
 * transaction is exactly the kind of thing a user cannot read by eye, and a
 * wrong one sends real coins to an address nobody checked. The node is therefore
 * asked to decode the transaction and to validate it against the mempool first,
 * and this object is the whole of what the confirmation dialog shows - the
 * outputs with their addresses and amounts, the total, the fee and the virtual
 * size - built from the node's own answers (versionCode 29).
 *
 * It is pure data with a pure [from]: both the dialog's contents and the decision
 * not to offer a transaction the node has already refused are unit tested without
 * a daemon.
 */
data class BroadcastReview(
    /** The normalized hex that will be sent if the user confirms. */
    val hex: String,
    val txid: String,
    val outputs: List<TxOutput>,
    val totalOutSats: Long,
    /** Null when the node did not report a fee for this transaction. */
    val feeSats: Long?,
    val vsize: Long,
    /** True when the node would accept this transaction into its mempool. */
    val accepted: Boolean,
    /** The node's own reason when [accepted] is false. */
    val rejectReason: String?
) {
    companion object {
        /**
         * Builds the review from `decoderawtransaction` and `testmempoolaccept`.
         *
         * The outputs and their total come from the decoded transaction ([TxSummary]);
         * the fee and the size come from the mempool test, because a decoded raw
         * transaction does not carry the outputs it spends and so has no fee of its
         * own. A node that answered neither leaves the transaction without a
         * review rather than with an invented one.
         */
        fun from(hex: String, decoded: JSONObject, accept: JSONObject): BroadcastReview {
            val summary = TxSummary.from(decoded)
            val vsize = accept.optLong("vsize", summary.vsize)
            val feeSats = accept.optJSONObject("fees")?.let { BtcAmount.fromJson(it, "base") }
            val allowed = accept.optBoolean("allowed", false)
            val reason = accept.optStringOrNull("reject-reason")
            return BroadcastReview(
                hex = hex,
                txid = accept.optStringOrNull("txid") ?: summary.txid,
                outputs = summary.outputs,
                totalOutSats = summary.totalOutSats,
                feeSats = feeSats,
                vsize = vsize,
                accepted = allowed && reason == null,
                rejectReason = reason
            )
        }
    }
}

/** Descriptor description returned by `getdescriptorinfo`. */
data class DescriptorInfo(
    val descriptor: String,
    val isRange: Boolean,
    val isSolvable: Boolean,
    val hasPrivateKeys: Boolean,
    /**
     * The single-path descriptors a multipath descriptor (`<0;1>`) stands for.
     *
     * Core 32 answers `getdescriptorinfo` with this list, and it is what the
     * local Electrum server registers: `deriveaddresses` on a multipath
     * descriptor returns only the first path, so the branches have to be asked
     * for one at a time. Empty for an ordinary descriptor.
     */
    val expansion: List<String> = emptyList()
) {
    companion object {
        fun from(json: JSONObject) = DescriptorInfo(
            descriptor = json.optString("descriptor"),
            isRange = json.optBoolean("isrange"),
            isSolvable = json.optBoolean("issolvable"),
            hasPrivateKeys = json.optBoolean("hasprivatekeys"),
            expansion = json.optJSONArray("multipath_expansion")?.let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        array.optString(index, "").takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }.orEmpty()
        )
    }
}

/** JSON helpers that keep the parsers readable. */
internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key, "")
    return value.ifBlank { null }
}

internal fun JSONObject.optLongOrNull(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return optLong(key)
}

/** The single address of a scriptPubKey, however this Core version reports it. */
internal fun JSONObject.addressText(): String? {
    optStringOrNull("address")?.let { return it }
    val addresses = optJSONArray("addresses")
    if (addresses != null && addresses.length() > 0) return addresses.optString(0, "").ifBlank { null }
    val desc = optStringOrNull("desc")
    if (desc != null && desc.startsWith("addr(")) {
        return desc.removePrefix("addr(").substringBefore(')')
    }
    return null
}
