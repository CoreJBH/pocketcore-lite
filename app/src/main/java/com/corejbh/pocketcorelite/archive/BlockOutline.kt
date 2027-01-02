package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef

/** What kind of script holds a coin, in the order of the numbers in a frame. All that the phone knows about where it went without the archive's place. */
enum class CoinKind(val label: String) {
    KEY_HASH("pubkeyhash"),
    SCRIPT_HASH("scripthash"),
    WITNESS_KEY("witness_v0_keyhash"),
    WITNESS_SCRIPT("witness_v0_scripthash"),
    TAPROOT("witness_v1_taproot"),
    NOTE("nulldata"),
    OTHER("other")
}

/** A coin that was spent: output [vout] of [parent]. The parent is null for coins that a block has just made. */
data class OutlineInput(val parent: TxRef?, val vout: Int)

data class OutlineOutput(val value: Long, val kind: CoinKind)

data class OutlineTransaction(val inputs: List<OutlineInput>, val outputs: List<OutlineOutput>)

data class OutlineBlock(val height: Long, val transactions: List<OutlineTransaction>)

/**
 * The part of a frame that stays on the phone: which transactions there are, which
 * coins each one spent and how much it paid out. About 6 % of the archive.
 *
 * It says when how much moved from which transaction to which, without a
 * connection. Addresses, signatures, scripts and txids are not in it. The first
 * three are in the frame, and the frame is where an outline comes from: everything
 * in it can be made again from the frame's structure alone.
 *
 * The values are coded as [LeanFrame] codes them, without what lies between them.
 */
object BlockOutline {
    private const val RECENT_AMOUNTS = 64

    fun of(block: StoredBlock) = OutlineBlock(block.height, block.transactions.map { tx ->
        OutlineTransaction(
            tx.inputs.map { OutlineInput(it.parent, it.vout) },
            tx.outputs.mapIndexed { i, output -> OutlineOutput(output.value, tx.kinds[i]) }
        )
    })

    /** The outline of consecutive [blocks]. */
    fun encode(blocks: List<OutlineBlock>): ByteArray {
        val coder = RangeCoder.encoder()
        val pass = Pass(coder, blocks.first().height)
        blocks.forEachIndexed { index, block ->
            require(block.height == blocks.first().height + index) { "the blocks are not consecutive" }
            pass.block(index, block)
        }
        return coder.finish()
    }

    fun decode(bytes: ByteArray, firstHeight: Long, blocks: Int): List<OutlineBlock> {
        val pass = Pass(RangeCoder.decoder(bytes), firstHeight)
        return List(blocks) { pass.block(it, null) }
    }

    /** One walk over the blocks. Like [LeanFrame] it is the same code in both directions. */
    private class Pass(private val coder: RangeCoder, private val firstHeight: Long) {
        private val encoding = coder.encoding
        private val order = HashMap<TxRef, Int>()
        private val refs = ArrayList<TxRef>()
        private val amounts = ArrayList<Long>()

        fun block(offset: Int, source: OutlineBlock?): OutlineBlock {
            val height = firstHeight + offset
            val count = coder.int(C_TX_COUNT, source?.transactions?.size ?: 0)
            return OutlineBlock(height, List(count) { transaction(height, it, source?.transactions?.get(it)) })
        }

        private fun transaction(height: Long, index: Int, tx: OutlineTransaction?): OutlineTransaction {
            val inputCount = coder.int(C_INPUTS, tx?.inputs?.size ?: 0)
            val outputCount = coder.int(C_OUTPUTS + minOf(inputCount, 4), tx?.outputs?.size ?: 0)
            var previous: TxRef? = null
            val inputs = List(inputCount) { i ->
                val input = tx?.inputs?.get(i)
                // The first transaction of a block makes its coins.
                if (index == 0) return@List OutlineInput(null, -1)
                val same = coder.flag(C_SAME_PARENT + minOf(i, 1), i > 0 && input?.parent != null && input.parent == previous)
                val parent = if (same) previous else parent(height, input?.parent, i)
                previous = parent
                OutlineInput(parent, coder.number(C_VOUT + (if (same) 1 else 0), (input?.vout?.toLong() ?: 0) and 0xffffffffL).toInt())
            }
            var last = 15
            val outputs = List(outputCount) { i ->
                val output = tx?.outputs?.get(i)
                val kind = coder.symbol(C_KIND + last * 16 + minOf(i, 3) * 4 + minOf(inputCount, 3), 3, output?.kind?.ordinal ?: 0)
                last = kind
                OutlineOutput(
                    amount(kind * 2 + (if (i == 0) 1 else 0), output?.value ?: 0),
                    CoinKind.entries.getOrNull(kind) ?: throw ArchiveFormatException("unknown kind of output $kind")
                )
            }
            val ref = TxRef(height, index)
            if (encoding) order[ref] = refs.size
            refs.add(ref)
            return OutlineTransaction(inputs, outputs)
        }

        private fun parent(height: Long, value: TxRef?, position: Int): TxRef? {
            val near = value?.let { order[it] }
            val kind = if (near != null) 0 else if (value != null) 1 else 2
            return when (coder.symbol(C_PARENT + minOf(position, 1), 2, kind)) {
                0 -> {
                    val back = coder.int(C_NEAR, if (near != null) refs.size - 1 - near else 0)
                    refs.getOrNull(refs.size - 1 - back) ?: throw ArchiveFormatException("a parent lies outside the outline")
                }
                1 -> {
                    val age = coder.number(C_AGE + minOf(position, 1), if (value != null) height - value.height else 0)
                    val index = coder.int(C_INDEX, value?.txIndex ?: 0)
                    if (age > height) throw ArchiveFormatException("a parent lies before the first block")
                    TxRef(height - age, index)
                }
                else -> null
            }
        }

        private fun amount(context: Int, value: Long): Long {
            if (coder.flag(C_ZERO + context, value == 0L)) return 0
            var back = -1
            if (encoding) for (i in 0 until minOf(amounts.size, RECENT_AMOUNTS)) if (amounts[amounts.size - 1 - i] == value) {
                back = i
                break
            }
            if (coder.flag(C_RECENT + context, back >= 0)) {
                val at = amounts.size - 1 - coder.int(C_RECENT + 64 + context / 2, maxOf(back, 0))
                if (at < 0) throw ArchiveFormatException("an amount lies outside the outline")
                return amounts.removeAt(at).also(amounts::add)
            }
            var digits = value
            var zeros = 0
            if (encoding) while (zeros < 15 && digits % 10 == 0L) {
                digits /= 10
                zeros++
            }
            zeros = coder.symbol(C_ZEROS + context, 4, zeros)
            digits = coder.number(C_DIGITS + zeros, digits)
            repeat(zeros) { digits *= 10 }
            if (amounts.size >= 2 * RECENT_AMOUNTS) amounts.subList(0, RECENT_AMOUNTS).clear()
            amounts.add(digits)
            return digits
        }
    }

    private const val C_TX_COUNT = 0x01000
    private const val C_INPUTS = 0x05000
    private const val C_OUTPUTS = 0x06000
    private const val C_SAME_PARENT = 0x07000
    private const val C_PARENT = 0x07100
    private const val C_NEAR = 0x07200
    private const val C_AGE = 0x07300
    private const val C_INDEX = 0x07400
    private const val C_VOUT = 0x07500
    private const val C_KIND = 0x0c000
    private const val C_ZERO = 0x0d000
    private const val C_RECENT = 0x0d100
    private const val C_ZEROS = 0x0d200
    private const val C_DIGITS = 0x0d300
}
