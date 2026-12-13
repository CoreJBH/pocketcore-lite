package com.corejbh.pocketcorelite.core

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The numbers the screens and the report quote for the sample archive, measured
 * rather than estimated: four real blocks, one short frame, the deflate codec.
 */
class SampleArchiveReportTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private fun vector(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("/blocks/$name.hex")
            ?: error("missing vector $name")
        return Hashes.fromHex(stream.bufferedReader().use { it.readText() }.trim())
    }

    @Test
    fun `the sample archive report`() {
        val store = ReencodedBlockStore(temporary.newFolder())
        listOf("00-mainnet-0", "01-mainnet-170", "02-mainnet-100000", "03-witness-sample")
            .forEachIndexed { height, name ->
                store.append(height.toLong(), Block.parse(vector(name)))
            }
        store.flush()
        val stats = store.stats()
        println(
            "sample archive: blocks=${stats.blockCount} frames=${stats.frameCount} " +
                "raw=${stats.rawBytes}B payload=${stats.payloadBytes}B " +
                "frames=${stats.archiveBytes}B index=${stats.indexBytes}B " +
                "stored=${stats.storedBytes}B ratio=${"%.3f".format(stats.compressionRatio)}x " +
                "payloadRatio=${"%.3f".format(stats.payloadRatio)}x " +
                "indexPerFrame=${stats.indexBytes / stats.frameCount}B"
        )
        assertTrue(stats.compressionRatio > 1.0)
        assertTrue(stats.blockCount == 4L)
        assertTrue(stats.frameCount == 1)
        assertTrue(stats.indexBytes == 90L)
    }
}
