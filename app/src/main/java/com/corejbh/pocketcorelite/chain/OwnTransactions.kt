package com.corejbh.pocketcorelite.chain

import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.MutableByteSink
import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.TreeMap

/** A coin that one of the owner's transactions spent. Its txid is missing when the transaction was read from the archive. */
class OwnInput(val parent: TxRef?, val prevTxid: ByteArray?, val vout: Int, val coin: TxOutput?)

/** A transaction of the registered wallet with everything a screen shows. Hashes are in the order of their bytes. */
class OwnTransaction(
    val place: TxRef,
    val txid: ByteArray,
    /** Seconds since 1970, from the block. Zero when only the archive was asked. */
    val time: Long,
    val version: Int,
    val lockTime: Int,
    /** Zero when the archive was asked, which leaves keys out. */
    val size: Int,
    val weight: Int,
    val inputs: List<OwnInput>,
    val outputs: List<TxOutput>
)

/** A coin that a scan found, made by a block that may have left the phone already. */
class OwnCoin(val txid: ByteArray, val height: Long)

/**
 * The transactions of the wallets the owner registered, whole: addresses, txids and
 * all. They stay on the phone when their blocks leave it, and nothing else knows them.
 *
 * Which scripts are a wallet's is asked of Bitcoin Core once, when it is
 * registered. From then on every block is looked through before it is archived
 * ([ChainArchiver]), and the newest ones as soon as they are connected. What a
 * newest block held is taken back when the block is replaced.
 *
 * Everything may be called from any thread.
 */
class OwnTransactions(private val directory: File) {
    private class Script(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Script && other.bytes.contentEquals(bytes)
    }

    private class Wanted(val wallet: String, val coin: OwnCoin)

    private val file = File(directory, "own.transactions")
    private val kept = TreeMap<Long, OwnTransaction>()
    private val scripts = HashSet<Script>()
    private val recent = ArrayDeque<Pair<Long, ByteArray>>()
    private val wanted = ArrayList<Wanted>()
    /** Names of the registered wallets, and from where on every block was looked through for them, -1 until the archiver has said where it is. */
    private val wallets = LinkedHashMap<String, Long>()
    private var dirty = false

    /** Every block from here on was looked through for all of them. -1 until the archiver has said where it is. */
    val since: Long @Synchronized get() = if (wallets.isEmpty() || wallets.values.any { it < 0 }) -1 else wallets.values.max()

    /** Goes up with every change, so a screen knows when to look again. */
    @Volatile
    var changes = 0
        private set

    init {
        require(directory.isDirectory || directory.mkdirs()) { "cannot create $directory" }
        if (file.isFile) try {
            parse(ByteCursor(file.readBytes()))
        } catch (_: RuntimeException) {
            // Damaged. It starts as if nothing had been registered, and the app registers the saved descriptor again.
            reset()
        }
    }

    private fun key(place: TxRef) = (place.height shl 24) or place.txIndex.toLong()

    private fun reset() {
        wallets.clear()
        scripts.clear()
        kept.clear()
        recent.clear()
        wanted.clear()
    }

    /** True when a wallet with this name is registered. Without a name: when any is. */
    @Synchronized
    fun knows(wallet: String? = null) = if (wallet == null) wallets.isNotEmpty() else wallet in wallets

    /** Registers one more wallet. Those before stay, because what was kept for them could not be had again. */
    @Synchronized
    fun register(wallet: String, scripts: Collection<ByteArray>) {
        if (wallet in wallets) return
        wallets[wallet] = -1
        scripts.mapTo(this.scripts, ::Script)
        // The newest blocks are looked through once more, now for this one as well.
        recent.clear()
        save()
    }

    /** Forgets all wallets and deletes their transactions. */
    @Synchronized
    fun forget() {
        reset()
        save()
    }

    /** What a scan of the unspent coins found. The transactions of those from before [since] are fetched from the archive. */
    @Synchronized
    fun found(wallet: String, coins: List<OwnCoin>) {
        if (wallet !in wallets) return
        val txids = kept.values.mapTo(HashSet()) { Script(it.txid) }
        wanted.removeAll { it.wallet == wallet }
        coins.distinctBy { Script(it.txid) }.filter { Script(it.txid) !in txids }.mapTo(wanted) { Wanted(wallet, it) }
        save()
    }

