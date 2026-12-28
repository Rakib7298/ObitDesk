package com.orbitdesk.app.data

import com.orbitdesk.core.common.CloudBackendConfigProvider
import com.orbitdesk.core.common.CloudBackendConfigValidator
import com.orbitdesk.core.common.CloudBackendRuntimeConfig
import com.orbitdesk.core.database.dao.AppSettingDao
import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.SecretMetadataDao
import com.orbitdesk.core.database.entity.AppSettingEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.security.OrbitSecretVault
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keystore-backed runtime configuration store for Supabase + LiveKit SFU cloud adapters.
 *
 * Security guarantees:
 * - Only non-secret endpoint URLs (`supabase_url`, `livekit_ws_url`) live in Room `app_settings`.
 * - `supabaseAnonKey` and optional `userAccessJwt` are encrypted via Android Keystore AES-256-GCM
 *   inside [OrbitSecretVault] (`ownerType = "cloud_backend"`), never plaintext in Room/DataStore/logs.
 * - Rejects `service_role` JWTs and cleartext `http://`/`ws://` URLs via [CloudBackendConfigValidator].
 */
class CloudBackendConfigRepository(
    private val appSettingDao: AppSettingDao,
    private val secretVault: OrbitSecretVault,
    private val secretMetadataDao: SecretMetadataDao,
    private val auditEventDao: AuditEventDao? = null,
) : CloudBackendConfigProvider {

    private val mutex = Mutex()
    private val _configFlow = MutableStateFlow(CloudBackendRuntimeConfig())
    override val configFlow: StateFlow<CloudBackendRuntimeConfig> = _configFlow.asStateFlow()

    suspend fun loadFromStorage(): CloudBackendRuntimeConfig = mutex.withLock {
        withContext(Dispatchers.IO) {
            val settings = appSettingDao.observeAll().first().associate { it.settingKey to it.settingValue }
            val supabaseUrl = settings[KEY_SUPABASE_URL].orEmpty()
            val liveKitWsUrl = settings[KEY_LIVEKIT_WS_URL].orEmpty()

            val metas = secretMetadataDao.findByOwner(OWNER_TYPE, OWNER_ID)
            val anonMeta = metas.firstOrNull { it.secretKind == KIND_ANON_KEY }
            val jwtMeta = metas.firstOrNull { it.secretKind == KIND_USER_JWT }

            val anonKey = anonMeta?.let { meta ->
                secretVault.getSecret(meta).getOrNull()?.toString(Charsets.UTF_8)
            }.orEmpty()
            val userJwt = jwtMeta?.let { meta ->
                secretVault.getSecret(meta).getOrNull()?.toString(Charsets.UTF_8)
            }.orEmpty()

            val loaded = CloudBackendRuntimeConfig(
                supabaseUrl = supabaseUrl,
                supabaseAnonKey = anonKey,
                userAccessJwt = userJwt,
                liveKitWsUrl = liveKitWsUrl,
            )
            _configFlow.value = loaded
            loaded
        }
    }

    suspend fun saveConfiguration(
        rawSupabaseUrl: String,
        rawAnonKey: String,
        rawUserJwt: String = "",
        rawLiveKitWsUrl: String = "",
    ): Result<CloudBackendRuntimeConfig> = mutex.withLock {
        val validated = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = rawSupabaseUrl,
            rawAnonKey = rawAnonKey,
            rawUserJwt = rawUserJwt,
            rawLiveKitWsUrl = rawLiveKitWsUrl,
        ).getOrElse { err ->
            recordAudit("CLOUD_CONFIG_REJECTED", "warn", "Rejected invalid cloud config (${err.message})")
            return@withLock Result.failure(err)
        }

        withContext(Dispatchers.IO) {
            saveSetting(KEY_SUPABASE_URL, validated.supabaseUrl)
            saveSetting(KEY_LIVEKIT_WS_URL, validated.liveKitWsUrl)

            val existing = secretMetadataDao.findByOwner(OWNER_TYPE, OWNER_ID)
            val existingAnon = existing.firstOrNull { it.secretKind == KIND_ANON_KEY }
            val existingJwt = existing.firstOrNull { it.secretKind == KIND_USER_JWT }

            if (validated.supabaseAnonKey.isNotEmpty()) {
                secretVault.putSecret(
                    ownerType = OWNER_TYPE,
                    ownerId = OWNER_ID,
                    secretKind = KIND_ANON_KEY,
                    plaintext = validated.supabaseAnonKey.toByteArray(Charsets.UTF_8),
                    existingVaultKeyId = existingAnon?.vaultKeyId,
                ).getOrElse { return@withContext Result.failure(it) }
            } else if (existingAnon != null) {
                secretVault.deleteSecret(existingAnon.vaultKeyId)
            }

            if (validated.userAccessJwt.isNotEmpty()) {
                secretVault.putSecret(
                    ownerType = OWNER_TYPE,
                    ownerId = OWNER_ID,
                    secretKind = KIND_USER_JWT,
                    plaintext = validated.userAccessJwt.toByteArray(Charsets.UTF_8),
                    existingVaultKeyId = existingJwt?.vaultKeyId,
                ).getOrElse { return@withContext Result.failure(it) }
            } else if (existingJwt != null) {
                secretVault.deleteSecret(existingJwt.vaultKeyId)
            }

            _configFlow.value = validated
            recordAudit("CLOUD_CONFIG_SAVED", "info", "Saved cloud config (${validated.redactedSummary()})")
            Result.success(validated)
        }
    }

    suspend fun clearConfiguration(): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            saveSetting(KEY_SUPABASE_URL, "")
            saveSetting(KEY_LIVEKIT_WS_URL, "")
            secretMetadataDao.findByOwner(OWNER_TYPE, OWNER_ID).forEach { meta ->
                secretVault.deleteSecret(meta.vaultKeyId)
            }
            _configFlow.value = CloudBackendRuntimeConfig()
            recordAudit("CLOUD_CONFIG_CLEARED", "info", "Cleared cloud backend config; reverted to local-first mode")
            Result.success(Unit)
        }
    }

    private suspend fun saveSetting(key: String, value: String) {
        appSettingDao.upsert(
            AppSettingEntity(
                id = "setting_$key",
                settingKey = key,
                settingValue = value,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun recordAudit(eventType: String, severity: String, summary: String) {
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = severity,
                redactedSummary = summary,
                actorScope = "app.cloud_config",
                createdAtMs = System.currentTimeMillis(),
            ),
        )
    }

    companion object {
        private const val OWNER_TYPE = "cloud_backend"
        private const val OWNER_ID = "primary"
        private const val KIND_ANON_KEY = "supabase_anon_key"
        private const val KIND_USER_JWT = "supabase_user_jwt"
        private const val KEY_SUPABASE_URL = "cloud.supabase_url"
        private const val KEY_LIVEKIT_WS_URL = "cloud.livekit_ws_url"
    }
}
