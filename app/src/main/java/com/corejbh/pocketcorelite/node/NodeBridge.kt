package com.corejbh.pocketcorelite.node

import com.corejbh.pocketcorelite.bitcoind.ArchiveProgress
import com.corejbh.pocketcorelite.bitcoind.DescriptorScanController
import com.corejbh.pocketcorelite.bitcoind.ExplorerController
import com.corejbh.pocketcorelite.bitcoind.NodeConfig
import com.corejbh.pocketcorelite.bitcoind.NodeController
import com.corejbh.pocketcorelite.bitcoind.PortProbe
import com.corejbh.pocketcorelite.core.TxRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.corejbh.pocketcorelite.bitcoind.BlockInfo as CoreBlockInfo
import com.corejbh.pocketcorelite.bitcoind.BitcoinNetwork as CoreNetwork
import com.corejbh.pocketcorelite.bitcoind.DescriptorState as CoreDescriptorState
import com.corejbh.pocketcorelite.bitcoind.ExplorerState as CoreExplorerState
import com.corejbh.pocketcorelite.bitcoind.LivePulse as CorePulse
import com.corejbh.pocketcorelite.bitcoind.NodeSettingsState as CoreSettings
import com.corejbh.pocketcorelite.bitcoind.NodeStatus as CoreStatus
import com.corejbh.pocketcorelite.bitcoind.NodeUiState as CoreState
import com.corejbh.pocketcorelite.bitcoind.PeerInfo as CorePeer
import com.corejbh.pocketcorelite.bitcoind.SyncProfile as CoreProfile
import com.corejbh.pocketcorelite.bitcoind.TxOutput as CoreOutput
import com.corejbh.pocketcorelite.bitcoind.TxSummary as CoreTx

/** Passes what the screens ask for to the node, and nothing else. */
internal object NodeBridge : NodeActions {
    override fun start(force: Boolean) = NodeController.start(force)
    override fun stop() = NodeController.stop()
    override fun setPulseVisible(visible: Boolean) = NodeController.setPulseVisible(visible)
    override fun disconnectPeer(address: String) = NodeController.disconnectPeer(address)
    override fun banPeer(address: String, host: String) = NodeController.banPeer(address, host)
    override fun consumeMessage() = NodeController.consumeMessage()

    override fun lookupBlock(query: String?) =
        if (query == null) ExplorerController.openLatestBlock() else ExplorerController.lookupBlock(query)

    override fun lookupTransaction(txid: String, blockHash: String?) = ExplorerController.lookupTransaction(txid, blockHash)
    override fun openTransaction(place: TxPlace) = ExplorerController.lookupPlaced(TxRef(place.height, place.index))
    override fun loadAddresses() = ExplorerController.loadAddresses()
    override fun reviewBroadcast(hex: String) = ExplorerController.broadcast(hex)
    override fun confirmBroadcast() = ExplorerController.confirmBroadcast()
    override fun cancelBroadcastReview() = ExplorerController.cancelBroadcastReview()

    override fun scanDescriptor(input: String) = DescriptorScanController.scan(input)
    override fun abortScan() = DescriptorScanController.abort()
    override fun forgetDescriptor() = DescriptorScanController.forget()
    override fun clearScan() = DescriptorScanController.clearResult()

    override fun changeSettings(change: (NodeSettingsState) -> NodeSettingsState) {
        NodeController.changeSettings { stored ->
            val next = change(stored.toScreen())
            stored.copy(
                network = CoreNetwork.fromName(next.network.name), pruneMb = next.pruneMb, wifiOnly = next.wifiOnly,
                chargingOnly = next.chargingOnly, torProxy = next.torProxy,
                syncProfile = CoreProfile.fromName(next.syncProfile.name), thermalGuard = next.thermalGuard
            )
        }
    }

    override suspend fun torProxyReachable(): Boolean = withContext(Dispatchers.IO) { PortProbe.isListening(NodeConfig.TOR_PROXY_PORT) }
    override fun rebuildAsFull() = NodeController.rebuildChainAsFull()
    override fun wipeData() = NodeController.wipeNodeData()
    override suspend fun debugLog(lines: Int): String = withContext(Dispatchers.IO) { NodeController.debugLog(lines) }
}

internal fun CoreSettings.toScreen() = NodeSettingsState(
    network = BitcoinNetwork.valueOf(network.name), pruneMb = pruneMb, wifiOnly = wifiOnly, chargingOnly = chargingOnly,
    torProxy = torProxy, syncProfile = SyncProfile.valueOf(syncProfile.name), thermalGuard = thermalGuard,
    follows = follows
)

