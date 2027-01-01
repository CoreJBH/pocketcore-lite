package com.corejbh.pocketcorelite.archive

import com.corejbh.pocketcorelite.core.Block
import com.corejbh.pocketcorelite.core.BlockHeader
import com.corejbh.pocketcorelite.core.Hashes
import com.corejbh.pocketcorelite.core.Transaction
import com.corejbh.pocketcorelite.core.TxInput
import com.corejbh.pocketcorelite.core.TxOutput
import java.math.BigInteger
import java.util.Random

/** Makes real ECDSA signatures with plain BigInteger arithmetic. Test keys only. */
class TestSigner(private val random: Random, compressed: Boolean = true) {
    private val secret = BigInteger(255, random).add(BigInteger.ONE)
    private val point = times(secret)
    val x = bytes(point.first)
    val y = bytes(point.second)
    val key: ByteArray = if (compressed) byteArrayOf(if (point.second.testBit(0)) 3 else 2) + x else byteArrayOf(4) + x + y
    val keyHash: ByteArray = KeyRecovery.hash160(key)

    fun sign(message: ByteArray, low: Boolean = true): Pair<ByteArray, ByteArray> {
        val nonce = BigInteger(255, random).add(BigInteger.ONE)
        val r = times(nonce).first.mod(N)
        var s = nonce.modInverse(N).multiply(BigInteger(1, message).add(r.multiply(secret))).mod(N)
        if (low && s > N.shiftRight(1)) s = N.subtract(s)
        return Pair(bytes(r), bytes(s))
    }

    fun signature(message: ByteArray, type: Int = 1): ByteArray = sign(message).let { (r, s) -> Der.join(r, s, type) }

    companion object {
        private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
        val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
        private val G = Pair(
            BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16),
            BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
        )

        fun bytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            return ByteArray(32).also { for (i in 0 until minOf(32, raw.size)) it[31 - i] = raw[raw.size - 1 - i] }
        }

        private fun add(a: Pair<BigInteger, BigInteger>?, b: Pair<BigInteger, BigInteger>?): Pair<BigInteger, BigInteger>? {
            if (a == null) return b
            if (b == null) return a
            if (a.first == b.first && a.second != b.second) return null
            val slope = if (a == b) {
                BigInteger.valueOf(3).multiply(a.first.pow(2)).multiply(a.second.shiftLeft(1).modInverse(P))
            } else {
                b.second.subtract(a.second).multiply(b.first.subtract(a.first).mod(P).modInverse(P))
            }.mod(P)
            val x = slope.pow(2).subtract(a.first).subtract(b.first).mod(P)
            return Pair(x, slope.multiply(a.first.subtract(x)).subtract(a.second).mod(P))
        }

        private fun times(k: BigInteger): Pair<BigInteger, BigInteger> {
            var sum: Pair<BigInteger, BigInteger>? = null
            var power: Pair<BigInteger, BigInteger>? = G
            for (bit in 0 until k.bitLength()) {
                if (k.testBit(bit)) sum = add(sum, power)
                power = add(power, power)
            }
            return sum!!
        }
    }
}

/**
 * A made-up chain with every kind of spend the format treats specially, and some
 * it has never heard of. Key-hash spends carry valid signatures, because the
 * archive leaves their keys out.
 */
class TestChain(seed: Long = 1) {
    private val random = Random(seed)
    private val signers = List(6) { TestSigner(random, compressed = it != 0) }
    private class Owned(val txid: ByteArray, val vout: Int, val output: TxOutput, val spend: Spend)
    private enum class Spend { KEY_HASH, WITNESS_KEY, NESTED_KEY, NESTED_MULTISIG, TAPROOT_KEY, INSCRIPTION, ODD }

    private val coins = ArrayList<Owned>()
    val blocks = ArrayList<Block>()

    fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private fun signer(output: TxOutput): TestSigner {
        val hash = output.scriptPubKey
        return signers.first { s ->
            hash.contentEquals(Scripts.payToKeyHash(s.keyHash)) || hash.contentEquals(byteArrayOf(0, 20) + s.keyHash) ||
                hash.contentEquals(nested(byteArrayOf(0, 20) + s.keyHash))
        }
    }

