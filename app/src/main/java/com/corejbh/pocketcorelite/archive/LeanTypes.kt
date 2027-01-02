package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxInput
import com.corejbh.pocketcorelite.core.TxOutput
import com.corejbh.pocketcorelite.core.TxRef

/** Bytes taken out of one witness script: [length] bytes that stood at [offset]. */
data class Cut(val txIndex: Int, val inputIndex: Int, val itemIndex: Int, val offset: Int, val length: Int)

/**
 * A block as the archive keeps it: the block itself, or the block without the
 * embedded files and text that [EmbeddedData] removed, and the list of what was
 * removed. With no cuts, [block] is the original, byte for byte.
 */
class LeanBlock(val block: Block, val cuts: List<Cut>) {
    val isWhole: Boolean get() = cuts.isEmpty()

    /**
     * What a kept block still proves about itself: its header hash, and every
     * txid through the merkle root. Embedded data lives in the witness, which
     * txids do not cover, so this holds for a block with cuts as well.
     */
    fun matchesHeader(): Boolean = block.computedMerkleRoot().contentEquals(block.header.merkleRoot)
}

/**
 * Removes files and text embedded in witness scripts.
 *
 * Inscriptions put their content in a branch that never runs: `OP_FALSE OP_IF`,
 * the content, `OP_ENDIF`. Nothing in such a branch can affect whether a spend
 * is valid, an amount or an address, whatever protocol wrote it. A branch with an
 * `OP_ELSE` or a nested condition is left alone, because part of it may run.
 *
 * What is lost with the content: the block no longer serializes to its original
 * bytes, its witness commitment cannot be checked again, and the signature of
 * that one input cannot be checked again.
 */
object EmbeddedData {
    /** Shorter branches are not worth a cut record. */
    const val MINIMUM = 8

    fun strip(block: Block): LeanBlock {
        val cuts = ArrayList<Cut>()
        val transactions = block.transactions.mapIndexed { txIndex, tx ->
            if (!tx.witnessSerialization) return@mapIndexed tx
            var changed = false
            val witnesses = tx.witnesses.mapIndexed { inputIndex, stack ->
                val at = scriptIndex(stack)
                val found = if (at < 0) emptyList() else branches(stack[at])
                if (found.isEmpty()) stack else {
                    changed = true
                    val script = stack[at]
                    val sink = com.corejbh.pocketcorelite.core.MutableByteSink(64)
                    var from = 0
                    for ((start, end) in found) {
                        sink.write(script.copyOfRange(from, start))
                        cuts.add(Cut(txIndex, inputIndex, at, start, end - start))
                        from = end
                    }
                    sink.write(script.copyOfRange(from, script.size))
                    stack.toMutableList().also { it[at] = sink.toByteArray() }
                }
            }
            if (changed) tx.copy(witnesses = witnesses) else tx
        }
        return if (cuts.isEmpty()) LeanBlock(block, cuts) else LeanBlock(Block(block.header, transactions), cuts)
    }

    /** The script of a taproot script spend, the only witness item content is embedded in. */
    fun scriptIndex(stack: List<ByteArray>): Int {
        val control = stack.lastOrNull() ?: return -1
        val isControl = stack.size >= 2 && control.size >= 33 && control.size % 32 == 1 && (control[0].toInt() and 0xff) >= 0xc0
        return if (isControl) stack.size - 2 else -1
    }

    /** Start and end of the content of every dead branch, in order. */
    fun branches(script: ByteArray): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var position = 0
        var previous = -1
        while (position < script.size) {
            val op = script[position].toInt() and 0xff
            position = Scripts.after(script, position)
            if (position < 0) return if (out.isEmpty()) emptyList() else out
            if (op == Scripts.OP_IF && previous == 0) {
                val end = endOfBranch(script, position)
                if (end - position >= MINIMUM) {
                    out.add(Pair(position, end))
                    position = end
                }
            }
            previous = op
        }
        return out
    }

    private fun endOfBranch(script: ByteArray, from: Int): Int {
        var position = from
        while (position in 0 until script.size) {
            val op = script[position].toInt() and 0xff
            if (op == Scripts.OP_ENDIF) return position
            if (op in Scripts.OP_IF..0x67) return -1
            position = Scripts.after(script, position)
        }
        return -1
    }
}

