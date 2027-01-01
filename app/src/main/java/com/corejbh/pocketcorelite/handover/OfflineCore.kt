package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.bitcoind.RpcClient
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

/**
 * Bitcoin Core on a folder that nobody else uses, without any network: to look at
 * a state from another phone, or to step back to the height of one.
 *
 * It reads none of the node's own configuration. The password is the one Core
 * makes up by itself for each start and leaves in the folder.
 */
class OfflineCore(private val binary: File, private val data: File, private val extra: List<String> = emptyList()) : AutoCloseable, StateSource {
    private var process: Process? = null
    lateinit var rpc: RpcClient
        private set

    /** Returns when Core answers. Loading the list of blocks takes minutes on a phone. */
    fun start(keepGoing: () -> Boolean = { true }) {
        val cookie = File(data, ".cookie")
        cookie.delete()
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val log = File(data, "offline.log")
        val started = ProcessBuilder(
            listOf(
                binary.path, "-datadir=${data.path}", "-conf=${File(data, "offline.conf").apply { writeText("") }.path}", "-chain=main", "-prune=1",
                "-networkactive=0", "-listen=0", "-dnsseed=0", "-connect=0", "-listenonion=0", "-server=1", "-rpcbind=127.0.0.1",
                "-rpcallowip=127.0.0.1", "-rpcport=$port", "-printtoconsole=0", "-persistmempool=0", "-dbcache=300", "-maxmempool=5"
            ) + extra
        ).redirectErrorStream(true).redirectOutput(log).directory(data).start()
        process = started
        runBlocking {
            while (true) {
                if (!started.isAlive) throw IOException("Bitcoin Core does not open it: " + reason(log))
                if (!keepGoing()) throw Interrupted()
                val secret = cookie.takeIf { it.isFile }?.readText()?.trim()?.split(':', limit = 2)
                if (secret?.size == 2) {
                    rpc = RpcClient(port, secret[0], secret[1])
                    if (runCatching { rpc.blockCount() }.isSuccess) break
                }
                delay(500)
            }
        }
    }

    private fun reason(log: File): String {
        val lines = runCatching { log.readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() }
        return (lines.lastOrNull { it.contains("Error", ignoreCase = true) } ?: lines.lastOrNull() ?: "it ended without a word").take(300)
    }

    override fun tip(): Long = runBlocking { rpc.blockCount() }
    override fun hashAt(height: Long): String = runBlocking { rpc.blockHash(height) }
    override fun coins(): StateSource.Coins = runBlocking {
        rpc.coinsHash().let { StateSource.Coins(it.getLong("height"), it.getString("bestblock"), it.getString("hash_serialized_3")) }
    }

    /**
     * Takes back the blocks above [height], so that the coins are those of that
     * block. Core always goes a few blocks further than it was told to. Returns the
     * hash of the first block taken back: Core holds it for bad until [takeUp].
     */
    fun stepBack(height: Long): String? = runBlocking {
        if (rpc.blockCount() <= height) return@runBlocking null
        val next = rpc.blockHash(height + 1)
        rpc.call("invalidateblock", listOf(next), LONG)
        check(rpc.blockCount() == height) { "Core did not go back to $height" }
        next
    }

    /** Undoes [stepBack]. */
    fun takeUp(block: String) {
        runBlocking { rpc.call("reconsiderblock", listOf(block), LONG) }
    }

    /** The same for every block that is held for bad, whoever said so. Core checks each of them again. */
    fun takeUpAll() {
        val tips = runBlocking { rpc.call("getchaintips", timeoutMs = LONG) as JSONArray }
        for (index in 0 until tips.length()) tips.getJSONObject(index).let { if (it.getString("status") == "invalid") takeUp(it.getString("hash")) }
    }

    /** Core writes everything down before it ends. */
    override fun close() {
        val running = process ?: return
        if (running.isAlive) {
            if (!::rpc.isInitialized || runCatching { runBlocking { rpc.stop() } }.isFailure) running.destroy()
            if (!running.waitFor(10, TimeUnit.MINUTES)) running.destroyForcibly().waitFor()
        }
        process = null
        listOf(".cookie", "offline.conf").forEach { File(data, it).delete() }
    }

    class Interrupted : IOException("stopped")

    private companion object {
        const val LONG = 30 * 60_000
    }
}