    @Synchronized
    fun isEmpty() = scripts.isEmpty()

    @Synchronized
    fun owns(script: ByteArray) = Script(script) in scripts

    /** All of them, the newest first. */
    @Synchronized
    fun all(): List<OwnTransaction> = kept.descendingMap().values.toList()

    @Synchronized
    fun at(place: TxRef): OwnTransaction? = kept[key(place)]

    @Synchronized
    fun withTxid(txid: ByteArray): OwnTransaction? = kept.values.firstOrNull { it.txid.contentEquals(txid) }

    /** Transactions that are still to be fetched from the archive, because their blocks had left before the wallet was registered. */
    @Synchronized
    fun missing(): List<OwnCoin> = wanted.filter { it.coin.height < wallets.getValue(it.wallet) }.map { it.coin }

    /** What the archive had for one of [missing], or null when it cannot be found there. */
    @Synchronized
    fun fetched(coin: OwnCoin, transaction: OwnTransaction?) {
        wanted.removeAll { it.coin.txid.contentEquals(coin.txid) }
        if (transaction != null && !isEmpty()) kept.putIfAbsent(key(transaction.place), transaction)
        save()
    }

    // ------------------------------------------------------------ looking through blocks

    /** The archiver looks through every block from [height] on. */
    @Synchronized
    fun begin(height: Long) {
        val new = wallets.filterValues { it < 0 }.keys
        if (new.isEmpty()) return
        new.forEach { wallets[it] = height }
        save()
    }

    /** Makes what [look] found durable. */
    @Synchronized
    fun keep() {
        if (dirty) save()
    }

    /** The height up to which the newest blocks were looked through, and the block that was there. */
    @Synchronized
    fun newest(): Pair<Long, ByteArray>? = recent.lastOrNull()

    /** The newest block that was looked through is not in the chain any more. */
    @Synchronized
    fun dropNewest() {
        val (height, _) = recent.removeLastOrNull() ?: return
        kept.tailMap(key(TxRef(height, 0))).clear()
        dirty = true
    }

    /**
     * Keeps what belongs to a wallet in a block and replaces what was kept of that
     * height before. [spent] are the coins of every transaction after the first,
     * [parents] where they were made. With [hash] it is one of the newest blocks and may be replaced.
     * On the disk only after [keep].
     */
    @Synchronized
    fun look(
        height: Long, time: Long, transactions: List<Transaction>, txids: List<ByteArray>,
        spent: List<List<SpentCoin>>, parents: (ByteArray) -> TxRef?, hash: ByteArray? = null
    ) {
        if (scripts.isEmpty()) return
        val here = kept.subMap(key(TxRef(height, 0)), key(TxRef(height + 1, 0)))
        if (here.isNotEmpty()) dirty = true
        here.clear()
        transactions.forEachIndexed { index, tx ->
            val coins = if (index == 0) emptyList() else spent[index - 1]
            if (tx.outputs.none { owns(it.scriptPubKey) } && coins.none { owns(it.output.scriptPubKey) }) return@forEachIndexed
            dirty = true
            val whole = tx.serialize().size
            kept[key(TxRef(height, index))] = OwnTransaction(
                TxRef(height, index), txids[index], time, tx.version, tx.lockTime, whole, tx.serialize(includeWitness = false).size * 3 + whole,
                tx.inputs.mapIndexed { i, input ->
                    if (index == 0) OwnInput(null, null, -1, null) else OwnInput(parents(input.prevTxid), input.prevTxid, input.prevVout, coins[i].output)
                },
                tx.outputs
            )
        }
        if (hash != null) {
            recent.addLast(Pair(height, hash))
            while (recent.size > REMEMBERED) recent.removeFirst()
            dirty = true
        }
    }

    // ------------------------------------------------------------------ file

