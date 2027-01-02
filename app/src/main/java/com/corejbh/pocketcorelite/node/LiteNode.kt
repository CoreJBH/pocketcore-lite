package com.corejbh.pocketcorelite.node

import android.content.Context
import com.corejbh.pocketcorelite.bitcoind.DescriptorScanController
import com.corejbh.pocketcorelite.bitcoind.ExplorerController
import com.corejbh.pocketcorelite.bitcoind.NodeController
import com.corejbh.pocketcorelite.place.ArchivePlaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Everything the four tabs can ask the node to do. */
interface NodeActions {
    fun start(force: Boolean)
    fun stop()
    fun setPulseVisible(visible: Boolean)
    fun disconnectPeer(address: String)
    fun banPeer(address: String, host: String)

    fun consumeMessage()

    /** Looks up [query], or the tip when it is null. */
    fun lookupBlock(query: String?)
    fun lookupTransaction(txid: String, blockHash: String?)
    /** Opens a transaction by its place in the chain. */
    fun openTransaction(place: TxPlace)
    /** Fetches the addresses of the transaction on the screen from the archive's place. */
    fun loadAddresses()
    fun reviewBroadcast(hex: String)
    fun confirmBroadcast()
    fun cancelBroadcastReview()

    fun scanDescriptor(input: String)
    fun abortScan()
    fun clearScan()
    /** Forgets the saved descriptor and deletes the transactions kept for it. */
    fun forgetDescriptor()

    fun changeSettings(change: (NodeSettingsState) -> NodeSettingsState)
    /** True when Orbot answers on its SOCKS port. */
    suspend fun torProxyReachable(): Boolean
    fun rebuildAsFull()
    fun wipeData()
    suspend fun debugLog(lines: Int): String
}

/** What the screens read about the node, and what they can ask it to do. */
object LiteNode {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val actions: NodeActions = NodeBridge

    val state: StateFlow<NodeUiState> = combine(NodeController.state, NodeController.archive) { node, archive -> node.toScreen(archive) }
        .stateIn(scope, SharingStarted.Eagerly, NodeUiState())

    val explorer: StateFlow<ExplorerState> = ExplorerController.state.map { it.toScreen() }
        .stateIn(scope, SharingStarted.Eagerly, ExplorerState())

    val descriptor: StateFlow<DescriptorState> = DescriptorScanController.state
        .map { it.toScreen(NodeController.state.value.config.network) }
        .stateIn(scope, SharingStarted.Eagerly, DescriptorState())

    fun attach(context: Context) {
        ArchivePlaces.attach(context)
        NodeController.init(context)
    }

    fun debugLogPath(): String = NodeController.debugLogPath()

    fun setBlockQuery(text: String) = ExplorerController.setBlockQuery(text)

    fun setTxQuery(text: String) = ExplorerController.setTxQuery(text)

    fun setBroadcastInput(text: String) = ExplorerController.setBroadcastInput(text)

    fun setDescriptorInput(text: String) = DescriptorScanController.setInput(text)
}
