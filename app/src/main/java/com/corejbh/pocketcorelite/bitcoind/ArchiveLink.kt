package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.chain.CoreLink
import com.corejbh.pocketcorelite.core.Hashes
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking

/** The archiver's questions, asked of the running daemon. Only for the archiver's own threads: every call waits. */
internal class ArchiveLink(
    private val client: RpcClient,
    private val dataDirectory: File,
    /** The network is shared with the thermal guard, so the controller decides. */
    private val network: suspend (Boolean) -> Unit
) : CoreLink {
    private val hashes = object : LinkedHashMap<Long, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > REMEMBERED
    }

    private fun <T> ask(question: suspend () -> T): T = try {
        runBlocking { question() }
    } catch (error: RpcException) {
        throw IOException("Bitcoin Core did not answer: ${error.message}", error)
    }

    override fun tip(): Long = ask { client.blockCount() }

    override fun isCatchingUp(): Boolean = ask { client.blockchainInfo().initialBlockDownload }

    /** Only asked for blocks that are at least two days deep, so what was answered once stays true. */
    override fun hashAt(height: Long): ByteArray = hashes.getOrPut(height) {
        Hashes.fromHex(ask { client.blockHash(height) }).reversedArray()
    }

    override fun prune(height: Long) {
        ask { client.pruneBlockchain(height) }
    }

    override fun writeCoins(): Boolean = ask { client.writeCoins() }

    override fun setNetwork(active: Boolean) = ask { network(active) }

    override fun otherBytes(): Long = dataDirectory.walk()
        .onEnter { it == dataDirectory || it.name !in OTHER_NETWORKS }
        .filter { it.isFile && !(it.parentFile?.name == "blocks" && (it.name.startsWith("blk") || it.name.startsWith("rev"))) }
        .sumOf { it.length() }

    private companion object {
        const val REMEMBERED = 1024
        val OTHER_NETWORKS = BitcoinNetwork.entries.map { it.dataSubdir }.filter { it.isNotEmpty() }.toSet()
    }
}