    private fun save() {
        changes++
        dirty = false
        val out = MutableByteSink(1 shl 12)
        out.write(MAGIC)
        out.writeCompactSize(wallets.size.toLong())
        for ((wallet, since) in wallets) {
            out.text(wallet)
            out.writeLongLe(since)
        }
        out.writeCompactSize(scripts.size.toLong())
        scripts.forEach { out.bytes(it.bytes) }
        out.writeCompactSize(recent.size.toLong())
        for ((height, hash) in recent) {
            out.writeCompactSize(height)
            out.write(hash)
        }
        out.writeCompactSize(wanted.size.toLong())
        for (it in wanted) {
            out.text(it.wallet)
            out.write(it.coin.txid)
            out.writeCompactSize(it.coin.height)
        }
        out.writeCompactSize(kept.size.toLong())
        kept.values.forEach { out.transaction(it) }
        out.write(Hashes.sha256(out.toByteArray()))
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use {
            it.write(out.toByteArray())
            it.fd.sync()
        }
        if (!temporary.renameTo(file)) throw IOException("cannot write $file")
    }

    private fun parse(cursor: ByteCursor) {
        val all = file.readBytes()
        require(all.size > 36 && Hashes.sha256(all.copyOf(all.size - 32)).contentEquals(all.copyOfRange(all.size - 32, all.size))) { "damaged" }
        require(cursor.readBytes(4).contentEquals(MAGIC)) { "not a list of transactions" }
        repeat(cursor.readCount()) { wallets[cursor.text()] = cursor.readLongLe() }
        repeat(cursor.readCount()) { scripts.add(Script(cursor.bytes())) }
        repeat(cursor.readCount()) { recent.addLast(Pair(cursor.readCompactSize(), cursor.readBytes(32))) }
        repeat(cursor.readCount()) { wanted.add(Wanted(cursor.text(), OwnCoin(cursor.readBytes(32), cursor.readCompactSize()))) }
        repeat(cursor.readCount()) { cursor.transaction().let { kept[key(it.place)] = it } }
    }

    private fun MutableByteSink.bytes(value: ByteArray) {
        writeCompactSize(value.size.toLong())
        write(value)
    }

    private fun MutableByteSink.text(value: String) = bytes(value.toByteArray())

    private fun MutableByteSink.place(value: TxRef) {
        writeCompactSize(value.height)
        writeCompactSize(value.txIndex.toLong())
    }

    private fun MutableByteSink.output(value: TxOutput) {
        writeLongLe(value.value)
        bytes(value.scriptPubKey)
    }

    private fun MutableByteSink.transaction(value: OwnTransaction) {
        place(value.place)
        write(value.txid)
        writeLongLe(value.time)
        writeIntLe(value.version)
        writeIntLe(value.lockTime)
        writeIntLe(value.size)
        writeIntLe(value.weight)
        writeCompactSize(value.inputs.size.toLong())
        for (input in value.inputs) {
            writeByte((if (input.parent != null) 1 else 0) or (if (input.prevTxid != null) 2 else 0) or (if (input.coin != null) 4 else 0))
            writeIntLe(input.vout)
            input.parent?.let { place(it) }
            input.prevTxid?.let(::write)
            input.coin?.let { output(it) }
        }
        writeCompactSize(value.outputs.size.toLong())
        value.outputs.forEach { output(it) }
    }

    private fun ByteCursor.bytes() = readBytes(readCount())
    private fun ByteCursor.text() = bytes().decodeToString()
    private fun ByteCursor.place() = TxRef(readCompactSize(), readCount())
    private fun ByteCursor.output() = TxOutput(readLongLe(), bytes())
    private fun ByteCursor.transaction() = OwnTransaction(
        place(), readBytes(32), readLongLe(), readIntLe(), readIntLe(), readIntLe(), readIntLe(),
        List(readCount()) {
            val has = readByte()
            val vout = readIntLe()
            OwnInput(
                if (has and 1 != 0) place() else null, if (has and 2 != 0) readBytes(32) else null, vout,
                if (has and 4 != 0) output() else null
            )
        },
        List(readCount()) { output() }
    )

    private companion object {
        val MAGIC = byteArrayOf(0x50, 0x4f, 0x57, 1)
        /** So many of the newest blocks can be taken back one by one. */
        const val REMEMBERED = 24
    }
}
