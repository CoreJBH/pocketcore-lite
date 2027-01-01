package com.corejbh.pocketcorelite.handover

import com.corejbh.pocketcorelite.archive.FolderStore
import com.corejbh.pocketcorelite.archive.PlaceException
import com.corejbh.pocketcorelite.archive.PlaceProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WriterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val first = Writer("00000000000000aa")
    private val second = Writer("00000000000000bb")

    @Test
    fun onlyThePhoneThatCameLastWrites() {
        val store = FolderStore(folder.newFolder())
        assertTrue(first.mayWrite(store))
        first.check(store)
        first.check(store)
        assertEquals(1, store.objects().size)
        assertFalse(second.mayWrite(store))
        assertEquals(PlaceProblem.OTHER_PHONE, assertThrows(PlaceException::class.java) { second.check(store) }.problem)
        assertTrue("asking must not change who writes", first.mayWrite(store))

        second.claim(store)
        second.check(store)
        assertEquals(PlaceProblem.OTHER_PHONE, assertThrows(PlaceException::class.java) { first.check(store) }.problem)

        first.claim(store)
        first.check(store)
        assertFalse(second.mayWrite(store))
    }

    @Test
    fun otherFilesAreNotMistakenForAClaim() {
        val store = FolderStore(folder.newFolder())
        for (name in listOf("blocks-000001.pack", "writer-000009-xyz.claim", "writer-9-00000000000000bb.claim")) store.upload(name, 0, byteArrayOf(1), 1)
        assertTrue(first.mayWrite(store))
    }
}
