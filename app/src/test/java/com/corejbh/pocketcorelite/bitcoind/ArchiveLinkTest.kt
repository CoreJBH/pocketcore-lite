package com.corejbh.pocketcorelite.bitcoind

import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveLinkTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = AtomicInteger()
    private val highest = 1_000L

    private fun answer(asked: JSONObject): JSONObject {
        val reply = JSONObject().put("id", asked.get("id")).put("error", JSONObject.NULL)
        return when (asked.getString("method")) {
            "getblockcount" -> reply.put("result", highest)
            else -> asked.getJSONArray("params").getLong(0).let { height ->
                if (height > highest) reply.put("error", JSONObject().put("code", -8).put("message", "Block height out of range"))
                else reply.put("result", "%064x".format(height))
            }
        }
    }

    /** Bitcoin Core as far as these questions go: one connection for each request. The last answer comes first. */
    private val core = thread(isDaemon = true) {
        while (!server.isClosed) runCatching {
            server.accept().use { socket ->
                val input = BufferedInputStream(socket.getInputStream())
                var length = 0
                while (true) {
                    val line = StringBuilder()
                    while (true) input.read().let { if (it == '\n'.code || it < 0) null else it }?.let { line.append(it.toChar()) } ?: break
                    if (line.isBlank()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substring(15).trim().toInt()
                }
                val asked = JSONTokener(String(ByteArray(length) { input.read().toByte() })).nextValue()
                requests.incrementAndGet()
                val text = if (asked is JSONArray) JSONArray((asked.length() - 1 downTo 0).map { answer(asked.getJSONObject(it)) }).toString()
                else answer(asked as JSONObject).toString()
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
            }
        }
    }

    private val link by lazy { ArchiveLink(RpcClient(server.localPort, "user", "password"), folder.root, network = { }, share = { }) }

    @After
    fun stop() = server.close()

    private fun height(hash: ByteArray) = hash.foldIndexed(0L) { at, sum, byte -> if (at < 4) sum or ((byte.toLong() and 0xff) shl (8 * at)) else sum }

    /** A question for each block took longer than everything else that is done with a small one. */
    @Test
    fun manyBlocksAreAskedForAtOnce() {
        assertEquals(highest, link.tip())
        for (height in 0..highest - 288) assertEquals(height, height(link.hashAt(height)))
        for (height in highest - 288 downTo 300) assertEquals(height, height(link.hashAt(height)))
        assertEquals(1 + 6, requests.get())
    }

    /** What is not deep may still change, so it is asked for only when it is needed. */
    @Test
    fun newBlocksAreNotAskedForAheadOfTime() {
        assertEquals(5, height(link.hashAt(5)))
        assertEquals(1, requests.get())
        link.tip()
        assertEquals(900, height(link.hashAt(900)))
        assertEquals(901, height(link.hashAt(901)))
        assertEquals(4, requests.get())
        assertThrows(java.io.IOException::class.java) { link.hashAt(highest + 1) }
    }

    /** The log is only shortened by Core when it starts, and a first sync takes weeks. */
    @Test
    fun theLogDoesNotFillThePhone() {
        val log = File(folder.root, "debug.log")
        log.writeBytes(ByteArray(40_000_000))
        File(folder.root, "chainstate").mkdir()
        File(folder.root, "chainstate/1.ldb").writeBytes(ByteArray(1_000))
        assertEquals(40_001_000, link.otherBytes())
        log.appendBytes(ByteArray(10_000_001))
        assertEquals(1_000, link.otherBytes())
        log.appendText("next line")
        assertTrue(log.length() == 9L)
    }
}
