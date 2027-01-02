package com.corejbh.pocketcorelite.bitcoind

import com.corejbh.pocketcorelite.chain.OwnCoin
import com.corejbh.pocketcorelite.chain.OwnTransactions
import com.corejbh.pocketcorelite.core.Hashes

/**
 * Tells [OwnTransactions] which scripts belong to a descriptor the owner saved.
 * Bitcoin Core derives them, so nothing here knows how keys become addresses.
 */
internal object OwnWallet {
    /** The same descriptor always has this name, and the name does not tell the descriptor. */
    fun nameOf(descriptor: String): String = Hashes.hex(Hashes.sha256(("own 1 " + descriptor).toByteArray()))

    /**
     * Registers [descriptor], which [input] led to. Returns what the owner should know
     * about it, or null when there is nothing to say.
     */
    suspend fun register(client: RpcClient, own: OwnTransactions, input: String, descriptor: String): String? {
        val name = nameOf(descriptor)
        if (own.knows(name)) return null
        val scripts = try {
            client.scriptsOf(descriptor, Descriptors.hasRange(descriptor)) +
                // A bare key was read as its receive branch. What the wallet sends itself as change is on the next one.
                (Descriptors.changeBranch(input, descriptor)?.let { client.scriptsOf(client.descriptorInfo(it).descriptor, true) } ?: emptyList())
        } catch (error: RpcException) {
            if (error.code == RpcCode.TRANSPORT) throw error
            return "This kind of descriptor has no addresses, so its transactions are not kept on the phone."
        }
        own.register(name, scripts)
        return null
    }

    /** What a scan of the unspent coins found, for the transactions whose blocks left before the wallet was registered. */
    fun found(own: OwnTransactions, descriptor: String, coins: List<ScannedUtxo>) = own.found(
        nameOf(descriptor),
        coins.filter { it.txid.length == 64 }.map { OwnCoin(Hashes.fromHex(it.txid).reversedArray(), it.height) }
    )
}
