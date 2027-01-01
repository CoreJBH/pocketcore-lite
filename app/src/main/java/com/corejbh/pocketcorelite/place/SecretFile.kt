package com.corejbh.pocketcorelite.place

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.corejbh.pocketcorelite.archive.DriveKeys
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The permission for Google Drive, encrypted with a key that never leaves the
 * Android Keystore. When it cannot be read any more the owner connects again;
 * nothing of the archive depends on it.
 */
internal class SecretFile(private val file: File) {
    private var loaded = false
    private var keys: DriveKeys? = null

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    @Synchronized
    fun load(): DriveKeys? {
        if (loaded) return keys
        if (file.isFile) try {
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            val saved = Properties().apply { load(ByteArrayInputStream(cipher.doFinal(bytes, IV, bytes.size - IV))) }
            keys = DriveKeys(saved.getProperty("id"), saved.getProperty("secret"), saved.getProperty("refresh"))
        } catch (error: Exception) {
            Log.w("ArchivePlace", "The saved Drive permission cannot be read; it has to be given again")
        }
        loaded = true
        return keys
    }

    @Synchronized
    fun save(next: DriveKeys) {
        val saved = Properties()
        saved["id"] = next.clientId
        saved["secret"] = next.clientSecret
        next.refreshToken?.let { saved["refresh"] = it }
        val plain = ByteArrayOutputStream().also { saved.store(it, null) }.toByteArray()
        val sealed = try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            check(cipher.iv.size == IV)
            cipher.iv + cipher.doFinal(plain)
        } catch (error: Exception) {
            throw IOException("This phone cannot keep the permission safely", error)
        }
        val temporary = File(file.path + ".tmp")
        temporary.writeBytes(sealed)
        if (!temporary.renameTo(file)) throw IOException("cannot keep the permission")
        keys = next
        loaded = true
    }

    private companion object {
        const val ALIAS = "pocketcore-archive-drive"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
