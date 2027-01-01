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

/** Where a loopback wallet server stands, as its card draws it. */
enum class ServerPhase { OFF, WAITING_NODE, SCANNING, RUNNING, ERROR }

data class ElectrumWalletView(
    val id: String,
    val shortForm: String,
    val ready: Boolean,
    val satoshis: Long,
    val utxoCount: Int,
    val error: String?
)

data class ElectrumState(
    val enabled: Boolean = false,
    val phase: ServerPhase = ServerPhase.OFF,
    val address: String = "",
    val detail: String? = null,
    val error: String? = null,
    val progress: Double = 0.0,
    val scanHeight: Long = 0,
    val tipHeight: Long = 0,
    val wallets: List<ElectrumWalletView> = emptyList(),
    val utxoCount: Int = 0,
    val satoshis: Long = 0,
    val clients: Int = 0,
    val note: String? = null
) {
    val listening: Boolean get() = address.isNotEmpty()

    companion object {
        const val PRUNED_NOTE =
            "Pruned node: shows current UTXO balance & new activity; pre-snapshot history unavailable"
    }
}

data class EsploraState(
    val enabled: Boolean = false,
    val phase: ServerPhase = ServerPhase.OFF,
    val url: String = "",
    val detail: String? = null,
    val error: String? = null,
    val clients: Int = 0,
    val requests: Long = 0L,
    val tipHeight: Long = 0L
) {
    val listening: Boolean get() = url.isNotEmpty()

    companion object {
        const val PRUNED_NOTE =
            "Pruned node: serves tip blocks, mempool & tracked UTXOs; history before pruned blocks is unavailable"
    }
}
