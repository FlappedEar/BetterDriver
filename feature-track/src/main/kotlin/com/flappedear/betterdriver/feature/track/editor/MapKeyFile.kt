package com.flappedear.betterdriver.feature.track.editor

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val Provider = "AndroidKeyStore"
private const val Transformation = "AES/GCM/NoPadding"
private const val KeyBits = 256
private const val IvBytes = 12
private const val TagBits = 128

/**
 * One file per satellite provider. The file name binds the ciphertext to its provider.
 * The legacy file survives a failed migration, but never overrides an encrypted entry.
 * Called from the loader's serial key queue.
 */
class MapKeyFile(private val legacy: File) {
    private val encrypted = legacy.resolveSibling(legacy.name + ".gcm")
    private val alias = "BetterDriver.map." + legacy.name

    fun read(): String? {
        val value = when {
            encrypted.exists() -> decrypt(encrypted.readBytes()).also { removeLegacy() }
            legacy.isFile -> legacy.readText().trim().also { write(it) }
            else -> null
        }
        return value?.takeIf { it.isNotEmpty() }
    }

    /** Clearing must work even when a key is no longer available from the system. */
    fun write(text: String) {
        val value = text.trim()
        if (value.isEmpty()) {
            removeLegacy()
            Files.deleteIfExists(encrypted.toPath())
        } else {
            val cipher = Cipher.getInstance(Transformation)
            cipher.init(Cipher.ENCRYPT_MODE, secret(create = true))
            check(cipher.iv.size == IvBytes)
            cipher.updateAAD(legacy.name.toByteArray())
            replace(cipher.iv + cipher.doFinal(value.toByteArray()))
            removeLegacy()
        }
    }

    private fun removeLegacy() {
        check(!legacy.isDirectory)
        Files.deleteIfExists(legacy.toPath())
    }

    private fun replace(data: ByteArray) {
        encrypted.parentFile?.mkdirs()
        val tmp = encrypted.resolveSibling(encrypted.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(data)
                out.fd.sync()
            }
            Files.move(
                tmp.toPath(), encrypted.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            tmp.delete()
        }
    }

    private fun decrypt(data: ByteArray): String {
        require(data.size > IvBytes)
        val cipher = Cipher.getInstance(Transformation)
        cipher.init(Cipher.DECRYPT_MODE, secret(create = false), GCMParameterSpec(TagBits, data, 0, IvBytes))
        cipher.updateAAD(legacy.name.toByteArray())
        return cipher.doFinal(data, IvBytes, data.size - IvBytes).decodeToString()
    }

    private fun secret(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(Provider).apply { load(null) }
        val key = store.getKey(alias, null) as? SecretKey
        if (key != null) return key
        check(create)
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(alias, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KeyBits)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, Provider).run {
            init(spec)
            generateKey()
        }
    }
}
