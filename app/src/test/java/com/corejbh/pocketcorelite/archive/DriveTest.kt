package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val drive = FakeDrive()
    private val waits = ArrayList<Long>()

    private fun store() = DriveStore(drive, drive, "pocketcore-archive-test", File(folder.root, "sessions"), { waits.add(it) }, "https://api.test")
    private fun bytes(size: Int) = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }
    private fun problem(block: () -> Unit) = assertThrows(PlaceException::class.java) { block() }.problem

    private fun put(store: ObjectStore, name: String, data: ByteArray, piece: Int = 512 shl 10) =
        send(store, name, data.size.toLong()) { data.copyOfRange(it.toInt(), minOf(data.size, it.toInt() + piece)) }

    @Test
    fun archivesOfOtherPhonesAreFound() {
        store().upload("blocks-000000.pack", 0, bytes(10), 10)
        DriveStore(drive, drive, "pocketcore-archive-other", File(folder.root, "sessions2"), {}, "https://api.test").upload("blocks-000000.pack", 0, bytes(10), 10)
        DriveStore(drive, drive, "something-else", File(folder.root, "sessions3"), {}, "https://api.test").upload("blocks-000000.pack", 0, bytes(10), 10)
        assertEquals(setOf("pocketcore-archive-test", "pocketcore-archive-other"), store().archives().toSet())
    }

    @Test
    fun aPermissionThatRanOutCostsNothing() {
        val data = bytes(900_000)
        put(store(), "a.pack", data)
        store().upload("b.pack", 0, data.copyOf(512 shl 10), data.size.toLong())
        // In Google's test mode this happens after seven days.
        drive.revoked = true
        drive.expireToken()
        assertEquals(PlaceProblem.SIGN_IN, problem { store().objects() })
        assertEquals(PlaceProblem.SIGN_IN, problem { store().uploaded("b.pack") })
        drive.revoked = false
        assertArrayEquals(data, store().read("a.pack", 0, data.size))
        assertEquals(512L shl 10, store().uploaded("b.pack"))
        put(store(), "b.pack", data)
        assertArrayEquals(data, store().read("b.pack", 0, data.size))
    }

    @Test
    fun filesChangedOrDeletedByHandAreNoticed() {
        val store = store()
        put(store, "a.pack", bytes(1000))
        put(store, "b.pack", bytes(2000))
        drive.files.values.single { it.name == "a.pack" }.bytes = ByteArray(500)
        assertEquals(500L, store.objects()["a.pack"])
        assertEquals(PlaceProblem.DAMAGED, problem { store.read("a.pack", 0, 1000) })
        drive.files.entries.removeIf { it.value.name == "b.pack" }
        assertEquals(PlaceProblem.INCOMPLETE, problem { store.read("b.pack", 0, 100) })
        assertEquals(setOf("a.pack"), store.objects().keys)
        // The whole folder in the bin.
        drive.files.clear()
        assertTrue(store.objects().isEmpty())
        put(store, "c.pack", bytes(3000))
        assertEquals(mapOf("c.pack" to 3000L), store().objects())
    }

    @Test
    fun filesAreWrittenReadAndDeleted() {
        val store = store()
        assertTrue(store.objects().isEmpty())
        assertTrue("looking creates nothing", drive.files.isEmpty())
        val data = List(5) { bytes(700_000 + it) }
        data.forEachIndexed { i, it -> put(store, "blocks-$i.pack", it) }
        assertEquals(data.indices.associate { "blocks-$it.pack" to 700_000L + it }, store().objects())
        assertArrayEquals(data[3].copyOfRange(600_000, 650_000), store().read("blocks-3.pack", 600_000, 50_000))
        assertEquals(drive.limit!! - drive.used, store().freeBytes())
        drive.limit = null
        assertNull(store().freeBytes())
        store().delete("blocks-3.pack")
        assertEquals(PlaceProblem.INCOMPLETE, problem { store.read("blocks-3.pack", 0, 10) })
        store().removeIfEmpty()
        assertEquals(5, drive.files.size)
        listOf(0, 1, 2, 4).forEach { store().delete("blocks-$it.pack") }
        store().removeIfEmpty()
        assertTrue(drive.files.isEmpty())
    }

    @Test
    fun anUploadContinuesAfterTheAppWasClosed() {
        val data = bytes(1_500_000)
        drive.takeAtMost = 256 shl 10
        store().upload("a.pack", 0, data.copyOf(1 shl 20), data.size.toLong())
        // A new object knows only what is in the file and what Drive answers.
        assertEquals(256L shl 10, store().uploaded("a.pack"))
        assertTrue(store().objects().isEmpty())
        drive.takeAtMost = null
        put(store(), "a.pack", data)
        assertArrayEquals(data, store().read("a.pack", 0, data.size))
        // The address of an upload is good for a week. After that it starts again.
        store().upload("b.pack", 0, data.copyOf(1 shl 20), data.size.toLong())
        drive.expireSessions()
        assertEquals(0L, store().uploaded("b.pack"))
        put(store(), "b.pack", data)
        assertArrayEquals(data, store().read("b.pack", 0, data.size))
    }

    @Test
    fun troubleIsToldApart() {
        val store = store()
        put(store, "a.pack", bytes(1000))
        drive.expireToken()
        assertEquals(1000L, store.objects()["a.pack"])
        repeat(3) { drive.trouble.add(drive.error(503, "backendError")) }
        drive.trouble.add(drive.error(403, "userRateLimitExceeded"))
        assertEquals(1000L, store.objects()["a.pack"])
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L), waits)
        repeat(5) { drive.trouble.add(drive.error(500, "backendError")) }
        assertEquals(PlaceProblem.OFFLINE, problem { store.objects() })
        drive.offline = true
        assertEquals(PlaceProblem.OFFLINE, problem { store.objects() })
        drive.offline = false
        drive.limit = 1500
        assertEquals(PlaceProblem.FULL, problem { put(store, "b.pack", bytes(1000)) })
        assertEquals(setOf("a.pack"), store.objects().keys)
    }

    /** A connection that rested too long breaks when it is used again. That is not a place out of reach. */
    @Test
    fun aBrokenConnectionIsNotAPlaceOutOfReach() {
        val data = bytes(1_500_000)
        for (at in 0..2) for (lost in listOf(true, false)) {
            val name = "pack-$at-$lost"
            val store = store()
            var sent = 0
            send(store, name, data.size.toLong()) { from ->
                if (sent++ == at) drive.breaks.add(lost)
                data.copyOfRange(from.toInt(), minOf(data.size, from.toInt() + (512 shl 10)))
            }
            drive.breaks.add(lost)
            assertArrayEquals(data, store.read(name, 0, data.size))
            assertEquals(1, drive.files.values.count { it.name == name })
        }
        assertEquals(1, drive.files.values.count { it.folder })
        drive.offline = true
        assertEquals(PlaceProblem.OFFLINE, problem { store().objects() })
    }

    @Test
    fun manyPartsAreReadAtTheSameTime() {
        val data = List(3) { bytes(400_000 + it) }
        data.forEachIndexed { i, it -> put(store(), "$i.pack", it) }
        val parts = List(40) { ObjectStore.Part("${it % 3}.pack", it * 9_000L, 1000 + it) }
        val store = store()
        drive.expireToken()
        drive.delay = 20
        val before = drive.requests
        val read = store.readAll(parts)
        parts.forEachIndexed { i, part ->
            assertArrayEquals(data[i % 3].copyOfRange(part.offset.toInt(), part.offset.toInt() + part.length), read[i])
        }
        assertEquals("eight and no more", 8, drive.most)
        assertEquals("one refused, folder, two pages of files, and the parts", before + 4 + 40, drive.requests)
        assertEquals(PlaceProblem.INCOMPLETE, problem { store.readAll(parts + ObjectStore.Part("3.pack", 0, 10)) })
        assertTrue(store.readAll(emptyList()).isEmpty())
    }

    @Test
    fun onePermissionIsEnoughForManyReads() {
        val data = bytes(100_000)
        val store = store()
        put(store, "a.pack", data)
        val parts = List(20) { ObjectStore.Part("a.pack", it * 1000L, 1000) }
        store.readAll(parts)
        drive.delay = 20
        drive.expireToken()
        drive.renewals = 0
        // All eight are refused, and one of them gets the new permission for the rest.
        store.readAll(parts).forEachIndexed { i, it -> assertArrayEquals(data.copyOfRange(i * 1000, i * 1000 + 1000), it) }
        assertEquals(1, drive.renewals)
    }

    @Test
    fun whenDriveAsksForPatienceFewerAreSent() {
        val data = bytes(100_000)
        val store = store()
        put(store, "a.pack", data)
        val parts = List(12) { ObjectStore.Part("a.pack", it * 1000L, 1000) }
        drive.delay = 10
        drive.trouble.add(HttpReply(429, mapOf("retry-after" to "7"), ByteArray(0)))
        drive.trouble.add(drive.error(403, "userRateLimitExceeded"))
        drive.trouble.add(drive.error(403, "rateLimitExceeded"))
        store.readAll(parts).forEachIndexed { i, it -> assertArrayEquals(data.copyOfRange(i * 1000, i * 1000 + 1000), it) }
        assertEquals(3, waits.size)
        assertEquals(7000L, waits.max())
        drive.most = 0
        store.readAll(parts.take(5))
        assertEquals(1, drive.most)
        // It recovers when everything goes well.
        repeat(15) { store.readAll(parts) }
        drive.most = 0
        store.readAll(parts)
        assertEquals(8, drive.most)
        repeat(60) { drive.trouble.add(drive.error(500, "backendError")) }
        assertEquals(PlaceProblem.OFFLINE, problem { store.readAll(parts) })
    }

    @Test
    fun aConnectionIsUsedAgain() {
        val connections = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (_: java.io.IOException) {
                        break
                    }
                    connections.incrementAndGet()
                    thread(isDaemon = true) { socket.use { serve(it.getInputStream(), it.getOutputStream()) } }
                }
            }
            val address = "http://127.0.0.1:${server.localPort}/x"
            repeat(5) {
                assertEquals("hello", String(UrlHttp().send("GET", address, emptyMap(), null).body))
                assertEquals(404, UrlHttp().send("PUT", address, emptyMap(), ByteArray(9)).code)
            }
            assertEquals(1, connections.get())
        }
    }

    /** Answers one request after another: 404 to a PUT, "hello" to the rest. */
    private fun serve(input: InputStream, output: OutputStream) {
        val head = StringBuilder()
        while (true) {
            val next = input.read()
            if (next < 0) return
            head.append(next.toChar())
            if (!head.endsWith("\r\n\r\n")) continue
            val length = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            repeat(length) { input.read() }
            val status = if (head.startsWith("PUT")) "404 Not Found" else "206 Partial Content"
            output.write("HTTP/1.1 $status\r\nContent-Length: 5\r\n\r\nhello".toByteArray())
            output.flush()
            head.clear()
        }
    }

    @Test
    fun jsonIsReadAsItComes() {
        assertEquals(
            mapOf("a" to listOf("1", "-2.5e3", "true", null), "b" to mapOf("c" to "x\"\\\u00e9\n"), "d" to emptyMap<String, Any>(), "e" to emptyList<Any>()),
            Json.parse(""" { "a" : [1, -2.5e3, true, null], "b":{"c":"x\"\\\u00e9\n"}, "d":{}, "e":[ ] } """)
        )
        for (bad in listOf("", "{", "{\"a\"}", "[1,]", "\"abc", "{} x", "[".repeat(100))) {
            assertThrows(bad, java.io.IOException::class.java) { Json.parse(bad) }
        }
        assertEquals("\"a\\\"\\\\\\u000a\"", Json.quote("a\"\\\n"))
    }
}
