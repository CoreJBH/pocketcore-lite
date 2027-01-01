package com.corejbh.pocketcorelite.bitcoind

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * How much of a reply the RPC client will hold (versionCode 29).
 *
 * The reader used to take everything the socket had. The app runs a node, so a
 * process on the port that answered with an endless body - or a daemon that
 * answered something enormous by accident - was an OutOfMemoryError in an app
 * that could not even report it. The cap is a figure the client can state, and
 * the reply that passes it is a transport failure like any other.
 */
class RpcClientReplyTest {

    @Test
    fun aReplyIsReadWhole() {
        val text = """{"result":{"blocks":840000},"error":null,"id":"pocketcore"}"""
        assertEquals(text, readBoundedReply(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))))
    }

    @Test
    fun aMissingBodyIsAnEmptyReply() {
        assertEquals("", readBoundedReply(null))
    }

    @Test
    fun aReplyAtTheCapIsAccepted() {
        val text = "a".repeat(MAX_RPC_REPLY_BYTES)
        assertEquals(MAX_RPC_REPLY_BYTES, readBoundedReply(ByteArrayInputStream(text.toByteArray())).length)
    }

    @Test
    fun aReplyPastTheCapIsRefusedInsteadOfReadIntoTheHeap() {
        val endless = object : InputStream() {
            override fun read(): Int = 'a'.code
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                java.util.Arrays.fill(buffer, offset, offset + length, 'a'.code.toByte())
                return length
            }
        }
        val failure = try {
            readBoundedReply(endless)
            null
        } catch (error: RpcException) {
            error
        }
        assertEquals(RpcCode.TRANSPORT, failure!!.code)
    }
}