internal object Scripts {
    const val OP_IF = 0x63
    const val OP_ENDIF = 0x68

    /** The position after the operation at [position], or -1 when it runs past the end. */
    fun after(script: ByteArray, position: Int): Int {
        val op = script[position].toInt() and 0xff
        val next = when {
            op < 76 -> position + 1 + op
            op == 76 -> if (position + 1 < script.size) position + 2 + (script[position + 1].toInt() and 0xff) else -1
            op == 77 -> if (position + 2 < script.size) {
                position + 3 + (script[position + 1].toInt() and 0xff) + ((script[position + 2].toInt() and 0xff) shl 8)
            } else -1
            op == 78 -> -1
            else -> position + 1
        }
        return if (next > script.size) -1 else next
    }

    fun payToKeyHash(hash: ByteArray): ByteArray =
        byteArrayOf(0x76, 0xa9.toByte(), 0x14) + hash + byteArrayOf(0x88.toByte(), 0xac.toByte())
}

/** Where the archive finds what a frame only points at. Everything here is public chain data. */
interface ChainView {
    /** The place of a transaction in the chain, or null when it is not known. */
    fun find(txid: ByteArray): TxRef?
    fun txid(ref: TxRef): ByteArray
    fun output(ref: TxRef, vout: Int): TxOutput?

    /**
     * The number of an earlier appearance of a 20-byte or 32-byte item, or -1.
     * Answering -1 for an item that did appear costs space and nothing else.
     */
    fun itemNumber(item: ByteArray): Long
    fun item(number: Long, size: Int): ByteArray
}

/** Which key a stored input leaves out. */
enum class MissingKey { NONE, SCRIPT_SIG, WITNESS }

class StoredInput(
    /** The transaction that made the coin, or null for a coinbase or an unknown parent. */
    val parent: TxRef?,
    /** Set only when [parent] is null. */
    val rawTxid: ByteArray?,
    val vout: Int,
    val sequence: Int,
    /** Without the key when [missing] is SCRIPT_SIG: the signature push alone. */
    val scriptSig: ByteArray,
    /** With an empty last item when [missing] is WITNESS. */
    val witness: List<ByteArray>,
    val missing: MissingKey
)

/**
 * A transaction as a frame holds it. Amounts, addresses, signatures and the
 * places of the parents are all here; [restore] needs the parents themselves to
 * put back their txids and the keys the signatures give away.
 */