    private fun nested(program: ByteArray) = byteArrayOf(0xa9.toByte(), 20) + KeyRecovery.hash160(program) + 0x87.toByte()

    private fun multisig() = byteArrayOf(0x52, 33) + signers[1].key + byteArrayOf(33) + signers[2].key +
        byteArrayOf(33) + signers[3].key + byteArrayOf(0x53, 0xae.toByte())

    private fun lock(spend: Spend): ByteArray = when (spend) {
        Spend.KEY_HASH -> Scripts.payToKeyHash(signers[random.nextInt(3)].keyHash)
        Spend.WITNESS_KEY -> byteArrayOf(0, 20) + signers[1 + random.nextInt(5)].keyHash
        Spend.NESTED_KEY -> nested(byteArrayOf(0, 20) + signers[1 + random.nextInt(5)].keyHash)
        Spend.NESTED_MULTISIG -> nested(byteArrayOf(0, 32) + Hashes.sha256(multisig()))
        Spend.TAPROOT_KEY, Spend.INSCRIPTION -> byteArrayOf(0x51, 32) + bytes(32)
        // A witness version nobody uses yet, and a script that is not even one.
        Spend.ODD -> if (random.nextBoolean()) byteArrayOf(0x52, 24) + bytes(24) else byteArrayOf(0x4d, 0x7f) + bytes(3)
    }

    fun inscription(content: ByteArray): ByteArray {
        val chunks = content.toList().chunked(520).map { it.toByteArray() }
        return byteArrayOf(32) + bytes(32) + byteArrayOf(0xac.toByte(), 0, 0x63, 3) + "ord".toByteArray() +
            byteArrayOf(1, 1, 9) + "image/png".toByteArray() + byteArrayOf(0) +
            chunks.map { byteArrayOf(77, it.size.toByte(), (it.size ushr 8).toByte()) + it }.fold(ByteArray(0)) { a, b -> a + b } +
            byteArrayOf(0x68)
    }

    fun mine(transactions: Int = 6): Block {
        val height = blocks.size
        val made = ArrayList<Transaction>()
        val fresh = ArrayList<Owned>()
        val reward = List(3) { TxOutput(5_000_000_000L / (it + 1), lock(Spend.entries[random.nextInt(7)])) }
        val coinbase = Transaction(
            2, listOf(TxInput(ByteArray(32), -1, byteArrayOf(4) + bytes(4) + height.toByte(), -1)),
            reward + TxOutput(0, byteArrayOf(0x6a, 36, 0xaa.toByte(), 0x21, 0xa9.toByte(), 0xed.toByte()) + bytes(32)),
            listOf(listOf(ByteArray(32))), 0, true
        )
        made.add(coinbase)
        repeat(if (coins.size < 9) 0 else transactions) {
            val inputs = List(1 + random.nextInt(minOf(4, coins.size))) { coins.removeAt(random.nextInt(coins.size)) }
            val outputs = List(1 + random.nextInt(5)) {
                TxOutput(1000L * random.nextInt(100_000), lock(Spend.entries[random.nextInt(7)]))
            } + if (random.nextInt(3) == 0) listOf(TxOutput(0, byteArrayOf(0x6a, 0x5d, 6) + bytes(6))) else emptyList()
            made.add(sign(inputs, outputs, if (random.nextInt(4) == 0) 3 + random.nextInt() else 2, if (random.nextBoolean()) height else 0))
            // Coins of this block may be spent in this block.
            own(made.last(), coins)
        }
        // The coin of the first block can never be spent.
        if (height > 0) own(coinbase, fresh)
        coins.addAll(fresh)
        val header = BlockHeader(
            0x20000000, blocks.lastOrNull()?.blockHash() ?: ByteArray(32), ByteArray(32),
            1_700_000_000 + height * 600, 0x1702f128, random.nextInt()
        )
        val draft = Block(header, made)
        return Block(header.copy(merkleRoot = draft.computedMerkleRoot()), made).also(blocks::add)
    }

