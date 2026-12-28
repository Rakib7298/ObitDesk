package com.orbitdesk.core.security

import com.orbitdesk.core.database.dao.SecretMetadataDao
import com.orbitdesk.core.database.entity.SecretMetadataEntity
import java.io.File
import java.util.UUID

/**
 * File-backed Keystore-encrypted secret vault.
 *
 * Encrypted bytes are written atomically to app-private `vaultDir/<vaultKeyId>.enc`.
 * Only opaque [SecretMetadataEntity] references are persisted to Room.
 */
class OrbitSecretVault(
    private val vaultDir: File,
    private val cipher: VaultCipher,
    private val secretMetadataDao: SecretMetadataDao? = null,
) {
    init {
        if (!vaultDir.exists()) {
            vaultDir.mkdirs()
        }
    }

    private fun blobFile(vaultKeyId: String): File {
        require(vaultKeyId.matches(Regex("^[a-zA-Z0-9_-]{8,96}$"))) {
            "Invalid vaultKeyId format"
        }
        return File(vaultDir, "$vaultKeyId.enc")
    }

    private fun buildAad(ownerType: String, ownerId: String, secretKind: String, vaultKeyId: String): ByteArray =
        "orbitdesk:vault:v1:$ownerType:$ownerId:$secretKind:$vaultKeyId".toByteArray(Charsets.UTF_8)

    /**
     * Encrypt and store a secret atomically, returning its opaque `vaultKeyId`.
     */
    suspend fun putSecret(
        ownerType: String,
        ownerId: String,
        secretKind: String,
        plaintext: ByteArray,
        existingVaultKeyId: String? = null,
    ): Result<SecretMetadataEntity> {
        val vaultKeyId = existingVaultKeyId ?: "vk_${UUID.randomUUID().toString().replace("-", "")}"
        val aad = buildAad(ownerType, ownerId, secretKind, vaultKeyId)
        val encrypted = cipher.encrypt(plaintext, aad).getOrElse { return Result.failure(it) }

        return runCatching {
            if (!vaultDir.exists()) vaultDir.mkdirs()
            val target = blobFile(vaultKeyId)
            val tmp = File(vaultDir, "$vaultKeyId.tmp")
            tmp.writeBytes(encrypted)
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "Atomic vault file commit failed" }

            val now = System.currentTimeMillis()
            val metadata = SecretMetadataEntity(
                id = UUID.randomUUID().toString(),
                ownerType = ownerType,
                ownerId = ownerId,
                secretKind = secretKind,
                vaultKeyId = vaultKeyId,
                keystoreAlias = cipher.keystoreAlias,
                keyVersion = 1,
                createdAtMs = now,
                updatedAtMs = now,
            )
            secretMetadataDao?.upsert(metadata)
            metadata
        }
    }

    /**
     * Read and authenticate a stored secret by its opaque [SecretMetadataEntity].
     */
    fun getSecret(metadata: SecretMetadataEntity): Result<ByteArray> {
        val file = blobFile(metadata.vaultKeyId)
        if (!file.exists()) {
            return Result.failure(IllegalStateException("Vault blob missing for ${metadata.vaultKeyId}"))
        }
        val aad = buildAad(metadata.ownerType, metadata.ownerId, metadata.secretKind, metadata.vaultKeyId)
        return runCatching { file.readBytes() }
            .fold(
                onSuccess = { bytes -> cipher.decrypt(bytes, aad) },
                onFailure = { Result.failure(it) },
            )
    }

    /**
     * Delete encrypted bytes and its Room metadata reference.
     */
    suspend fun deleteSecret(vaultKeyId: String): Result<Unit> = runCatching {
        val file = blobFile(vaultKeyId)
        if (file.exists()) {
            // Overwrite with zeros before unlinking for defense-in-depth.
            runCatching { file.writeBytes(ByteArray(file.length().toInt().coerceAtMost(65536))) }
            file.delete()
        }
        secretMetadataDao?.deleteByVaultKeyId(vaultKeyId)
    }

    fun encryptedBlobCount(): Int =
        vaultDir.listFiles { file -> file.isFile && file.name.endsWith(".enc") }?.size ?: 0
}
