package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.BlockHeader
import com.corejbh.pocketcorelite.core.ByteCursor
import com.corejbh.pocketcorelite.core.MutableByteSink
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef

/** One block out of a frame. [cuts] lists embedded data that was removed before storing. */
class StoredBlock(
    val height: Long,
    val header: BlockHeader,
    val transactions: List<StoredTransaction>,
    val cuts: List<Cut>
)

/** Random access to the bytes of one frame, wherever they are. */
interface FrameSource {
    val size: Int
    fun read(offset: Int, length: Int): ByteArray

    companion object {
        fun of(bytes: ByteArray) = object : FrameSource {
            override val size = bytes.size
            override fun read(offset: Int, length: Int) = bytes.copyOfRange(offset, offset + length)
        }
    }
}

/** Sizes of the parts of one frame, for reports and for the item numbering. */
data class FrameParts(
    val structure: Int,
    /** Free-form bytes that were worth predicting, and those that were not, such as pictures. */
    val text: Int,
    val blobs: Int,
    val loose: Int,
    val short: Int,
    val long: Int,
    val signatures: Int
) {
    val shortItems: Int get() = short / 20
    val longItems: Int get() = long / 32
}

/** Where the structure of a frame ends and where its new 20-byte items begin; its new 32-byte items follow those. */
data class FrameMarks(val structureEnd: Int, val shortStart: Int)

/**
 * The lean frame: a few consecutive blocks with everything that can be derived left out.
 *
 *  - The previous txid of an input is the place of its parent: height, index, output.
 *  - A key that its signature and the coin's key hash determine is not stored.
 *  - A 20-byte or 32-byte item (key hash, script hash, taproot key, public key) is
 *    stored once. Later uses are a distance inside the frame or, across frames, the
 *    item's number in the chain-wide sequence of stored items.
 *  - The DER framing of signatures, the witness program of a nested script and the
 *    second half of uncompressed keys are recomputed.
 *  - What is left of the structure goes through [RangeCoder]. Hashes, keys and
 *    signatures are random, so they are stored as they are, each kind in its own
 *    section.
 *  - Free-form bytes (pictures and texts in witness scripts, notes in outputs, coinbase
 *    scripts) have sections of their own. So the structure holds nothing but what
 *    happened: when, how much, and from which transaction to which.
 *
 * Whatever does not have the expected shape is stored literally: an unknown script
 * is an operation list, and bytes that are not even that are plain bytes. So a new
 * script or transaction type costs space, never a block.
 *
 * Frames only refer backwards. Appending never changes a frame that was written.
 */
