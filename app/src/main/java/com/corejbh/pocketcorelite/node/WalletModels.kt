package com.corejbh.pocketcorelite.node

/** One unspent output a descriptor scan found. */
data class ScannedUtxo(
    val txid: String,
    val vout: Int,
    val address: String?,
    val amountSats: Long
)

data class ScanResult(
    val height: Long,
    val totalAmountSats: Long,
    val utxos: List<ScannedUtxo>
)

/** The watch-only descriptor card. */
data class DescriptorState(
    val input: String = "",
    val normalized: String? = null,
    val note: String? = null,
    val busy: Boolean = false,
    val progress: Double = 0.0,
    val error: String? = null,
    val result: ScanResult? = null
)