    /** A chain that shares everything but the newest [count] blocks, and goes on from there on its own. */
    fun fork(count: Int): TestChain {
        val other = TestChain(random.nextLong())
        other.blocks.addAll(blocks.dropLast(count))
        return other
    }

    private fun own(tx: Transaction, into: MutableList<Owned>) {
        val txid = tx.txid()
        tx.outputs.forEachIndexed { vout, output ->
            if (output.scriptPubKey[0].toInt() == 0x6a) return@forEachIndexed
            val type = LeanFrame.typeOf(output.scriptPubKey)
            val spend = when {
                type == LeanFrame.O_KEY_HASH -> Spend.KEY_HASH
                type == LeanFrame.O_WITNESS_KEY -> Spend.WITNESS_KEY
                type == LeanFrame.O_TAPROOT -> if (random.nextBoolean()) Spend.TAPROOT_KEY else Spend.INSCRIPTION
                output.scriptPubKey.contentEquals(nested(byteArrayOf(0, 32) + Hashes.sha256(multisig()))) -> Spend.NESTED_MULTISIG
                type == LeanFrame.O_SCRIPT_HASH -> Spend.NESTED_KEY
                else -> Spend.ODD
            }
            into.add(Owned(txid, vout, output, spend))
        }
    }

    private fun sign(inputs: List<Owned>, outputs: List<TxOutput>, version: Int, lockTime: Int): Transaction {
        val scripts = inputs.map {
            when (it.spend) {
                Spend.NESTED_KEY -> byteArrayOf(22, 0, 20) + signer(it.output).keyHash
                Spend.NESTED_MULTISIG -> byteArrayOf(34, 0, 32) + Hashes.sha256(multisig())
                Spend.ODD -> bytes(random.nextInt(30))
                else -> ByteArray(0)
            }
        }
        val drafts = inputs.mapIndexed { i, it -> TxInput(it.txid, it.vout, scripts[i], if (random.nextInt(9) == 0) random.nextInt() else -3) }
        val witness = inputs.any { it.spend != Spend.KEY_HASH && it.spend != Spend.ODD }
        val draft = Transaction(version, drafts, outputs, inputs.map { emptyList() }, lockTime, witness)
        val hashes = SignatureHash(draft)
        val stacks = inputs.mapIndexed { i, it ->
            val type = intArrayOf(1, 1, 1, 2, 3, 0x81, 0x83)[random.nextInt(7)]
            when (it.spend) {
                Spend.WITNESS_KEY, Spend.NESTED_KEY -> signer(it.output).let { s ->
                    listOf(s.signature(hashes.segwit(i, Scripts.payToKeyHash(s.keyHash), it.output.value, type), type), s.key)
                }
                Spend.NESTED_MULTISIG -> listOf(ByteArray(0), signers[1].signature(bytes(32)), signers[2].signature(bytes(32)), multisig())
                Spend.TAPROOT_KEY -> listOf(if (random.nextInt(4) == 0) bytes(64) + 1.toByte() else bytes(64))
                Spend.INSCRIPTION -> listOf(bytes(64), inscription(bytes(random.nextInt(3000))), byteArrayOf(0xc0.toByte()) + bytes(32 + 32 * random.nextInt(3)))
                else -> emptyList()
            }
        }
        val signed = drafts.mapIndexed { i, input ->
            if (inputs[i].spend != Spend.KEY_HASH) input else {
                val s = signer(inputs[i].output)
                val type = intArrayOf(1, 1, 2, 3, 0x82)[random.nextInt(5)]
                val signature = s.signature(hashes.legacy(i, inputs[i].output.scriptPubKey, type), type)
                input.copy(scriptSig = byteArrayOf(signature.size.toByte()) + signature + s.key.size.toByte() + s.key)
            }
        }
        return draft.copy(inputs = signed, witnesses = stacks)
    }
}
