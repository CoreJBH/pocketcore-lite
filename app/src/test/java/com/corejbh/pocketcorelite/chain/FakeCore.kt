package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.TxOutput
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Bitcoin Core as the archiver sees it: block files and undo files in Core's
 * format, and answers about the chain. It deletes files before it writes its
 * coins, like the real one, and can be killed in between.
 */
class FakeCore(private val directory: File, private val chain: List<Block>, private val fileBytes: Int = 60_000, private val keep: Long = 16) : CoreLink {
    private val key = byteArrayOf(7, 1, -3, 99, 0, 42, -128, 5)
    private val coinsAt = HashMap<Pair<BlockId, Int>, Triple<Long, Boolean, TxOutput>>()
    private val highest = sortedMapOf<Int, Long>()
    private var file = 0
    private var tip = -1L

    /** Height of the coins that would survive a kill. */
    var coins = -1L
        private set
    var network = true
        private set
    var written = 0
        private set
    var catchingUp = true

    /** Runs out after so many questions, as if the process had been killed. */
    var questionsLeft = Int.MAX_VALUE
    /** Is killed after deleting files and before writing its coins. */
    var dieWhilePruning = false

    init {
        require(directory.isDirectory || directory.mkdirs())
        File(directory, "xor.dat").writeBytes(key)
        chain.forEachIndexed { height, block ->
            block.transactions.forEachIndexed { index, tx ->
                val id = BlockId(tx.txid())
                tx.outputs.forEachIndexed { vout, output -> coinsAt[Pair(id, vout)] = Triple(height.toLong(), index == 0, output) }
            }
        }
    }

    /** Validates up to this height. Blocks that are still in a file are not written again. */
    fun connect(height: Long) {
        while (tip < height) {
            tip++
            if (highest.none { (number, _) -> tip in heights.getValue(number) }) store(tip)
        }
    }

    private val heights = HashMap<Int, MutableSet<Long>>()

    private fun store(height: Long) {
        val block = chain[height.toInt()]
        val bytes = block.serialize()
        if (end(blocks(file)) + bytes.size > fileBytes) file++
        if (late) append(blocks(file), record(ByteArray(300 + 33 * ++starts) { 1 }))
        late = false
        append(blocks(file), record(bytes))
        if (height > 0) {
            val undo = undoOf(block)
            append(undo(file), record(undo) + Hashes.doubleSha256(block.header.prevHash + undo))
        }
        heights.getOrPut(file) { HashSet() }.add(height)
        highest[file] = height
    }

    private fun blocks(number: Int) = File(directory, "blk%05d.dat".format(number))
    private fun undo(number: Int) = File(directory, "rev%05d.dat".format(number))

    private fun record(bytes: ByteArray) = CoreBlockFiles.MAINNET + ByteArray(4) { (bytes.size ushr (8 * it)).toByte() } + bytes

    private fun append(file: File, bytes: ByteArray) = RandomAccessFile(file, "rw").use {
        val at = end(file)
        ends[file.name] = at + bytes.size
        it.seek(at)
        it.write(ByteArray(bytes.size) { i -> (bytes[i].toInt() xor key[((at + i) and 7).toInt()].toInt()).toByte() })
    }

    private val ends = HashMap<String, Long>()
    private fun end(file: File) = ends[file.name] ?: 0L

    /**
     * It was killed before it had written anything but the blocks: it begins at the
     * first one and writes over its files. The blocks arrive in another order now.
     */
    fun startOverInPlace() {
        ends.clear()
        heights.clear()
        highest.clear()
        file = 0
        tip = -1
        coins = -1
        connect(0)
        late = true
    }

    private var late = false
    private var starts = 0

    private fun undoOf(block: Block): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(block.transactions.size - 1)
        block.transactions.drop(1).forEach { tx ->
            out.write(tx.inputs.size)
            tx.inputs.forEach { input ->
                val (height, coinbase, output) = coinsAt.getValue(Pair(BlockId(input.prevTxid), input.prevVout))
                number(out, height * 2 + (if (coinbase) 1 else 0))
                if (height > 0) out.write(0)
                number(out, pack(output.value))
                script(out, output.scriptPubKey)
            }
        }
        return out.toByteArray()
    }

    private fun script(out: ByteArrayOutputStream, script: ByteArray) {
        if (script.size == 25 && script[0] == 0x76.toByte()) {
            out.write(0)
            out.write(script, 3, 20)
        } else if (script.size == 23 && script[0] == 0xa9.toByte()) {
            out.write(1)
            out.write(script, 2, 20)
        } else {
            number(out, script.size + 6L)
            out.write(script)
        }
    }

    // ------------------------------------------------------------ being asked

    private fun asked() {
        if (--questionsLeft < 0) throw IOException("killed")
    }

    override fun tip(): Long { asked(); return tip }
    override fun isCatchingUp(): Boolean { asked(); return catchingUp }
    override fun hashAt(height: Long): ByteArray {
        asked()
        require(height <= tip) { "Block height out of range" }
        return chain[height.toInt()].blockHash()
    }

    override fun prune(height: Long) {
        asked()
        val gone = highest.filter { (number, top) -> number != file && top <= minOf(height, tip - keep) }.keys.toList()
        gone.forEach {
            blocks(it).delete()
            undo(it).delete()
            highest.remove(it)
            heights.remove(it)
        }
        if (gone.isEmpty()) return
        if (dieWhilePruning) {
            questionsLeft = 0
            throw IOException("killed")
        }
        coins = tip
    }

    override fun writeCoins(): Boolean {
        asked()
        written++
        coins = tip
        return true
    }

    var share = 1.0
        private set
    override fun setShare(share: Double) {
        this.share = share
    }

    override fun setNetwork(active: Boolean) {
        asked()
        network = active
    }

    override fun otherBytes(): Long = 0

    /** Starts again from the coins on the disk. Every block after them has to be there still, or the chain is lost. */
    fun restart() {
        val lost = (coins + 1..tip).filter { height -> heights.values.none { height in it } }
        check(lost.isEmpty()) { "Core needs the blocks $lost, and they are gone" }
        tip = coins
        questionsLeft = Int.MAX_VALUE
        dieWhilePruning = false
        network = true
    }

    /** Somebody deletes Core's data. */
    fun startOver() {
        directory.listFiles()!!.filter { it.name != "xor.dat" }.forEach { it.delete() }
        ends.clear()
        highest.clear()
        heights.clear()
        file = 0
        tip = -1
        coins = -1
    }

    companion object {
        /** Core's VARINT. */
        fun number(out: ByteArrayOutputStream, value: Long) {
            val bytes = ArrayList<Int>()
            var left = value
            while (true) {
                bytes.add(((left and 0x7f) or (if (bytes.isEmpty()) 0 else 0x80)).toInt())
                if (left <= 0x7f) break
                left = (left ushr 7) - 1
            }
            bytes.reversed().forEach(out::write)
        }

        /** Core's CompressAmount. */
        fun pack(value: Long): Long {
            if (value == 0L) return 0
            var n = value
            var e = 0
            while (n % 10 == 0L && e < 9) {
                n /= 10
                e++
            }
            return if (e < 9) 1 + (n / 10 * 9 + n % 10 - 1) * 10 + e else 1 + (n - 1) * 10 + 9
        }
    }
}
