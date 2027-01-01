package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef

/**
 * Turns the archive back into blocks, using nothing but the archive.
 *
 * A stored block names its parents by place, and a txid can only be computed once
 * the parents' txids are known. So exact bytes come out in chain order, starting
 * at the first block. On the way only transactions with unspent outputs have to be
 * remembered, here in memory: this is a tool for a computer, for moving the
 * history to another node or for checking the whole archive.
 */
class ArchiveReplay(private val archive: CloudArchive) {
    private class Parent(val txid: ByteArray, val outputs: Array<TxOutput?>, var left: Int)

    private val parents = HashMap<TxRef, Parent>()

    private val view = object : ChainView {
        override fun find(txid: ByteArray): TxRef? = null
        override fun txid(ref: TxRef) = parent(ref).txid
        override fun output(ref: TxRef, vout: Int) = parent(ref).outputs.getOrNull(vout)
        override fun itemNumber(item: ByteArray) = -1L
        override fun item(number: Long, size: Int) = archive.item(number, size)
    }

    private fun parent(ref: TxRef) = parents[ref] ?: throw ArchiveFormatException("no unspent output left at $ref")

    /**
     * Visits every block in order. Each is checked against its own merkle root
     * and its predecessor; one without cuts is the original, byte for byte.
     */
    fun run(visit: (Long, LeanBlock) -> Unit) {
        check(archive.firstHeight == 0L) { "a replay starts at the first block" }
        var previous = ByteArray(32)
        for (frame in 0 until archive.frameCount) {
            for (stored in archive.frameBlocks(frame)) {
                val transactions = stored.transactions.mapIndexed { index, transaction -> restore(stored.height, index, transaction) }
                val block = LeanBlock(Block(stored.header, transactions), stored.cuts)
                if (!stored.header.prevHash.contentEquals(previous) || !block.matchesHeader()) {
                    throw ArchiveFormatException("block ${stored.height} does not match its header")
                }
                previous = stored.header.hash()
                visit(stored.height, block)
            }
        }
    }

    private fun restore(height: Long, index: Int, stored: StoredTransaction): Transaction {
        val transaction = stored.restore(view)
        for (input in stored.inputs) {
            val ref = input.parent ?: continue
            val parent = parent(ref)
            parent.outputs[input.vout] = null
            if (--parent.left == 0) parents.remove(ref)
        }
        parents[TxRef(height, index)] =
            Parent(transaction.txid(), transaction.outputs.toTypedArray(), transaction.outputs.size)
        return transaction
    }
}
