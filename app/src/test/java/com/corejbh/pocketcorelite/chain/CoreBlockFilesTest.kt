package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.archive.TestChain
import java.io.File
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoreBlockFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val chain = TestChain(5).apply { repeat(400) { mine(if (it % 3 == 0) 0 else 3) } }.blocks

    private fun files(tip: Long, fileBytes: Int): CoreBlockFiles {
        val directory = File(folder.root, "$tip-$fileBytes")
        FakeCore(directory, chain, fileBytes).connect(tip)
        return CoreBlockFiles(directory).also { it.refresh() }
    }

    private fun spent(files: CoreBlockFiles, height: Int): List<List<SpentCoin>>? {
        val block = chain[height]
        return files.spent(block.blockHash(), block.header.prevHash, height.toLong(), block.transactions.size - 1)
    }

    private fun check(files: CoreBlockFiles, height: Int) {
        val block = chain[height]
        val undo = spent(files, height)!!
        assertEquals(block.transactions.drop(1).map { it.inputs.size }, undo.map { it.size })
        block.transactions.drop(1).forEachIndexed { index, tx ->
            tx.inputs.forEachIndexed { i, input ->
                val coin = undo[index][i]
                val parent = chain[coin.height.toInt()].transactions.single { it.txid().contentEquals(input.prevTxid) }
                assertEquals(parent.outputs[input.prevVout].value, coin.output.value)
            }
        }
    }

    /** Frames are read side by side. Each used to send the others looking through the whole file again. */
    @Test
    fun blocksAreFoundFromSeveralPlacesAtOnce() {
        val files = files(chain.size - 1L, 1 shl 30)
        val pool = Executors.newFixedThreadPool(4)
        (1 until chain.size).chunked(25).map { part -> pool.submit(Callable { part.forEach { check(files, it) } }) }.forEach { it.get() }
        pool.shutdown()
        assertTrue("${files.wrongGuesses}", files.wrongGuesses.get() < chain.size / 10)
    }

    @Test
    fun theOrderTheyAreAskedForDoesNotMatter() {
        for (fileBytes in listOf(1 shl 30, 20_000)) {
            val heights = (1 until chain.size).toList()
            for (order in listOf(heights, heights.reversed(), heights.shuffled(Random(1)))) {
                val files = files(chain.size - 1L, fileBytes)
                order.forEach { check(files, it) }
            }
        }
    }

    /** Core gives the undo data once it has connected a block, which can be later than it arrived. */
    @Test
    fun aRecordOfAnotherBlockIsNotTaken() {
        val files = files(300, 1 shl 30)
        assertNull(spent(files, 301))
        val block = chain[300]
        assertNull(files.spent(block.blockHash(), chain[7].blockHash(), 300, block.transactions.size - 1))
        check(files, 300)
        check(files, 1)
    }
}
