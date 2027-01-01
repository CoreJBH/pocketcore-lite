package com.corejbh.pocketcorelite.node

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Everything the four tabs can ask a node to do.
 *
 * The screens call these through [LiteNode.actions], which is null while the
 * build has no node. Every control that would reach one is drawn inert then, so
 * nothing on screen can be pressed without an effect.
 */
interface NodeActions {
    fun start(force: Boolean)
    fun stop()
    fun setPulseVisible(visible: Boolean)
    fun disconnectPeer(address: String)
    fun banPeer(address: String, host: String)

    fun importSnapshot(uri: android.net.Uri, name: String?)
    fun loadSnapshot()
    fun clearSnapshot()
    fun exportSnapshot(uri: android.net.Uri, name: String?)
    fun clearExportResult()

    /** Looks up [query], or the tip when it is null. */
    fun lookupBlock(query: String?)
    fun lookupTransaction(txid: String, blockHash: String?)
    fun reviewBroadcast(hex: String)
    fun confirmBroadcast()
    fun cancelBroadcastReview()

    fun scanDescriptor(input: String)
    fun abortScan()
    fun clearScan()

    fun setElectrumEnabled(enabled: Boolean)
    fun rescanElectrum()
    /** True when the wallet was read and added. */
    fun addElectrumWallet(input: String): Boolean
    fun removeElectrumWallet(id: String)
    fun setEsploraEnabled(enabled: Boolean)
    fun retryEsplora()

    fun changeSettings(change: (NodeSettingsState) -> NodeSettingsState)
    /** True when Orbot answers on its SOCKS port. */
    suspend fun torProxyReachable(): Boolean
    fun rebuildAsFull()
    fun wipeData()
    suspend fun debugLog(lines: Int): String
}

/**
 * The seam between PocketCore's screens and the node Lite does not have yet.
 *
 * The flows start at "no node" and nothing in this build moves them, apart from
 * the text a user types into the EXPLORE fields and the descriptor field.
 */
object LiteNode {

    val actions: NodeActions? = null

    /** Printed where PocketCore explains why its node is not running. */
    const val NOT_INCLUDED_DETAIL =
        "No node in this build yet. The archive on SYNC works."

    private val _state = MutableStateFlow(NodeUiState(detail = NOT_INCLUDED_DETAIL))
    val state: StateFlow<NodeUiState> = _state.asStateFlow()

    private val _explorer = MutableStateFlow(ExplorerState())
    val explorer: StateFlow<ExplorerState> = _explorer.asStateFlow()

    private val _descriptor = MutableStateFlow(DescriptorState())
    val descriptor: StateFlow<DescriptorState> = _descriptor.asStateFlow()

    private val _electrum = MutableStateFlow(ElectrumState())
    val electrum: StateFlow<ElectrumState> = _electrum.asStateFlow()

    private val _esplora = MutableStateFlow(EsploraState())
    val esplora: StateFlow<EsploraState> = _esplora.asStateFlow()

    fun setBlockQuery(text: String) = _explorer.update { it.copy(blockQuery = text) }

    fun setTxQuery(text: String) = _explorer.update { it.copy(txQuery = text) }

    fun setBroadcastInput(text: String) = _explorer.update { it.copy(broadcastInput = text) }

    fun setDescriptorInput(text: String) = _descriptor.update { it.copy(input = text) }
}
