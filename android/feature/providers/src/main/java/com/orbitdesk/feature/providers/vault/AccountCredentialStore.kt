package com.orbitdesk.feature.providers.vault

import com.orbitdesk.core.database.dao.SecretMetadataDao
import com.orbitdesk.core.security.OrbitSecretVault

/**
 * Abstraction over M3 Android Keystore AES-256-GCM vault (`OrbitSecretVault`) so account API keys
 * and tokens are NEVER stored in plaintext Room columns, SharedPreferences, logs, or exports.
 */
interface AccountCredentialStore {
    /**
     * Encrypts and stores [secretValue] for [accountId], returning the opaque `secret_metadata.id`
     * (or vault key ID) safe to reference in `accounts.credential_secret_id`.
     */
    suspend fun storeApiKey(accountId: String, secretValue: String): Result<String>

    /**
     * Decrypts and returns the secret for [credentialSecretId] in memory only.
     */
    suspend fun readApiKey(credentialSecretId: String): Result<String>

    /**
     * Deletes the encrypted vault blob and `secret_metadata` row for [credentialSecretId].
     */
    suspend fun deleteCredential(credentialSecretId: String): Result<Unit>
}

class KeystoreAccountCredentialStore(
    private val secretVault: OrbitSecretVault,
    private val secretMetadataDao: SecretMetadataDao,
) : AccountCredentialStore {

    override suspend fun storeApiKey(accountId: String, secretValue: String): Result<String> {
        val clean = secretValue.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("API key or token cannot be blank"))
        }
        val bytes = clean.toByteArray(Charsets.UTF_8)
        return try {
            val stored = secretVault.putSecret(
                ownerType = OWNER_TYPE_AI_ACCOUNT,
                ownerId = accountId,
                secretKind = SECRET_KIND_API_KEY,
                plaintext = bytes,
            )
            stored.map { meta -> meta.vaultKeyId }
        } finally {
            bytes.fill(0)
        }
    }

    override suspend fun readApiKey(credentialSecretId: String): Result<String> {
        val meta = secretMetadataDao.findByVaultKeyId(credentialSecretId)
            ?: return Result.failure(IllegalStateException("ERR_CREDENTIAL_NOT_FOUND"))
        val decrypted = secretVault.getSecret(meta).getOrElse { return Result.failure(it) }
        return try {
            Result.success(decrypted.toString(Charsets.UTF_8))
        } finally {
            decrypted.fill(0)
        }
    }

    override suspend fun deleteCredential(credentialSecretId: String): Result<Unit> =
        runCatching {
            secretVault.deleteSecret(credentialSecretId)
            Unit
        }

    private companion object {
        const val OWNER_TYPE_AI_ACCOUNT = "ai_account"
        const val SECRET_KIND_API_KEY = "api_key"
    }
}
