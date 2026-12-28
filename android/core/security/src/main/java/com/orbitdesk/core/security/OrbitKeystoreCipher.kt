package com.orbitdesk.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Envelope format produced by [OrbitKeystoreCipher]:
 * `[1B version=1][1B ivLen=12][12B random IV][ciphertext + 16B GCM auth tag]`.
 */
interface VaultCipher {
    val keystoreAlias: String
    fun encrypt(plaintext: ByteArray, aad: ByteArray): Result<ByteArray>
    fun decrypt(envelope: ByteArray, aad: ByteArray): Result<ByteArray>
}

class KeystoreInvalidatedException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Android Keystore-backed AES-256-GCM cipher.
 * Keys never leave the hardware-backed TEE/StrongBox keystore when available.
 */
class OrbitKeystoreCipher(
    override val keystoreAlias: String = DEFAULT_VAULT_KEY_ALIAS,
) : VaultCipher {

    companion object {
        const val DEFAULT_VAULT_KEY_ALIAS: String = "orbitdesk_vault_master_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ENVELOPE_VERSION: Byte = 1
        private const val GCM_TAG_BITS = 128
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(keystoreAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keystoreAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): Result<ByteArray> = runCatching {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            if (aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            ByteArrayOutputStream(2 + iv.size + ciphertext.size).apply {
                write(ENVELOPE_VERSION.toInt())
                write(iv.size)
                write(iv)
                write(ciphertext)
            }.toByteArray()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeystoreInvalidatedException("Android Keystore key was invalidated", e)
        } catch (e: UnrecoverableKeyException) {
            throw KeystoreInvalidatedException("Android Keystore key is unrecoverable", e)
        }
    }

    override fun decrypt(envelope: ByteArray, aad: ByteArray): Result<ByteArray> = runCatching {
        require(envelope.size > 16) { "Malformed encrypted vault envelope" }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported vault envelope version: ${envelope[0]}" }
        val ivLen = envelope[1].toInt() and 0xFF
        require(ivLen in 12..16 && envelope.size > 2 + ivLen + 16) { "Invalid GCM IV length" }
        val iv = envelope.copyOfRange(2, 2 + ivLen)
        val ciphertext = envelope.copyOfRange(2 + ivLen, envelope.size)

        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            if (aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            cipher.doFinal(ciphertext)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeystoreInvalidatedException("Android Keystore key was invalidated", e)
        } catch (e: UnrecoverableKeyException) {
            throw KeystoreInvalidatedException("Android Keystore key is unrecoverable", e)
        }
    }
}