class StoredTransaction(
    val version: Int,
    val lockTime: Int,
    val hasWitness: Boolean,
    val inputs: List<StoredInput>,
    val outputs: List<TxOutput>
) {
    /**
     * Puts the transaction back together.
     *
     * To find a key from its signature takes far more time than everything else here
     * together. With [original], the transaction this one was made from, that is done
     * for some of the keys only, see [isWorked], and the others are taken from there.
     * It is meant for the comparison right after encoding, which still covers every
     * other byte.
     */
    fun restore(view: ChainView, original: Transaction? = null): Transaction {
        val inputs = inputs.map {
            TxInput(it.rawTxid ?: view.txid(it.parent!!), it.vout, it.scriptSig, it.sequence)
        }
        val partial = Transaction(version, inputs, outputs, this.inputs.map { it.witness }, lockTime, hasWitness)
        if (this.inputs.none { it.missing != MissingKey.NONE }) return partial
        // Neither hashing scheme reads the scripts that still miss their key.
        val hashes = SignatureHash(partial)
        val scriptSigs = arrayOfNulls<ByteArray>(inputs.size)
        val witnesses = partial.witnesses.toMutableList()
        var worked = 0
        this.inputs.forEachIndexed { index, input ->
            if (input.missing == MissingKey.NONE) return@forEachIndexed
            if (original != null) {
                val inScript = input.missing == MissingKey.SCRIPT_SIG
                val signature = if (inScript) input.scriptSig else input.witness[0]
                if (!isWorked(signature, worked == 0 && (inputs.size >= 253 || outputs.size >= 253))) {
                    if (inScript) scriptSigs[index] = input.scriptSig + original.inputs[index].scriptSig.let { it.copyOfRange(minOf(input.scriptSig.size, it.size), it.size) }
                    else witnesses[index] = listOf(input.witness[0], original.witnesses[index].last())
                    return@forEachIndexed
                }
                worked++
            }
            val coin = view.output(input.parent!!, input.vout)
                ?: throw ArchiveFormatException("the coin spent at input $index is missing")
            if (input.missing == MissingKey.SCRIPT_SIG) {
                val signature = input.scriptSig.copyOfRange(1, input.scriptSig.size)
                val key = recover(signature, coin.scriptPubKey.copyOfRange(3, 23)) { type ->
                    hashes.legacy(index, coin.scriptPubKey, type)
                }
                scriptSigs[index] = input.scriptSig + byteArrayOf(key.size.toByte()) + key
            } else {
                val program = if (input.scriptSig.isEmpty()) coin.scriptPubKey else input.scriptSig.copyOfRange(1, 23)
                val hash = program.copyOfRange(2, 22)
                val key = recover(input.witness[0], hash) { type ->
                    hashes.segwit(index, Scripts.payToKeyHash(hash), coin.value, type)
                }
                witnesses[index] = listOf(input.witness[0], key)
            }
        }
        return partial.copy(
            inputs = inputs.mapIndexed { index, input -> scriptSigs[index]?.let { input.copy(scriptSig = it) } ?: input },
            witnesses = witnesses
        )
    }

    /**
     * Which keys are found again right after encoding. A key is left out only of the
     * plain forms of a spend, and only when its hash is the one in the coin. Such a
     * spend is valid only if the signature fits that key, so every block of the chain
     * already says that the key can be found. What is left to go wrong is how this app
     * computes the signed message. That depends on the kind of signature and not on the
     * single one. So all rare kinds are tried, and one in sixty-four of the common one.
     */
    private fun isWorked(signature: ByteArray, large: Boolean): Boolean =
        large || signature.last().toInt() != SIGHASH_ALL || (signature[signature.size / 2].toInt() and 63) == 0

    private fun recover(signature: ByteArray, keyHash: ByteArray, message: (Int) -> ByteArray): ByteArray {
        val parts = Der.split(signature) ?: throw ArchiveFormatException("a stored signature is not canonical")
        return KeyRecovery.recover(parts.r, parts.s, message(parts.type)) {
            KeyRecovery.hash160(it).contentEquals(keyHash)
        } ?: throw ArchiveFormatException("no key fits a stored signature")
    }
}

private const val SIGHASH_ALL = 1

/** Splits a DER signature into its two numbers when the framing carries nothing else. */
internal object Der {
    class Parts(val r: ByteArray, val s: ByteArray, val type: Int)

    fun split(bytes: ByteArray): Parts? {
        if (bytes.size !in 9..73 || bytes[0] != 0x30.toByte() || bytes[1].toInt() != bytes.size - 3) return null
        if (bytes[2] != 2.toByte()) return null
        val rLength = bytes[3].toInt()
        if (rLength <= 0 || 4 + rLength + 2 >= bytes.size || bytes[4 + rLength] != 2.toByte()) return null
        val sLength = bytes[5 + rLength].toInt()
        if (sLength <= 0 || 6 + rLength + sLength + 1 != bytes.size) return null
        val r = number(bytes, 4, rLength) ?: return null
        val s = number(bytes, 6 + rLength, sLength) ?: return null
        return Parts(r, s, bytes.last().toInt() and 0xff)
    }

    private fun number(bytes: ByteArray, at: Int, length: Int): ByteArray? {
        var from = at
        var size = length
        if (bytes[at] == 0.toByte()) {
            if (length < 2 || bytes[at + 1] >= 0) return null
            from++
            size--
        } else if (bytes[at] < 0) return null
        if (size > 32) return null
        return ByteArray(32).also { System.arraycopy(bytes, from, it, 32 - size, size) }
    }

    fun join(r: ByteArray, s: ByteArray, type: Int): ByteArray {
        val a = trim(r)
        val b = trim(s)
        return byteArrayOf(0x30, (4 + a.size + b.size).toByte(), 2, a.size.toByte()) + a +
            byteArrayOf(2, b.size.toByte()) + b + type.toByte()
    }

    private fun trim(value: ByteArray): ByteArray {
        var start = 0
        while (start < 31 && value[start] == 0.toByte()) start++
        val body = value.copyOfRange(start, 32)
        return if (body[0] < 0) byteArrayOf(0) + body else body
    }
}

internal fun sha256(bytes: ByteArray): ByteArray = Hashes.sha256(bytes)
