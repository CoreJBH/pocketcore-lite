package com.corejbh.pocketcorelite.archive

/**
 * libsecp256k1, the library Bitcoin Core checks signatures with, for finding left-out
 * keys about ten times faster than [KeyRecovery] does in Kotlin. Where it cannot be
 * loaded, [KeyRecovery] works without it and gives the same answers.
 */
internal object NativeKeys {
    val isLoaded: Boolean = try {
        System.loadLibrary("archivekeys")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic
    external fun recover(signature: ByteArray, id: Int, message: ByteArray, out: ByteArray): Boolean

    @JvmStatic
    external fun decompress(compressed: ByteArray, out: ByteArray): Boolean
}