class LeanFrame private constructor(
    private val coder: RangeCoder,
    private val view: ChainView?,
    private val items: (Long, Int) -> ByteArray,
    private val firstHeight: Long,
    private val shortBase: Long,
    private val longBase: Long,
    /** Null in frames of version 1, which have free-form bytes in their structure. */
    private val text: Text?,
    private val blobs: Section,
    private val loose: Section,
    private val short: Section,
    private val long: Section,
    private val signatures: Section,
    /** The bytes that are read are not the real ones, so nothing may be computed from them. */
    private val rehearsing: Boolean = false
) {
    /** Collects bytes while encoding; while decoding, reads them only when they are asked for. */
    private class Section(private val source: FrameSource?, private val start: Int = 0, private val length: Int = 0) {
        private val sink = MutableByteSink(if (source == null) 1024 else 1)
        private var position = 0
        val size: Int get() = sink.size

        fun put(value: ByteArray) = sink.write(value)

        /** Steps over [size] bytes and returns where they begin. */
        fun skip(size: Int): Int {
            if (position + size > length) throw ArchiveFormatException("a frame section ends too early")
            position += size
            return position - size
        }

        fun at(offset: Int, size: Int): ByteArray = source!!.read(start + offset, size)

        fun bytes(): ByteArray = sink.toByteArray()
    }

    /** Free-form bytes with a coder of their own, which is not started before somebody wants some. */
    private class Text(private val source: FrameSource?, private val start: Int = 0, private val length: Int = 0) {
        private val coder by lazy { if (source == null) RangeCoder.encoder() else RangeCoder.decoder(source.read(start, length)) }
        private val passed = ArrayList<IntArray>()

        fun put(context: Int, value: ByteArray) {
            coder.bytes(context, value, value.size)
        }

        /** The statistics depend on everything before, so that is read first when something is wanted. */
        fun take(context: Int, size: Int, reading: Boolean, rehearsing: Boolean): ByteArray {
            if (!reading) {
                passed.add(intArrayOf(context, size))
                return ByteArray(size)
            }
            if (rehearsing) {
                source!!.read(start, length)
                return ByteArray(size)
            }
            for ((before, bytes) in passed) coder.bytes(before, NOTHING, bytes)
            passed.clear()
            return coder.bytes(context, NOTHING, size)
        }

        fun bytes(): ByteArray = coder.finish()
    }

    /** An item that may not have been read yet: bytes at hand, a place in this frame, or a number. */
    private class Slot(private var bytes: ByteArray?, val size: Int, private val load: (() -> ByteArray)?) {
        fun get(): ByteArray = bytes ?: load!!().also { bytes = it }
    }

    /** False while passing over a transaction nobody asked for. */
    private var reading = true

    private fun move(section: Section, value: ByteArray, size: Int): ByteArray {
        if (encoding) {
            section.put(value)
            return value
        }
        val at = section.skip(size)
        return if (reading) section.at(at, size) else ByteArray(size)
    }

    /** Free-form bytes. Those that look random cost time in a coder and gain nothing, so they are stored as they are. */
    private fun content(context: Int, value: ByteArray, size: Int): ByteArray {
        if (text == null) return coder.bytes(context, value, size)
        if (size == 0) return NOTHING
        if (size >= LEAST_BLOB && coder.flag(C_BLOB, encoding && looksRandom(value))) return move(blobs, value, size)
        if (!encoding) return text.take(context, size, reading, rehearsing)
        text.put(context, value)
        return value
    }

    private class Item(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Item && other.bytes.contentEquals(bytes)
    }

    private val encoding = coder.encoding
    private val seen = HashMap<Item, Int>()
    private val seenList = ArrayList<Slot>()
    private val local = HashMap<Item, Int>()
    private val localOutputs = ArrayList<List<TxOutput>>()
    private val localRefs = ArrayList<TxRef>()
    private val amounts = ArrayList<Long>()
    private var lastVersion = 1
    private var lastSequence = -1
    private var lastStack = 0

    // ------------------------------------------------------------------ blocks

    private fun block(offset: Int, source: LeanBlock?, wanted: ((Long, Int) -> Boolean)?): StoredBlock {
        val height = firstHeight + offset
        val header = move(loose, source?.block?.header?.serialize() ?: NOTHING, 80)
        val count = coder.int(C_TX_COUNT, source?.block?.transactions?.size ?: 0)
        val cuts = ArrayList<Cut>()
        val pending = source?.cuts?.groupBy { it.txIndex }
        val transactions = ArrayList<StoredTransaction>(count)
        for (index in 0 until count) {
            reading = wanted == null || wanted(height, index)
            transactions.add(transaction(height, index, source?.block?.transactions?.get(index), pending?.get(index), cuts))
        }
        reading = true
        val cursor = ByteCursor(header)
        return StoredBlock(
            height,
            BlockHeader(
                cursor.readIntLe(), cursor.readBytes(32), cursor.readBytes(32),
                cursor.readIntLe(), cursor.readIntLe(), cursor.readIntLe()
            ),
            transactions,
            cuts
        )
    }

    private fun transaction(
        height: Long,
        index: Int,
        tx: com.corejbh.pocketcorelite.core.Transaction?,
        pending: List<Cut>?,
        cuts: MutableList<Cut>
    ): StoredTransaction {
        val versionKind = coder.symbol(C_VERSION + lastVersion, 2, tx?.version?.let { if (it in 0..2) it else 3 } ?: 0)
        val version = if (versionKind == 3) coder.raw(32, tx?.version?.toLong() ?: 0).toInt() else versionKind
        lastVersion = versionKind

        val recent = tx != null && tx.lockTime > 0 && tx.lockTime <= height && height - tx.lockTime < 1000
        val lockKind = coder.symbol(C_LOCK + versionKind, 2, if (tx == null || tx.lockTime == 0) 0 else if (recent) 1 else 2)
        val lockTime = when (lockKind) {
            0 -> 0
            1 -> (height - coder.number(C_LOCK_AGE, if (tx != null) height - tx.lockTime else 0)).toInt()
            else -> coder.raw(32, tx?.lockTime?.toLong() ?: 0).toInt()
        }
        val hasWitness = coder.flag(C_WITNESS + minOf(lastStack, 3) + 4 * versionKind, tx?.witnessSerialization ?: false)
        val inputCount = coder.int(C_INPUTS + (if (hasWitness) 1 else 0), tx?.inputs?.size ?: 0)
        val outputCount = coder.int(C_OUTPUTS + minOf(inputCount, 4), tx?.outputs?.size ?: 0)

        val inputs = ArrayList<StoredInput>(inputCount)
        var previous: Parent? = null
        var sequenceKind = 9
        for (i in 0 until inputCount) {
            val input = tx?.inputs?.get(i)
            val coinbase = index == 0
            var parent: Parent? = null
            var vout = -1
            if (!coinbase) {
                if (input != null) parent = locate(input.prevTxid)
                val same = coder.flag(C_SAME_PARENT + minOf(i, 1), i > 0 && parent != null && parent == previous)
                parent = if (same) previous else parent(height, parent, i)
                previous = parent
                vout = coder.number(C_VOUT + (if (same) 1 else 0), (input?.prevVout?.toLong() ?: 0) and 0xffffffffL).toInt()
            }
            val shortcut = if (input == null) 0 else if (input.sequence == lastSequence) 7 else SEQUENCES.indexOf(input.sequence).let { if (it < 0) 6 else it }
            sequenceKind = coder.symbol(C_SEQUENCE + sequenceKind + (if (hasWitness) 16 else 0), 3, shortcut)
            val sequence = when (sequenceKind) {
                7 -> lastSequence
                6 -> coder.raw(32, input?.sequence?.toLong() ?: 0).toInt()
                else -> SEQUENCES[sequenceKind]
            }
            lastSequence = sequence
            inputs.add(
                unlock(index, i, input, tx?.witnesses?.getOrNull(i), coinbase, hasWitness, parent, vout, sequence,
                    pending?.filter { it.inputIndex == i }, cuts)
            )
        }

        val outputs = ArrayList<TxOutput>(outputCount)
        var lastType = 15
        for (i in 0 until outputCount) {
            val output = tx?.outputs?.get(i)
            val type = coder.symbol(C_OUTPUT_TYPE + lastType * 16 + minOf(i, 3) * 4 + minOf(inputCount, 3), 3, output?.let { typeOf(it.scriptPubKey) } ?: 0)
            val script = lock(type, output?.scriptPubKey)
            outputs.add(TxOutput(amount(type, i == 0, output?.value ?: 0), script))
            lastType = type
        }
        val stored = StoredTransaction(version, lockTime, hasWitness, inputs, outputs)
        if (tx != null) local[Item(tx.txid())] = localRefs.size
        localRefs.add(TxRef(height, index))
        localOutputs.add(outputs)
        return stored
    }

    // ----------------------------------------------------------------- parents

    private sealed interface Parent {
        data class Near(val order: Int) : Parent
        data class Far(val ref: TxRef) : Parent
        class Unknown(val txid: ByteArray) : Parent {
            override fun equals(other: Any?) = other is Unknown && other.txid.contentEquals(txid)
            override fun hashCode() = txid.contentHashCode()
        }
    }

    private fun locate(txid: ByteArray): Parent {
        local[Item(txid)]?.let { return Parent.Near(it) }
        val ref = view!!.find(txid)
        return if (ref != null && ref.height < firstHeight) Parent.Far(ref) else Parent.Unknown(txid)
    }

    private fun parent(height: Long, value: Parent?, position: Int): Parent {
        val kind = when (value) {
            null, is Parent.Near -> 0
            is Parent.Far -> 1
            is Parent.Unknown -> 2
        }
        return when (coder.symbol(C_PARENT + minOf(position, 1), 2, kind)) {
            0 -> {
                val back = coder.int(C_NEAR, if (value is Parent.Near) localRefs.size - 1 - value.order else 0)
                if (back >= localRefs.size) throw ArchiveFormatException("a parent lies outside the frame")
                Parent.Near(localRefs.size - 1 - back)
            }
            1 -> {
                val far = value as? Parent.Far
                val age = coder.number(C_AGE + minOf(position, 1), if (far != null) height - far.ref.height else 0)
                val index = coder.int(C_INDEX, far?.ref?.txIndex ?: 0)
                if (age > height) throw ArchiveFormatException("a parent lies before the first block")
                Parent.Far(TxRef(height - age, index))
            }
            else -> Parent.Unknown(move(loose, (value as? Parent.Unknown)?.txid ?: NOTHING, 32))
        }
    }

    private fun coin(parent: Parent?, vout: Int): TxOutput? = when (parent) {
        is Parent.Near -> localOutputs[parent.order].getOrNull(vout)
        is Parent.Far -> view!!.output(parent.ref, vout)
        else -> null
    }

    // ------------------------------------------------------------------ inputs

    private fun unlock(
        txIndex: Int,
        index: Int,
        input: com.corejbh.pocketcorelite.core.TxInput?,
        stack: List<ByteArray>?,
        coinbase: Boolean,
        hasWitness: Boolean,
        parent: Parent?,
        vout: Int,
        sequence: Int,
        pending: List<Cut>?,
        cuts: MutableList<Cut>
    ): StoredInput {
        var missing = MissingKey.NONE
        var scriptSig = NOTHING
        val source = input?.scriptSig ?: NOTHING
        if (!coder.flag(C_EMPTY_SCRIPT + (if (hasWitness) 2 else 0) + minOf(index, 1), source.isEmpty())) {
            if (coinbase) {
                scriptSig = content(C_COINBASE, source, coder.int(C_COINBASE, source.size))
            } else {
                val spend = if (encoding) keyHashSpend(source, coin(parent, vout)) else null
                if (coder.flag(C_KEY_LEFT_OUT + minOf(index, 1), spend != null)) {
                    missing = MissingKey.SCRIPT_SIG
                    val signature = signature(C_SIGHASH, spend)
                    scriptSig = byteArrayOf(signature.size.toByte()) + signature
                } else {
                    val nested = nestedProgram(source, stack)
                    scriptSig = if (hasWitness && coder.flag(C_NESTED_PROGRAM, nested)) NESTED else script(INPUT, source, true)
                }
            }
        }
        var witness: List<ByteArray> = emptyList()
        if (hasWitness) {
            val count = coder.int(C_STACK + (lastStack and 7), stack?.size ?: 0)
            lastStack = count
            val given = pending.orEmpty()
            val coin = if (encoding && count == 2) coin(parent, vout) else null
            val keyLeftOut = encoding && count == 2 && parent !is Parent.Unknown && coin != null &&
                witnessKeySpend(stack!!, source, coin)
            val parts = ArrayList<ByteArray>(count)
            var kind = 0
            for (i in 0 until count) {
                val part = stack?.get(i) ?: NOTHING
                val context = C_ITEM + minOf(count, 7) * 1024 + minOf(count - 1 - i, 3) * 128 +
                    (if (scriptSig.isEmpty()) 0 else if (scriptSig === NESTED) 1 else if (scriptSig.size == 23) 2 else 3) * 16 + kind
                kind = coder.symbol(context, 4, if (encoding) kindOfItem(stack!!, i, keyLeftOut) else 0)
                parts.add(
                    when (kind) {
                        I_EMPTY -> NOTHING
                        I_KEY_LEFT_OUT -> {
                            missing = MissingKey.WITNESS
                            NOTHING
                        }
                        I_ECDSA -> signature(C_SIGHASH + 1, part)
                        I_SCHNORR -> move(signatures, part, 64)
                        I_SCHNORR_TYPED -> move(signatures, if (encoding) part.copyOf(64) else NOTHING, 64) +
                            coder.symbol(C_SCHNORR_TYPE, 8, part.lastOrNull()?.toInt()?.and(0xff) ?: 0).toByte()
                        I_KEY -> key(1, part)
                        I_LONG -> item(2, part, 32)
                        I_SCRIPT -> {
                            val here = given.filter { it.itemIndex == i }
                            cutting = Cutting(txIndex, index, i, here.toMutableList(), cuts)
                            script(WITNESS, part, false).also { cutting = null }
                        }
                        I_CONTROL -> {
                            val steps = coder.int(C_CONTROL, if (encoding) (part.size - 33) / 32 else 0)
                            val sink = MutableByteSink(33 + steps * 32)
                            sink.writeByte(coder.symbol(C_CONTROL, 8, part.firstOrNull()?.toInt()?.and(0xff) ?: 0))
                            for (step in 0..steps) {
                                sink.write(item(3 + minOf(step, 1), if (encoding) part.copyOfRange(1 + step * 32, 33 + step * 32) else NOTHING, 32))
                            }
                            sink.toByteArray()
                        }
                        I_DATA -> content(C_DATA, part, coder.int(C_DATA, part.size))
                        else -> throw ArchiveFormatException("unknown witness item kind $kind")
                    }
                )
            }
            witness = parts
        }
        if (scriptSig === NESTED) {
            val inner = witness.lastOrNull() ?: throw ArchiveFormatException("a nested program has no script")
            scriptSig = byteArrayOf(34, 0, 32) + (if (reading) sha256(inner) else ByteArray(32))
        }
        return StoredInput(
            parent = when (parent) {
                is Parent.Near -> localRefs[parent.order]
                is Parent.Far -> parent.ref
                else -> null
            },
            rawTxid = if (parent is Parent.Unknown) parent.txid else if (parent == null) ByteArray(32) else null,
            vout = vout,
            sequence = sequence,
            scriptSig = scriptSig,
            witness = witness,
            missing = missing
        )
    }

    /** The signature of a plain pay-to-key-hash spend whose key can be recovered, or null. */
    private fun keyHashSpend(script: ByteArray, coin: TxOutput?): ByteArray? {
        if (coin == null || typeOf(coin.scriptPubKey) != O_KEY_HASH) return null
        val length = script[0].toInt() and 0xff
        if (length !in 9..73 || script.size < length + 2) return null
        val signature = script.copyOfRange(1, 1 + length)
        if (Der.split(signature) == null) return null
        val keySize = script[1 + length].toInt() and 0xff
        if (keySize != script.size - length - 2 || !plainKey(script, length + 2, keySize)) return null
        val key = script.copyOfRange(length + 2, script.size)
        return if (KeyRecovery.hash160(key).contentEquals(coin.scriptPubKey.copyOfRange(3, 23))) signature else null
    }

    private fun witnessKeySpend(stack: List<ByteArray>, scriptSig: ByteArray, coin: TxOutput): Boolean {
        val key = stack[1]
        if (Der.split(stack[0]) == null || !plainKey(key, 0, key.size)) return false
        val program = when {
            scriptSig.isEmpty() && typeOf(coin.scriptPubKey) == O_WITNESS_KEY -> coin.scriptPubKey
            scriptSig.size == 23 && scriptSig[0].toInt() == 22 && scriptSig[1].toInt() == 0 && scriptSig[2].toInt() == 20 ->
                scriptSig.copyOfRange(1, 23)
            else -> return false
        }
        return KeyRecovery.hash160(key).contentEquals(program.copyOfRange(2, 22))
    }

    private fun plainKey(bytes: ByteArray, at: Int, size: Int): Boolean =
        size == 33 && (bytes[at].toInt() == 2 || bytes[at].toInt() == 3) || size == 65 && bytes[at].toInt() == 4

    private fun nestedProgram(scriptSig: ByteArray, stack: List<ByteArray>?): Boolean {
        val inner = stack?.lastOrNull() ?: return false
        return scriptSig.size == 35 && scriptSig[0].toInt() == 34 && scriptSig[1].toInt() == 0 && scriptSig[2].toInt() == 32 &&
            sha256(inner).contentEquals(scriptSig.copyOfRange(3, 35))
    }

    private fun kindOfItem(stack: List<ByteArray>, index: Int, keyLeftOut: Boolean): Int {
        val part = stack[index]
        val last = index == stack.size - 1
        val taproot = EmbeddedData.scriptIndex(stack)
        return when {
            keyLeftOut && last -> I_KEY_LEFT_OUT
            part.isEmpty() -> I_EMPTY
            taproot >= 0 && last -> I_CONTROL
            taproot == index -> I_SCRIPT
            Der.split(part) != null -> I_ECDSA
            part.size == 64 -> I_SCHNORR
            part.size == 65 && part[0].toInt() != 4 -> I_SCHNORR_TYPED
            part.size == 33 && plainKey(part, 0, 33) -> I_KEY
            last && stack.size >= 2 -> I_SCRIPT
            part.size == 32 -> I_LONG
            else -> I_DATA
        }
    }

    // ----------------------------------------------------------------- outputs

    private fun lock(type: Int, script: ByteArray?): ByteArray = when (type) {
        O_KEY_HASH -> Scripts.payToKeyHash(item(8, script?.copyOfRange(3, 23) ?: NOTHING, 20))
        O_SCRIPT_HASH -> byteArrayOf(0xa9.toByte(), 20) + item(9, script?.copyOfRange(2, 22) ?: NOTHING, 20) + 0x87.toByte()
        O_WITNESS_KEY -> byteArrayOf(0, 20) + item(10, script?.copyOfRange(2, 22) ?: NOTHING, 20)
        O_WITNESS_SCRIPT -> byteArrayOf(0, 32) + item(11, script?.copyOfRange(2, 34) ?: NOTHING, 32)
        O_TAPROOT -> byteArrayOf(0x51, 32) + item(12, script?.copyOfRange(2, 34) ?: NOTHING, 32)
        O_NOTE -> script(NOTE, script ?: NOTHING, false)
        else -> script(OUTPUT, script ?: NOTHING, false)
    }

    private fun amount(type: Int, first: Boolean, value: Long): Long {
        val context = type * 2 + (if (first) 1 else 0)
        if (coder.flag(C_ZERO + context, value == 0L)) return 0
        var back = -1
        if (encoding) {
            for (i in 0 until minOf(amounts.size, RECENT_AMOUNTS)) if (amounts[amounts.size - 1 - i] == value) {
                back = i
                break
            }
        }
        if (coder.flag(C_RECENT_AMOUNT + context, back >= 0)) {
            val at = amounts.size - 1 - coder.int(C_RECENT_AMOUNT + 64 + type, maxOf(back, 0))
            if (at < 0) throw ArchiveFormatException("an amount lies outside the frame")
            val found = amounts.removeAt(at)
            amounts.add(found)
            return found
        }
        // Amounts are typed by people and programs in decimal, so trailing zeros are kept apart.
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

    // ------------------------------------------------------------------- items

    /** A 20-byte or 32-byte value: seen in this frame, seen in the chain, or new. */
    private fun item(context: Int, value: ByteArray, size: Int): ByteArray {
        val inFrame = if (encoding) seen[Item(value)] ?: -1 else -1
        if (coder.flag(C_SEEN + context, inFrame >= 0)) {
            val back = coder.int(C_SEEN + 64 + context, if (inFrame >= 0) seenList.size - 1 - inFrame else 0)
            if (back >= seenList.size) throw ArchiveFormatException("an item lies outside the frame")
            val slot = seenList[seenList.size - 1 - back]
            if (slot.size != size) throw ArchiveFormatException("item has the wrong size")
            return if (reading) slot.get() else ByteArray(size)
        }
        val base = if (size == 20) shortBase else longBase
        val number = if (encoding) view!!.itemNumber(value).let { if (it < base) it else -1 } else -1
        val known = coder.flag(C_KNOWN + context, number >= 0)
        val slot = if (known) {
            val back = coder.number(C_KNOWN + 64 + context, if (number >= 0) base - 1 - number else 0)
            if (back >= base) throw ArchiveFormatException("an item number lies before the first item")
            Slot(if (encoding) value else null, size) { items(base - 1 - back, size) }
        } else {
            val section = if (size == 20) short else long
            if (encoding) {
                section.put(value)
                Slot(value, size, null)
            } else {
                val at = section.skip(size)
                Slot(null, size) { section.at(at, size) }
            }
        }
        if (encoding) seen[Item(value)] = seenList.size
        seenList.add(slot)
        return if (reading) slot.get() else ByteArray(size)
    }

    /** A 33-byte key: its x coordinate is an item, its first byte is one bit. */
    private fun key(context: Int, value: ByteArray): ByteArray {
        val odd = coder.flag(C_ODD, encoding && value[0].toInt() == 3)
        val x = item(16 + context, if (encoding) value.copyOfRange(1, 33) else NOTHING, 32)
        return byteArrayOf(if (odd) 3 else 2) + x
    }

    private fun signature(context: Int, value: ByteArray?): ByteArray {
        val parts = if (encoding) Der.split(value!!)!! else null
        val type = coder.symbol(context, 8, parts?.type ?: 0)
        val r = move(signatures, parts?.r ?: NOTHING, 32)
        val s = move(signatures, parts?.s ?: NOTHING, 32)
        return if (reading) Der.join(r, s, type) else NOTHING
    }

    // ----------------------------------------------------------------- scripts

    private class Operation(val kind: Int, val code: Int, val data: ByteArray)

    private class Cutting(
        val txIndex: Int,
        val inputIndex: Int,
        val itemIndex: Int,
        val pending: MutableList<Cut>,
        val done: MutableList<Cut>
    )

    private var cutting: Cutting? = null

    /**
     * A script as a list of operations. [role] keeps the statistics of output
     * scripts, input scripts and scripts inside scripts apart.
     */
    private fun script(role: Int, source: ByteArray, nests: Boolean): ByteArray {
        val operations = if (encoding) operations(source, nests) else null
        if (!coder.flag(C_SCRIPT + role, operations != null)) {
            return content(C_SCRIPT + role, source, coder.int(C_SCRIPT + role, source.size))
        }
        val out = MutableByteSink(64)
        var last = 0
        var earlier = 0
        var index = 0
        while (true) {
            val operation = operations?.getOrNull(index)
            val context = C_OPERATION + ((role * 4 + minOf(index, 3)) shl 18) + (last shl 9) + earlier
            val kind = coder.symbol(context, 4, operation?.kind ?: S_END)
            if (kind == S_END) break
            var code = 0
            val data = operation?.data ?: NOTHING
            when (kind) {
                S_CODE -> {
                    code = coder.symbol(context + (1 shl 24), 8, operation?.code ?: 0)
                    out.writeByte(code)
                    if (code == Scripts.OP_IF && last == codeState(S_CODE, 0)) cut(out)
                }
                S_SIGNATURE -> push(out, signature(C_SIGHASH + 2 + role, data))
                S_KEY -> push(out, key(2 + role, data))
                S_WIDE_KEY -> {
                    val odd = coder.flag(C_ODD + 1, encoding && data[64].toInt() and 1 == 1)
                    val x = item(24 + role, if (encoding) data.copyOfRange(1, 33) else NOTHING, 32)
                    val y = if (!reading || rehearsing) x else KeyRecovery.decompress(x, odd) ?: throw ArchiveFormatException("a stored key is not on the curve")
                    push(out, byteArrayOf(4) + x + y)
                }
                S_SHORT -> push(out, item(32 + role, data, 20))
                S_LONG -> push(out, item(40 + role, data, 32))
                S_NESTED -> push(out, script(role + 1, data, false))
                S_DATA -> {
                    val form = coder.symbol(C_PUSH + role, 2, operation?.code ?: 0)
                    val bytes = content(C_PUSH + role, data, coder.int(C_PUSH + role, data.size))
                    when (form) {
                        1 -> out.writeByte(76)
                        2 -> out.writeByte(77)
                    }
                    if (form == 2) out.writeShortLe(bytes.size) else out.writeByte(bytes.size)
                    out.write(bytes)
                }
                else -> throw ArchiveFormatException("unknown operation kind $kind")
            }
            earlier = last
            last = codeState(kind, code)
            index++
        }
        return out.toByteArray()
    }

    private fun codeState(kind: Int, code: Int) = ((kind shl 5) xor code) and 511

    /** After an empty `OP_FALSE OP_IF`: how many bytes were taken out here, zero for none. */
    private fun cut(out: MutableByteSink) {
        val place = cutting ?: return
        // Offsets of cuts refer to the original script, so earlier cuts count.
        val before = place.done.filter { it.txIndex == place.txIndex && it.inputIndex == place.inputIndex && it.itemIndex == place.itemIndex }
            .sumOf { it.length }
        val offset = out.size + before
        val next = place.pending.firstOrNull()?.takeIf { it.offset == offset }
        val length = coder.int(C_CUT, next?.length ?: 0)
        if (length == 0) return
        if (next != null) place.pending.removeAt(0)
        place.done.add(Cut(place.txIndex, place.inputIndex, place.itemIndex, offset, length))
    }

    private fun push(out: MutableByteSink, data: ByteArray) {
        when {
            data.size < 76 -> out.writeByte(data.size)
            data.size < 256 -> {
                out.writeByte(76)
                out.writeByte(data.size)
            }
            else -> {
                out.writeByte(77)
                out.writeShortLe(data.size)
            }
        }
        out.write(data)
    }

    private fun operations(script: ByteArray, nests: Boolean): List<Operation>? {
        val out = ArrayList<Operation>()
        var position = 0
        while (position < script.size) {
            val code = script[position].toInt() and 0xff
            val next = Scripts.after(script, position)
            if (next < 0) return null
            if (code == 0 || code > 78) {
                out.add(Operation(S_CODE, code, NOTHING))
                position = next
                continue
            }
            val form = if (code < 76) 0 else code - 75
            val data = script.copyOfRange(position + (if (form == 0) 1 else form + 1), next)
            val whole = nests && next == script.size && data.size > 20 && shortest(form, data.size)
            val kind = when {
                form == 0 && Der.split(data) != null -> S_SIGNATURE
                form == 0 && data.size == 33 && plainKey(data, 0, 33) -> S_KEY
                form == 0 && data.size == 65 && plainKey(data, 0, 65) && onCurve(data) -> S_WIDE_KEY
                form == 0 && data.size == 20 -> S_SHORT
                form == 0 && data.size == 32 -> S_LONG
                whole && operations(data, false) != null -> S_NESTED
                else -> S_DATA
            }
            out.add(Operation(kind, if (kind == S_DATA) form else 0, data))
            position = next
        }
        return out
    }

    private fun shortest(form: Int, size: Int): Boolean =
        form == (if (size < 76) 0 else if (size < 256) 1 else 2)

    private fun onCurve(key: ByteArray): Boolean =
        KeyRecovery.decompress(key.copyOfRange(1, 33), key[64].toInt() and 1 == 1)?.contentEquals(key.copyOfRange(33, 65)) == true

    companion object {
        const val VERSION = 2
        const val MAX_BLOCKS = 64
        private val MAGIC = byteArrayOf(0x50, 0x4c, 0x46) // "PLF"
        private val NOTHING = ByteArray(0)
        private val NESTED = ByteArray(1)
        private val SEQUENCES = intArrayOf(-1, -2, -3, 0, 1, -4)
        private const val RECENT_AMOUNTS = 64
        // The sections behind the structure, in their order.
        private const val TEXT = 1
        private const val BLOBS = 2
        private const val LOOSE = 3
        private const val SHORT = 4
        private const val LONG = 5
        private const val SIGNATURES = 6
        /** Shorter pieces are always worth a try. A script can push 520 bytes at once, and most pictures come in such pieces. */
        private const val LEAST_BLOB = 256

        /** Whether the values of the bytes are spread as evenly as in compressed or encrypted data. */
        private fun looksRandom(value: ByteArray): Boolean {
            val counts = IntArray(256)
            for (byte in value) counts[byte.toInt() and 0xff]++
            // The sum of squares is near n + n²/256 for random bytes. Text is at three times that and more.
            val n = value.size.toDouble()
            return counts.sumOf { it.toLong() * it } < 1.35 * (n + n * n / 256)
        }

        /**
         * Encodes consecutive [blocks]. [shortBase] and [longBase] are the numbers
         * of 20-byte and 32-byte items stored by all frames before this one.
         */
        fun encode(firstHeight: Long, blocks: List<LeanBlock>, view: ChainView, shortBase: Long = 0, longBase: Long = 0): ByteArray {
            require(blocks.size in 1..MAX_BLOCKS) { "a frame holds 1 to $MAX_BLOCKS blocks" }
            val coder = RangeCoder.encoder()
            val text = Text(null)
            val sections = List(5) { Section(null) }
            val encoder = LeanFrame(
                coder, view, view::item, firstHeight, shortBase, longBase, text, sections[0], sections[1], sections[2], sections[3], sections[4]
            )
            blocks.forEachIndexed { index, block -> encoder.block(index, block, null) }
            val structure = coder.finish()
            val words = text.bytes()
            val out = MutableByteSink(structure.size + words.size + sections.sumOf { it.size } + 64)
            out.write(MAGIC)
            out.writeByte(VERSION)
            out.writeByte(blocks.size)
            out.writeCompactSize(firstHeight)
            out.writeCompactSize(shortBase)
            out.writeCompactSize(longBase)
            out.writeCompactSize(structure.size.toLong())
            out.writeCompactSize(words.size.toLong())
            sections.forEach { out.writeCompactSize(it.size.toLong()) }
            out.write(structure)
            out.write(words)
            sections.forEach { out.write(it.bytes()) }
            return out.toByteArray()
        }

        /** What a frame says about itself before its contents. */
        private class Head(source: FrameSource) {
            val count: Int
            val firstHeight: Long
            val shortBase: Long
            val longBase: Long
            val parts: FrameParts
            val size: Int
            val hasText: Boolean

            init {
                val cursor = ByteCursor(source.read(0, minOf(HEAD_BYTES, source.size)))
                if (!cursor.readBytes(3).contentEquals(MAGIC)) throw ArchiveFormatException("not a lean frame")
                val version = cursor.readByte()
                if (version !in 1..VERSION) throw ArchiveFormatException("frame version $version is newer than this app")
                count = cursor.readByte()
                firstHeight = cursor.readCompactSize()
                shortBase = cursor.readCompactSize()
                longBase = cursor.readCompactSize()
                hasText = version > 1
                val sizes = List(if (hasText) 7 else 5) { cursor.readCount(1 shl 30) }
                parts = if (hasText) FrameParts(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4], sizes[5], sizes[6])
                else FrameParts(sizes[0], 0, 0, sizes[1], sizes[2], sizes[3], sizes[4])
                size = cursor.offset
                if (size.toLong() + sizes.sumOf { it.toLong() } != source.size.toLong()) {
                    throw ArchiveFormatException("frame size does not match its header")
                }
            }

            fun start(section: Int): Int {
                val sizes = listOf(parts.structure, parts.text, parts.blobs, parts.loose, parts.short, parts.long, parts.signatures)
                return size + sizes.take(section).sum()
            }
        }

        fun parts(frame: ByteArray): FrameParts = Head(FrameSource.of(frame)).parts

        fun marks(source: FrameSource): FrameMarks = Head(source).let { FrameMarks(it.start(TEXT), it.start(SHORT)) }

        /**
         * Reads a frame. With [wanted], only the chosen transactions are complete;
         * the others are walked over without fetching their hashes and signatures,
         * and must not be used. [items] answers item numbers of earlier frames.
         */
        fun decode(
            source: FrameSource,
            wanted: ((Long, Int) -> Boolean)? = null,
            items: (Long, Int) -> ByteArray
        ): List<StoredBlock> = decode(source, wanted, items, false)

        /**
         * Finds out what [decode] with the same [wanted] will read, from the structure
         * alone, so that all of it can be fetched together. [range] is told an offset
         * and a length in the frame, [item] the number and size of an item of an earlier frame.
         */
        fun needs(
            source: FrameSource,
            wanted: ((Long, Int) -> Boolean)?,
            range: (Int, Int) -> Unit,
            item: (Long, Int) -> Unit
        ) {
            val end = marks(source).structureEnd
            val rehearsal = object : FrameSource {
                override val size = source.size
                override fun read(offset: Int, length: Int): ByteArray {
                    if (offset < end) return source.read(offset, length)
                    range(offset, length)
                    return ByteArray(length)
                }
            }
            decode(rehearsal, wanted, { number, size ->
                item(number, size)
                ByteArray(size)
            }, true)
        }

        private fun decode(
            source: FrameSource,
            wanted: ((Long, Int) -> Boolean)?,
            items: (Long, Int) -> ByteArray,
            rehearsing: Boolean
        ): List<StoredBlock> {
            val head = Head(source)
            val parts = head.parts
            val structure = source.read(head.size, parts.structure)
            val reader = LeanFrame(
                RangeCoder.decoder(structure), null, items, head.firstHeight, head.shortBase, head.longBase,
                if (head.hasText) Text(source, head.start(TEXT), parts.text) else null,
                Section(source, head.start(BLOBS), parts.blobs),
                Section(source, head.start(LOOSE), parts.loose),
                Section(source, head.start(SHORT), parts.short),
                Section(source, head.start(LONG), parts.long),
                Section(source, head.start(SIGNATURES), parts.signatures),
                rehearsing
            )
            return (0 until head.count).map { reader.block(it, null, wanted) }
        }

        fun decode(frame: ByteArray, items: (Long, Int) -> ByteArray): List<StoredBlock> =
            decode(FrameSource.of(frame), null, items)

        /** The new items of a frame, in the order they are numbered. */
        fun newItems(frame: ByteArray, size: Int): List<ByteArray> {
            val head = Head(FrameSource.of(frame))
            val at = head.start(if (size == 20) SHORT else LONG)
            val count = if (size == 20) head.parts.shortItems else head.parts.longItems
            return List(count) { frame.copyOfRange(at + it * size, at + (it + 1) * size) }
        }

        private const val HEAD_BYTES = 5 + 11 * 8

        internal fun typeOf(script: ByteArray): Int = when {
            script.size == 25 && script[0].toInt() == 0x76 && script[1] == 0xa9.toByte() && script[2].toInt() == 20 &&
                script[23] == 0x88.toByte() && script[24] == 0xac.toByte() -> O_KEY_HASH
            script.size == 23 && script[0] == 0xa9.toByte() && script[1].toInt() == 20 && script[22] == 0x87.toByte() -> O_SCRIPT_HASH
            script.size == 22 && script[0].toInt() == 0 && script[1].toInt() == 20 -> O_WITNESS_KEY
            script.size == 34 && script[0].toInt() == 0 && script[1].toInt() == 32 -> O_WITNESS_SCRIPT
            script.size == 34 && script[0].toInt() == 0x51 && script[1].toInt() == 32 -> O_TAPROOT
            script.isNotEmpty() && script[0].toInt() == 0x6a -> O_NOTE
            else -> O_OTHER
        }

        internal const val O_KEY_HASH = 0
        internal const val O_SCRIPT_HASH = 1
        internal const val O_WITNESS_KEY = 2
        internal const val O_WITNESS_SCRIPT = 3
        internal const val O_TAPROOT = 4
        internal const val O_NOTE = 5
        internal const val O_OTHER = 6

        private const val I_EMPTY = 1
        private const val I_ECDSA = 2
        private const val I_SCHNORR = 3
        private const val I_SCHNORR_TYPED = 4
        private const val I_KEY = 5
        private const val I_KEY_LEFT_OUT = 6
        private const val I_LONG = 7
        private const val I_SCRIPT = 8
        private const val I_CONTROL = 9
        private const val I_DATA = 10

        private const val S_END = 0
        private const val S_CODE = 1
        private const val S_SIGNATURE = 2
        private const val S_KEY = 3
        private const val S_WIDE_KEY = 4
        private const val S_SHORT = 5
        private const val S_LONG = 6
        private const val S_NESTED = 7
        private const val S_DATA = 8

        // Script roles; a nested script uses the role after its parent's.
        private const val OUTPUT = 0
        private const val NOTE = 1
        private const val INPUT = 2
        private const val WITNESS = 4

        private const val C_TX_COUNT = 0x01000
        private const val C_VERSION = 0x02000
        private const val C_LOCK = 0x03000
        private const val C_LOCK_AGE = 0x03100
        private const val C_WITNESS = 0x04000
        private const val C_INPUTS = 0x05000
        private const val C_OUTPUTS = 0x06000
        private const val C_SAME_PARENT = 0x07000
        private const val C_PARENT = 0x07100
        private const val C_NEAR = 0x07200
        private const val C_AGE = 0x07300
        private const val C_INDEX = 0x07400
        private const val C_VOUT = 0x07500
        private const val C_SEQUENCE = 0x08000
        private const val C_EMPTY_SCRIPT = 0x09000
        private const val C_KEY_LEFT_OUT = 0x09100
        private const val C_COINBASE = 0x09200
        private const val C_NESTED_PROGRAM = 0x09300
        private const val C_STACK = 0x0a000
        private const val C_SCHNORR_TYPE = 0x0b000
        private const val C_CONTROL = 0x0b100
        private const val C_DATA = 0x0b200
        private const val C_CUT = 0x0b300
        private const val C_SIGHASH = 0x0b400
        private const val C_ODD = 0x0b500
        private const val C_BLOB = 0x0b600
        private const val C_OUTPUT_TYPE = 0x0c000
        private const val C_ZERO = 0x0d000
        private const val C_RECENT_AMOUNT = 0x0d100
        private const val C_ZEROS = 0x0d200
        private const val C_DIGITS = 0x0d300
        private const val C_SEEN = 0x0e000
        private const val C_KNOWN = 0x0e100
        private const val C_SCRIPT = 0x0f000
        private const val C_PUSH = 0x0f100
        private const val C_ITEM = 0x10000
        private const val C_OPERATION = 0x10000000
    }
}
