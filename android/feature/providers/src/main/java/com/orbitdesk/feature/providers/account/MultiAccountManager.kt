package com.orbitdesk.feature.providers.account

import com.orbitdesk.core.database.dao.AccountDao
import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.feature.providers.adapter.ProviderEndpointValidator
import com.orbitdesk.feature.providers.model.AccountHealthReport
import com.orbitdesk.feature.providers.model.AccountLifecycleState
import com.orbitdesk.feature.providers.model.AccountUsageQuota
import com.orbitdesk.feature.providers.model.AiAccount
import com.orbitdesk.feature.providers.model.AiModelInfo
import com.orbitdesk.feature.providers.model.AiProviderError
import com.orbitdesk.feature.providers.model.NonSecretAccountConfigExport
import com.orbitdesk.feature.providers.model.NonSecretAccountEntry
import com.orbitdesk.feature.providers.model.ProviderCapabilities
import com.orbitdesk.feature.providers.model.ProviderCapabilityState
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import com.orbitdesk.feature.providers.vault.AccountCredentialStore
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class CreateAccountRequest(
    val providerKey: String,
    val alias: String,
    val description: String = "",
    val category: String = "Work",
    val avatarToken: String = "cobalt",
    val colorHex: String = "#3B82F6",
    val labels: List<String> = emptyList(),
    val selectedModel: String? = null,
    val customEndpointUrl: String? = null,
    val priority: Int = 100,
    val setAsPreferred: Boolean = false,
    val apiKey: String? = null,
    val authExpiresAtMs: Long? = null,
)

/**
 * Multi-Account Management Engine supporting unlimited isolated accounts per provider.
 *
 * Security invariants:
 * - Zero plaintext API keys, tokens, cookies, or passwords ever enter Room, logs, or exports.
 * - Every account owns an independent Keystore vault credential reference, configuration, and lifecycle.
 * - Account removal wipes Keystore credentials AND coordinates M4 WebView profile removal before
 *   deleting the `accounts` row.
 */