private fun CoreStatus.toScreen() = when (this) {
    CoreStatus.STOPPED -> NodeStatus.STOPPED
    CoreStatus.WAITING -> NodeStatus.WAITING
    CoreStatus.STARTING -> NodeStatus.STARTING
    CoreStatus.RUNNING -> NodeStatus.RUNNING
    CoreStatus.STOPPING -> NodeStatus.STOPPING
    CoreStatus.ERROR -> NodeStatus.ERROR
}

internal fun CoreState.toScreen(archive: ArchiveProgress) = NodeUiState(
    status = status.toScreen(),
    detail = detail,
    config = config.toScreen(),
    blockchain = blockchain?.let {
        BlockchainInfo(
            it.chain, it.blocks, it.headers, it.verificationProgress, it.initialBlockDownload, it.sizeOnDisk,
            it.pruned, it.pruneHeight, it.bestBlockHash, it.difficulty
        )
    },
    network = network?.let { NetworkInfo(it.subversion, it.protocolVersion, it.connections) },
    peers = peers.map { it.toScreen() },
    chainStates = chainStates.map { ChainStateInfo(it.name, it.blocks, it.verificationProgress, it.snapshot, it.validated, it.baseHash) },
    binaryVersion = binaryVersion,
    pid = pid,
    message = message,
    portNote = portNote,
    serviceError = serviceError,
    pulse = pulse.toScreen(),
    thermal = ThermalStatus(thermal.enabled, thermal.reading.batteryCelsius, ThermalPhase.valueOf(thermal.state.phase.name)),
    archive = archive
)

private fun CorePeer.toScreen() = PeerInfo(
    nodeId, address, userAgent, inbound, pingMs, bytesReceived, bytesSent, connectionSeconds, services, version, permissions,
    country, countryName
)

private fun CorePulse.toScreen() = LivePulse(
    samples = samples, scale = scale, inBps = inBps, outBps = outBps, txPerSecond = txPerSecond,
    peers = peers.mapValues { (_, peer) -> PeerPulse(peer.inBps, peer.outBps, peer.lastActivityAt) },
    events = events.map {
        PulseEvent(
            PulseKind.valueOf(it.kind.name), PulseDirection.valueOf(it.direction.name), it.peerId, it.peerAddress,
            it.bytes, it.hash, it.blockHeight, it.pingMs, it.count
        )
    },
    updatedAt = updatedAt
)

private fun TxRef.toScreen() = TxPlace(height, txIndex)

private fun CoreOutput.toScreen() = TxOutput(index, address, valueSats, type)

private fun CoreTx.toScreen() = TxSummary(
    txid, version, size, vsize, weight, locktime, confirmations, blockTime, inMempool,
    inputs.map { TxInput(it.prevTxid, it.address, it.valueSats, it.coinbase, it.from?.toScreen(), it.previousOutput, it.type) },
    outputs.map { it.toScreen() }, totalOutSats, feeSats, place?.toScreen(), complete
)

private fun CoreBlockInfo.toScreen() = BlockInfo(
    hash, height, confirmations, time, version, merkleRoot, nonce, bits, difficulty, previousHash, nextHash,
    size, strippedSize, weight, txCount, headerOnly, transactions.map { it.toScreen() }, archived
)

internal fun CoreExplorerState.toScreen() = ExplorerState(
    blockQuery, blockBusy, block?.toScreen(), blockError, blockNote, txQuery, txBusy, tx?.toScreen(), txError, txNote,
    Addresses.valueOf(txAddresses.name), OwnTxs(own.registered, own.since, own.entries.map { OwnTx(it.place.toScreen(), it.txid, it.time, it.changeSats) }),
    broadcastInput, broadcastBusy,
    broadcastReview?.let { review -> BroadcastReview(review.txid, review.outputs.map { it.toScreen() }, review.totalOutSats, review.feeSats, review.vsize) },
    broadcastReviewBusy, broadcastTxid, broadcastError, broadcastNote
)

internal fun CoreDescriptorState.toScreen(network: CoreNetwork) = DescriptorState(
    input, normalized, note, busy, progress, error,
    result?.let { found ->
        ScanResult(found.height, found.totalAmountSats, found.utxos.map { ScannedUtxo(it.txid, it.vout, it.address(network), it.amountSats) })
    }
)
