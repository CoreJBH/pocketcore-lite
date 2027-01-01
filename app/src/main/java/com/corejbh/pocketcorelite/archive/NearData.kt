package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.MutableByteSink
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * What a frame takes from older frames, for reading it without them.
 *
 * A frame names a parent by its place and a known address by its number. Both are
 * somewhere else, usually no longer on the phone. For the recent history that is
 * to be readable without a connection the phone keeps this beside its copy of the
 * frame: the txids of the parents, the coins that were spent and the known items.
 * It never goes to the store, which has everything in the older frames.
 */
internal class NearData private constructor(
    private val txids: Map<TxRef, ByteArray>,
    private val coins: Map<Pair<TxRef, Int>, TxOutput>,
    private val items: Map<Pair<Long, Int>, ByteArray>
) : ChainView {
    override fun find(txid: ByteArray): TxRef? = null
    override fun txid(ref: TxRef) = txids[ref] ?: throw ArchiveFormatException("the parent at $ref is not near")
    override fun output(ref: TxRef, vout: Int) = coins[Pair(ref, vout)]
    override fun itemNumber(item: ByteArray) = -1L
    override fun item(number: Long, size: Int) = knownItem(number, size) ?: throw ArchiveFormatException("item $number is not near")

    fun knownItem(number: Long, size: Int): ByteArray? = items[Pair(number, size)]

    companion object {
        fun encode(blocks: List<Block>, view: ChainView, used: Collection<Pair<ByteArray, Long>>): ByteArray {
            val txids = LinkedHashMap<TxRef, ByteArray>()
            val coins = LinkedHashMap<Pair<TxRef, Int>, TxOutput>()
            for (block in blocks) for (tx in block.transactions.drop(1)) for (input in tx.inputs) {
                val ref = view.find(input.prevTxid) ?: continue
                txids[ref] = input.prevTxid
                view.output(ref, input.prevVout)?.let { coins[Pair(ref, input.prevVout)] = it }
            }
            // Columns of like things, in order of place, pack better than rows.
            val out = MutableByteSink(1 shl 16)
            val order = txids.keys.sortedWith(compareBy({ it.height }, { it.txIndex }))
            val numbers = HashMap<TxRef, Int>()
            out.writeCompactSize(order.size.toLong())
            var height = 0L
            for (ref in order) {
                out.writeCompactSize(ref.height - height)
                out.writeCompactSize(ref.txIndex.toLong())
                height = ref.height
                numbers[ref] = numbers.size
            }
            val spent = coins.entries.sortedWith(compareBy({ numbers[it.key.first] }, { it.key.second }))
            out.writeCompactSize(spent.size.toLong())
            var last = 0
            for ((place, _) in spent) {
                val number = numbers[place.first]!!
                out.writeCompactSize((number - last).toLong())
                out.writeCompactSize(place.second.toLong())
                last = number
            }
            for ((_, coin) in spent) out.writeCompactSize(coin.value)
            for ((_, coin) in spent) {
                out.writeCompactSize(coin.scriptPubKey.size.toLong())
                out.write(coin.scriptPubKey)
            }
            val sorted = used.sortedBy { it.second }
            out.writeCompactSize(sorted.size.toLong())
            var number = 0L
            for ((item, at) in sorted) {
                out.writeCompactSize((at - number) * 2 + (if (item.size == 20) 0 else 1))
                number = at
            }
            for ((item, _) in sorted) out.write(item)
            for (ref in order) out.write(txids[ref]!!)
            val packed = ByteArrayOutputStream()
            val deflater = Deflater(6)
            DeflaterOutputStream(packed, deflater).use { it.write(out.toByteArray()) }
            deflater.end()
            return packed.toByteArray()
        }

        fun decode(packed: ByteArray): NearData {
            val cursor = ByteCursor(InflaterInputStream(ByteArrayInputStream(packed)).use { it.readBytes() })
            var height = 0L
            val order = List(cursor.readCount()) {
                height += cursor.readCompactSize()
                TxRef(height, cursor.readCompactSize().toInt())
            }
            var number = 0
            val places = List(cursor.readCount()) {
                number += cursor.readCompactSize().toInt()
                Pair(order[number], cursor.readCompactSize().toInt())
            }
            val values = LongArray(places.size) { cursor.readCompactSize() }
            val coins = HashMap<Pair<TxRef, Int>, TxOutput>()
            places.forEachIndexed { i, place -> coins[place] = TxOutput(values[i], cursor.readBytes(cursor.readCount())) }
            var at = 0L
            val numbers = List(cursor.readCount()) {
                val value = cursor.readCompactSize()
                at += value / 2
                Pair(at, if (value % 2 == 0L) 20 else 32)
            }
            val items = numbers.associateWith { cursor.readBytes(it.second) }
            return NearData(order.associateWith { cursor.readBytes(32) }, coins, items)
        }
    }
}
