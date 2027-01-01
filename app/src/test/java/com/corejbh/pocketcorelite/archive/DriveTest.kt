package com.corejbh.pocketcorelite.archive

import java.io.File
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val hosts = DriveHosts("https://api.test", "https://sign.test")
    private val drive = FakeDrive()
    private var keys: DriveKeys? = DriveKeys("client", "secret", "refresh")
    private var clock = 0L
    private val account = DriveAccount(drive, hosts, { keys }, { keys = it }, { clock })
    private val waits = ArrayList<Long>()

    private fun store() = DriveStore(drive, hosts, account, "pocketcore-archive-test", File(folder.root, "sessions"), { waits.add(it) })
    private fun bytes(size: Int) = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }
    private fun problem(block: () -> Unit) = assertThrows(PlaceException::class.java) { block() }.problem

    private fun put(store: ObjectStore, name: String, data: ByteArray, piece: Int = 512 shl 10) =
        send(store, name, data.size.toLong()) { data.copyOfRange(it.toInt(), minOf(data.size, it.toInt() + piece)) }

    @Test
    fun theOwnerAllowsAccessWithACode() {
        keys = null
        assertFalse(account.connected)
        assertEquals(PlaceProblem.SIGN_IN, problem { account.start(DriveKeys("wrong", "secret")) })
        val code = account.start(DriveKeys("client", "secret"))
        assertEquals("ABCD-EFGH", code.userCode)
        assertEquals("https://www.google.com/device", code.page)
        assertFalse(account.poll(code))
        assertFalse(account.connected)
        drive.allowed = true
        assertTrue(account.poll(code))
        assertTrue(account.connected)
        store().objects()
        // Access can be withdrawn on Google's side at any time.
        drive.revoked = true
        clock += 4_000_000
        assertEquals(PlaceProblem.SIGN_IN, problem { store().objects() })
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