class MultiAccountManager(
    private val accountDao: AccountDao,
    private val registry: ProviderRegistry,
    private val credentialStore: AccountCredentialStore,
    private val auditEventDao: AuditEventDao? = null,
    private val rustBridge: RustBridgeClient? = null,
    private val webCapabilityProvider: suspend () -> WebSessionCapability? = { null },
    private val removeWebSessionProfile: suspend (accountId: String) -> Result<Unit> = { Result.success(Unit) },
    private val allowLoopbackEndpointForTest: Boolean = false,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val exportJson = Json { prettyPrint = true; encodeDefaults = true }

    fun observeAccounts(): Flow<List<AiAccount>> =
        accountDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    suspend fun listAccounts(): List<AiAccount> = accountDao.findAll().map { it.toDomain() }

    suspend fun getAccount(accountId: String): AiAccount? = accountDao.findById(accountId)?.toDomain()

    /**
     * Startup recovery after process death or interrupted authentication/deletion/execution.
     */
    suspend fun reconcileAfterProcessRestart() = mutex.withLock {
        val now = clockMs()
        val accounts = accountDao.findAll()
        for (row in accounts) {
            val state = parseLifecycleState(row.accountState)
            when {
                state == AccountLifecycleState.REMOVING -> {
                    performRemovalLocked(row)
                }
                state == AccountLifecycleState.AUTHENTICATING -> {
                    accountDao.updateLifecycleState(
                        id = row.id,
                        state = AccountLifecycleState.DISCONNECTED.name,
                        lastErrorCode = "ERR_AUTH_INTERRUPTED",
                        updatedAtMs = now,
                    )
                }
                state == AccountLifecycleState.BUSY -> {
                    accountDao.updateLifecycleState(
                        id = row.id,
                        state = AccountLifecycleState.CONNECTED.name,
                        lastErrorCode = null,
                        updatedAtMs = now,
                    )
                }
                state == AccountLifecycleState.CONNECTED &&
                    (row.authExpiresAtMs?.let { it <= now } == true) -> {
                    accountDao.updateLifecycleState(
                        id = row.id,
                        state = AccountLifecycleState.AUTH_EXPIRED.name,
                        lastErrorCode = "ERR_AUTH_EXPIRED",
                        updatedAtMs = now,
                    )
                }
            }
        }
    }

    suspend fun addAccount(request: CreateAccountRequest): Result<AiAccount> = mutex.withLock {
        val cleanAlias = request.alias.trim()
        if (cleanAlias.isEmpty()) {
            return@withLock Result.failure(IllegalArgumentException("Account name/alias cannot be blank"))
        }
        val adapter = registry.findByKey(request.providerKey)
            ?: return@withLock Result.failure(IllegalArgumentException("Unknown provider '${request.providerKey}'"))

        val webCap = webCapabilityProvider()
        registry.syncCatalogToDatabase(webCap)

        val normalizedEndpoint = request.customEndpointUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            ProviderEndpointValidator.validate(raw, allowLoopbackEndpointForTest)
                .getOrElse { return@withLock Result.failure(it) }
        }

        val caps = adapter.discoverCapabilities(webCap, normalizedEndpoint)
        val accountId = "acc_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val now = clockMs()

        var secretId: String? = null
        if (!request.apiKey.isNullOrBlank()) {
            secretId = credentialStore.storeApiKey(accountId, request.apiKey)
                .getOrElse { return@withLock Result.failure(it) }
        }

        if (request.setAsPreferred) {
            accountDao.clearPreferredForProvider(adapter.descriptor.id, now)
        }

        val initialState = when {
            caps.capabilityState == ProviderCapabilityState.UNSUPPORTED -> AccountLifecycleState.UNSUPPORTED
            secretId != null -> AccountLifecycleState.DISCONNECTED
            caps.capabilityState == ProviderCapabilityState.WEB_SESSION_SUPPORTED -> AccountLifecycleState.CONNECTED
            else -> AccountLifecycleState.DISCONNECTED
        }

        val existingForProvider = accountDao.findByProviderId(adapter.descriptor.id)
        val entity = AccountEntity(
            id = accountId,
            providerId = adapter.descriptor.id,
            alias = cleanAlias,
            category = request.category.trim().ifEmpty { "Work" },
            avatarToken = request.avatarToken.trim().ifEmpty { "cobalt" },
            accountState = initialState.name,
            isFavorite = request.setAsPreferred,
            sortOrder = existingForProvider.size,
            selectedModel = request.selectedModel?.trim()?.takeIf { it.isNotEmpty() }
                ?: adapter.descriptor.defaultModelId,
            lastValidatedAtMs = null,
            lastOpenedAtMs = null,
            description = request.description.trim(),
            colorHex = normalizeColorHex(request.colorHex),
            labelsCsv = request.labels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
            isEnabled = true,
            isPaused = false,
            isPreferred = request.setAsPreferred,
            priority = request.priority.coerceIn(1, 999),
            authExpiresAtMs = request.authExpiresAtMs,
            credentialSecretId = secretId,
            customEndpointUrl = normalizedEndpoint,
            lastErrorCode = null,
            quotaSummaryJson = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        accountDao.upsert(entity)
        recordAudit("ACCOUNT_CREATED", "info", "Added account '${cleanAlias}' for provider ${adapter.descriptor.providerKey}")
        Result.success(entity.toDomain())
    }

    /**
     * Authenticates or reconnects an account (`DISCONNECTED -> AUTHENTICATING -> CONNECTED | ERROR | AUTH_EXPIRED | RATE_LIMITED | UNSUPPORTED`).
     */
    suspend fun authenticateAccount(
        accountId: String,
        newApiKey: String? = null,
        authExpiresAtMs: Long? = null,
    ): Result<AccountHealthReport> = mutex.withLock {
        val existing = accountDao.findById(accountId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val adapter = registry.findById(existing.providerId)
            ?: return@withLock Result.failure(IllegalStateException("ERR_PROVIDER_NOT_REGISTERED"))

        val now = clockMs()
        var secretId = existing.credentialSecretId
        if (!newApiKey.isNullOrBlank()) {
            val previousSecretId = secretId
            secretId = credentialStore.storeApiKey(accountId, newApiKey)
                .getOrElse { return@withLock Result.failure(it) }
            if (previousSecretId != null && previousSecretId != secretId) {
                credentialStore.deleteCredential(previousSecretId)
            }
        }

        val updatedPre = existing.copy(
            credentialSecretId = secretId,
            authExpiresAtMs = authExpiresAtMs ?: existing.authExpiresAtMs,
            accountState = AccountLifecycleState.AUTHENTICATING.name,
            lastErrorCode = null,
            updatedAtMs = now,
        )
        accountDao.upsert(updatedPre)

        val webCap = webCapabilityProvider()
        val caps = adapter.discoverCapabilities(webCap, updatedPre.customEndpointUrl)
        val decryptedKey = secretId?.let { credentialStore.readApiKey(it).getOrNull() }

        val startMs = clockMs()
        val validation = adapter.validateAuthentication(updatedPre.toDomain(), decryptedKey, webCap)
        val latencyMs = (clockMs() - startMs).coerceAtLeast(0L)
        val finishedAt = clockMs()

        return@withLock validation.fold(
            onSuccess = { msg ->
                val finalState = if (updatedPre.isPaused) {
                    AccountLifecycleState.PAUSED
                } else {
                    AccountLifecycleState.CONNECTED
                }
                accountDao.upsert(
                    updatedPre.copy(
                        accountState = finalState.name,
                        lastValidatedAtMs = finishedAt,
                        lastErrorCode = null,
                        updatedAtMs = finishedAt,
                    ),
                )
                recordAudit("ACCOUNT_AUTHENTICATED", "info", "Verified ${adapter.descriptor.providerKey} account in ${latencyMs}ms")
                Result.success(
                    AccountHealthReport(
                        accountId = accountId,
                        providerKey = adapter.descriptor.providerKey,
                        healthy = true,
                        capabilityState = caps.capabilityState,
                        lifecycleState = finalState,
                        latencyMs = latencyMs,
                        summary = msg,
                        checkedAtMs = finishedAt,
                    ),
                )
            },
            onFailure = { err ->
                val providerErr = err as? AiProviderError
                val nextState = when (providerErr) {
                    is AiProviderError.AuthExpired -> AccountLifecycleState.AUTH_EXPIRED
                    is AiProviderError.RateLimited -> AccountLifecycleState.RATE_LIMITED
                    is AiProviderError.UnsupportedCapability -> AccountLifecycleState.UNSUPPORTED
                    is AiProviderError.AuthenticationRequired -> AccountLifecycleState.DISCONNECTED
                    else -> AccountLifecycleState.ERROR
                }
                val errCode = providerErr?.code ?: "ERR_AUTH_FAILED"
                accountDao.upsert(
                    updatedPre.copy(
                        accountState = nextState.name,
                        lastErrorCode = errCode,
                        updatedAtMs = finishedAt,
                    ),
                )
                recordAudit("ACCOUNT_AUTH_FAILED", "error", "Auth failed for ${adapter.descriptor.providerKey}: $errCode")
                Result.success(
                    AccountHealthReport(
                        accountId = accountId,
                        providerKey = adapter.descriptor.providerKey,
                        healthy = false,
                        capabilityState = caps.capabilityState,
                        lifecycleState = nextState,
                        latencyMs = latencyMs,
                        summary = err.message ?: errCode,
                        errorCode = errCode,
                        checkedAtMs = finishedAt,
                    ),
                )
            },
        )
    }

    suspend fun reconnectAccount(accountId: String): Result<AccountHealthReport> =
        authenticateAccount(accountId = accountId, newApiKey = null)

    suspend fun checkAccountHealth(accountId: String): Result<AccountHealthReport> =
        authenticateAccount(accountId = accountId, newApiKey = null)

    suspend fun discoverAccountModels(accountId: String): Result<List<AiModelInfo>> {
        val row = accountDao.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val adapter = registry.findById(row.providerId)
            ?: return Result.failure(IllegalStateException("ERR_PROVIDER_NOT_REGISTERED"))
        val key = row.credentialSecretId?.let { credentialStore.readApiKey(it).getOrNull() }
        return adapter.discoverModels(row.toDomain(), key)
    }

    suspend fun inspectCapabilities(accountId: String): Result<ProviderCapabilities> {
        val row = accountDao.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val adapter = registry.findById(row.providerId)
            ?: return Result.failure(IllegalStateException("ERR_PROVIDER_NOT_REGISTERED"))
        return Result.success(adapter.discoverCapabilities(webCapabilityProvider(), row.customEndpointUrl))
    }

    suspend fun getUsageQuota(accountId: String): Result<AccountUsageQuota> {
        val row = accountDao.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val adapter = registry.findById(row.providerId)
            ?: return Result.failure(IllegalStateException("ERR_PROVIDER_NOT_REGISTERED"))
        val key = row.credentialSecretId?.let { credentialStore.readApiKey(it).getOrNull() }
        return Result.success(adapter.fetchUsageQuota(row.toDomain(), key))
    }

    suspend fun renameAccount(accountId: String, newAlias: String): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            val clean = newAlias.trim()
            require(clean.isNotEmpty()) { "Alias cannot be blank" }
            row.copy(alias = clean, updatedAtMs = now)
        }

    suspend fun updateAppearance(accountId: String, avatarToken: String, colorHex: String): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            row.copy(
                avatarToken = avatarToken.trim().ifEmpty { row.avatarToken },
                colorHex = normalizeColorHex(colorHex),
                updatedAtMs = now,
            )
        }

    suspend fun updateMetadata(accountId: String, description: String, labels: List<String>): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            row.copy(
                description = description.trim(),
                labelsCsv = labels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
                updatedAtMs = now,
            )
        }

    suspend fun setEnabled(accountId: String, enabled: Boolean): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            val nextState = if (!enabled) {
                AccountLifecycleState.PAUSED.name
            } else if (row.accountState == AccountLifecycleState.PAUSED.name && !row.isPaused) {
                AccountLifecycleState.CONNECTED.name
            } else {
                row.accountState
            }
            row.copy(isEnabled = enabled, accountState = nextState, updatedAtMs = now)
        }

    suspend fun pauseAccount(accountId: String): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            row.copy(isPaused = true, accountState = AccountLifecycleState.PAUSED.name, updatedAtMs = now)
        }

    suspend fun resumeAccount(accountId: String): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            val restoredState = if (row.lastValidatedAtMs != null) {
                AccountLifecycleState.CONNECTED.name
            } else {
                AccountLifecycleState.DISCONNECTED.name
            }
            row.copy(isPaused = false, accountState = restoredState, updatedAtMs = now)
        }

    suspend fun setPreferredAccount(accountId: String): Result<AiAccount> = mutex.withLock {
        val row = accountDao.findById(accountId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val now = clockMs()
        accountDao.clearPreferredForProvider(row.providerId, now)
        val updated = row.copy(isPreferred = true, isFavorite = true, updatedAtMs = now)
        accountDao.upsert(updated)
        Result.success(updated.toDomain())
    }

    suspend fun setPriority(accountId: String, priority: Int): Result<AiAccount> =
        updateAccountLocked(accountId) { row, now ->
            row.copy(priority = priority.coerceIn(1, 999), updatedAtMs = now)
        }

    suspend fun updateAccountSettings(
        accountId: String,
        selectedModel: String?,
        customEndpointUrl: String?,
        authExpiresAtMs: Long? = null,
    ): Result<AiAccount> = mutex.withLock {
        val row = accountDao.findById(accountId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val normalizedEndpoint = customEndpointUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            ProviderEndpointValidator.validate(raw, allowLoopbackEndpointForTest)
                .getOrElse { return@withLock Result.failure(it) }
        }
        val updated = row.copy(
            selectedModel = selectedModel?.trim()?.takeIf { it.isNotEmpty() },
            customEndpointUrl = normalizedEndpoint,
            authExpiresAtMs = authExpiresAtMs ?: row.authExpiresAtMs,
            updatedAtMs = clockMs(),
        )
        accountDao.upsert(updated)
        Result.success(updated.toDomain())
    }

    /**
     * Marks an account BUSY / CONNECTED / RATE_LIMITED / AUTH_EXPIRED / ERROR during execution.
     */
    suspend fun transitionExecutionState(
        accountId: String,
        targetState: AccountLifecycleState,
        errorCode: String? = null,
    ) = mutex.withLock {
        val row = accountDao.findById(accountId) ?: return@withLock
        if (parseLifecycleState(row.accountState) == AccountLifecycleState.REMOVING) return@withLock
        accountDao.updateLifecycleState(
            id = accountId,
            state = targetState.name,
            lastErrorCode = errorCode,
            updatedAtMs = clockMs(),
        )
    }

    /**
     * Reads decrypted API key in-memory for authorized adapter dispatch only.
     */
    suspend fun resolveDecryptedApiKey(accountId: String): String? {
        val row = accountDao.findById(accountId) ?: return null
        val secretId = row.credentialSecretId ?: return null
        return credentialStore.readApiKey(secretId).getOrNull()
    }

    /**
     * Controlled account removal (`-> REMOVING -> wipe Keystore secret + wipe/delete M4 WebView profile -> delete Room row`).
     */
    suspend fun removeAccount(accountId: String): Result<Unit> = mutex.withLock {
        val row = accountDao.findById(accountId) ?: return@withLock Result.success(Unit)
        performRemovalLocked(row)
    }

    private suspend fun performRemovalLocked(row: AccountEntity): Result<Unit> {
        accountDao.updateLifecycleState(
            id = row.id,
            state = AccountLifecycleState.REMOVING.name,
            lastErrorCode = null,
            updatedAtMs = clockMs(),
        )
        row.credentialSecretId?.let { secretId ->
            credentialStore.deleteCredential(secretId)
        }
        // Coordinate M4 isolated WebView profile cleanup before deleting `accounts` row.
        removeWebSessionProfile(row.id)
        accountDao.deleteById(row.id)
        recordAudit("ACCOUNT_REMOVED", "info", "Removed account and wiped Keystore credentials")
        return Result.success(Unit)
    }

    /**
     * Exports non-secret account configuration JSON (strictly excludes credentials, keys, tokens, vault IDs).
     */
    suspend fun exportNonSecretConfigurationJson(): String {
        val accounts = accountDao.findAll()
        val payload = NonSecretAccountConfigExport(
            exportedAtMs = clockMs(),
            accounts = accounts.map { row ->
                val providerKey = registry.findById(row.providerId)?.descriptor?.providerKey ?: row.providerId
                NonSecretAccountEntry(
                    id = row.id,
                    providerKey = providerKey,
                    alias = row.alias,
                    description = row.description,
                    category = row.category,
                    avatarToken = row.avatarToken,
                    colorHex = row.colorHex,
                    labels = parseLabels(row.labelsCsv),
                    isEnabled = row.isEnabled,
                    isPaused = row.isPaused,
                    isPreferred = row.isPreferred,
                    priority = row.priority,
                    selectedModel = row.selectedModel,
                    customEndpointUrl = row.customEndpointUrl,
                )
            },
        )
        return exportJson.encodeToString(payload)
    }

    private suspend fun updateAccountLocked(
        accountId: String,
        transform: (AccountEntity, Long) -> AccountEntity,
    ): Result<AiAccount> = mutex.withLock {
        val row = accountDao.findById(accountId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        val updated = runCatching { transform(row, clockMs()) }
            .getOrElse { return@withLock Result.failure(it) }
        accountDao.upsert(updated)
        Result.success(updated.toDomain())
    }

    private suspend fun recordAudit(eventType: String, severity: String, rawSummary: String) {
        val scrubbed = rustBridge?.redactDiagnosticText(rawSummary) ?: rawSummary
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = severity,
                redactedSummary = scrubbed,
                actorScope = "feature.providers",
                createdAtMs = clockMs(),
            ),
        )
    }

    private fun AccountEntity.toDomain(): AiAccount {
        val providerKey = registry.findById(providerId)?.descriptor?.providerKey ?: providerId
        return AiAccount(
            id = id,
            providerId = providerId,
            providerKey = providerKey,
            alias = alias,
            description = description,
            category = category,
            avatarToken = avatarToken,
            colorHex = colorHex,
            labels = parseLabels(labelsCsv),
            lifecycleState = parseLifecycleState(accountState),
            isEnabled = isEnabled,
            isPaused = isPaused,
            isPreferred = isPreferred,
            priority = priority,
            selectedModel = selectedModel,
            customEndpointUrl = customEndpointUrl,
            credentialSecretId = credentialSecretId,
            hasStoredCredential = !credentialSecretId.isNullOrBlank(),
            authExpiresAtMs = authExpiresAtMs,
            lastValidatedAtMs = lastValidatedAtMs,
            lastErrorCode = lastErrorCode,
            quota = null,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
        )
    }

    private fun parseLifecycleState(raw: String): AccountLifecycleState =
        runCatching { AccountLifecycleState.valueOf(raw.uppercase()) }
            .getOrDefault(AccountLifecycleState.DISCONNECTED)

    private fun parseLabels(csv: String): List<String> =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    private fun normalizeColorHex(raw: String): String {
        val trimmed = raw.trim()
        return if (Regex("^#[0-9A-Fa-f]{6}$").matches(trimmed)) trimmed.uppercase() else "#3B82F6"
    }
}
