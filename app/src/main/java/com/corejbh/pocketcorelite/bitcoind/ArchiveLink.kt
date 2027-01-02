package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.chain.CoreLink
import com.corejbh.pocketcorelite.core.Hashes
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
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

    /** Blocks up to here are deep enough to ask for them ahead of time. */
    @Volatile
    private var deep = -1L

    override fun tip(): Long = ask { client.blockCount() }.also { deep = it - DEEP }

    override fun isCatchingUp(): Boolean = ask { client.blockchainInfo().initialBlockDownload }

    /**
     * Only asked for blocks that are at least two days deep, so what was answered once stays true.
     * They are asked for one after another, so the next ones are fetched with each.
     */
    override fun hashAt(height: Long): ByteArray = synchronized(hashes) {
        hashes[height] ?: run {
            val heights = height..maxOf(height, minOf(deep, height + AHEAD - 1))
            ask { client.blockHashes(heights) }.forEachIndexed { at, hash -> hashes[height + at] = Hashes.fromHex(hash).reversedArray() }
            hashes.getValue(height)
        }
    }

    override fun newestHashes(heights: LongRange): List<ByteArray> =
        ask { client.blockHashes(heights) }.map { Hashes.fromHex(it).reversedArray() }

    override fun prune(height: Long) {
        ask { client.pruneBlockchain(height) }
    }

    override fun writeCoins(): Boolean = ask { client.writeCoins() }

    override fun setNetwork(active: Boolean) = ask { network(active) }

    override fun otherBytes(): Long {
        shortenLog()
        return dataDirectory.walk()
            .onEnter { it == dataDirectory || it.name !in OTHER_NETWORKS }
            .filter { it.isFile && !(it.parentFile?.name == "blocks" && (it.name.startsWith("blk") || it.name.startsWith("rev"))) }
            .sumOf { it.length() }
    }

    /**
     * Core shortens its log only when it starts, and it counts toward the phone's limit like
     * everything else. In the weeks of a first sync it would take room from the blocks. Core
     * always writes at the end of the file, so it goes on at the new one.
     */
    private fun shortenLog() {
        val log = File(dataDirectory, "debug.log")
        if (log.length() > MOST_LOG) runCatching { RandomAccessFile(log, "rw").use { it.setLength(0) } }
    }

    private companion object {
        const val REMEMBERED = 1024
        /** So many hashes are asked for at once. Fewer than are remembered, or the first would be gone before it is used. */
        const val AHEAD = 128
        const val DEEP = 288
        const val MOST_LOG = 50_000_000L
        val OTHER_NETWORKS = BitcoinNetwork.entries.map { it.dataSubdir }.filter { it.isNotEmpty() }.toSet()
    }
}
