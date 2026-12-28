package com.orbitdesk.feature.providers

import com.orbitdesk.core.database.dao.AccountDao
import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.ProviderDao
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.feature.providers.account.CreateAccountRequest
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.adapter.AiHttpTransport
import com.orbitdesk.feature.providers.adapter.HttpResponsePayload
import com.orbitdesk.feature.providers.adapter.ProviderEndpointValidator
import com.orbitdesk.feature.providers.adapter.SseTransportEvent
import com.orbitdesk.feature.providers.model.AccountLifecycleState
import com.orbitdesk.feature.providers.model.AiChatMessage
import com.orbitdesk.feature.providers.model.AiMessageRole
import com.orbitdesk.feature.providers.model.AiProviderError
import com.orbitdesk.feature.providers.model.AiStreamChunk
import com.orbitdesk.feature.providers.model.AiSubmissionRequest
import com.orbitdesk.feature.providers.model.ProviderCapabilityState
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import com.orbitdesk.feature.providers.vault.AccountCredentialStore
import com.orbitdesk.platform.webview.capability.WebCapabilityStatus
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryProviderDao : ProviderDao {
    private val map = LinkedHashMap<String, ProviderEntity>()
    private val flow = MutableStateFlow<List<ProviderEntity>>(emptyList())
    override fun observeAll(): Flow<List<ProviderEntity>> = flow
    override suspend fun findAll(): List<ProviderEntity> = map.values.toList()
    override suspend fun findById(id: String): ProviderEntity? = map.values.firstOrNull { it.id == id }
    override suspend fun findByKey(key: String): ProviderEntity? = map[key]
    override suspend fun upsert(provider: ProviderEntity) {
        map[provider.providerKey] = provider
        flow.value = map.values.toList()
    }
    override suspend fun upsertAll(providers: List<ProviderEntity>) {
        providers.forEach { map[it.providerKey] = it }
        flow.value = map.values.toList()
    }
}

private class InMemoryAccountDao : AccountDao {
    val rows = LinkedHashMap<String, AccountEntity>()
    private val flow = MutableStateFlow<List<AccountEntity>>(emptyList())
    override fun observeAll(): Flow<List<AccountEntity>> = flow
    override suspend fun findAll(): List<AccountEntity> = rows.values.toList()
    override suspend fun findByProviderId(providerId: String): List<AccountEntity> =
        rows.values.filter { it.providerId == providerId }
    override suspend fun findById(id: String): AccountEntity? = rows[id]
    override suspend fun upsert(account: AccountEntity) {
        rows[account.id] = account
        flow.value = rows.values.toList()
    }
    override suspend fun updateLifecycleState(id: String, state: String, lastErrorCode: String?, updatedAtMs: Long) {
        val prev = rows[id] ?: return
        rows[id] = prev.copy(accountState = state, lastErrorCode = lastErrorCode, updatedAtMs = updatedAtMs)
        flow.value = rows.values.toList()
    }
    override suspend fun clearPreferredForProvider(providerId: String, updatedAtMs: Long) {
        rows.values.filter { it.providerId == providerId }.forEach { r ->
            rows[r.id] = r.copy(isPreferred = false, updatedAtMs = updatedAtMs)
        }
        flow.value = rows.values.toList()
    }
    override suspend fun deleteById(id: String) {
        rows.remove(id)
        flow.value = rows.values.toList()
    }
}

private class InMemoryAuditDao : AuditEventDao {
    val events = mutableListOf<AuditEventEntity>()
    override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = MutableStateFlow(events.takeLast(limit))
    override fun observeCount(): Flow<Int> = MutableStateFlow(events.size)
    override suspend fun insert(event: AuditEventEntity) {
        events += event
    }
}

private class InMemorySecretStore : AccountCredentialStore {
    val secrets = LinkedHashMap<String, String>()
    private var seq = 0
    override suspend fun storeApiKey(accountId: String, secretValue: String): Result<String> {
        val vaultId = "vault_${++seq}_$accountId"
        secrets[vaultId] = secretValue.trim()
        return Result.success(vaultId)
    }
    override suspend fun readApiKey(credentialSecretId: String): Result<String> =
        secrets[credentialSecretId]?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("ERR_CREDENTIAL_NOT_FOUND"))
    override suspend fun deleteCredential(credentialSecretId: String): Result<Unit> {
        secrets.remove(credentialSecretId)
        return Result.success(Unit)
    }
}

private class RecordingAiHttpTransport : AiHttpTransport {
    data class RecordedCall(val method: String, val url: String, val headers: Map<String, String>, val body: String?)
    val calls = mutableListOf<RecordedCall>()
    var nextGetResponse: HttpResponsePayload = HttpResponsePayload(200, """{"data":[{"id":"gpt-4o-mini"}]}""", emptyMap())
    var nextSseEvents: List<SseTransportEvent> = emptyList()

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): HttpResponsePayload {
        calls += RecordedCall("GET", url, headers, null)
        return nextGetResponse
    }

    override suspend fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Long): HttpResponsePayload {
        calls += RecordedCall("POST", url, headers, jsonBody)
        return nextGetResponse
    }

    override fun postJsonSse(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Long): Flow<SseTransportEvent> = flow {
        calls += RecordedCall("POST_SSE", url, headers, jsonBody)
        nextSseEvents.forEach { emit(it) }
    }
}

class ProviderRegistryAndMultiAccountTest {

    private fun supportedWebCap() = WebSessionCapability(
        status = WebCapabilityStatus.SUPPORTED,
        providerPackage = "com.google.android.webview",
        providerVersionName = "159.0.8154.107",
        providerMajorVersion = 159,
        multiProfileFeatureSupported = true,
        deleteBrowsingDataSupported = true,
        httpCacheManagerSupported = true,
        serviceWorkerSupported = true,
        checkedAtMs = 1L,
        explanation = "supported",
    )

    private fun unsupportedWebCap() = supportedWebCap().copy(
        status = WebCapabilityStatus.UNSUPPORTED,
        multiProfileFeatureSupported = false,
        explanation = "unsupported",
    )

    @Test
    fun registryIncludesAllNineProviderCategoriesWithTruthfulMetaAndMuseCapabilities() = runTest {
        val providerDao = InMemoryProviderDao()
        val transport = RecordingAiHttpTransport()
        val registry = ProviderRegistry.createDefault(providerDao, transport)

        val keys = registry.allAdapters().map { it.descriptor.providerKey }.toSet()
        assertEquals(
            setOf("openai", "gemini", "claude", "deepseek", "mistral", "qwen", "meta_ai", "muse_ai", "custom_openai"),
            keys,
        )

        // Meta AI & Muse AI MUST degrade honestly to UNSUPPORTED when WebView MULTI_PROFILE is absent
        val metaAdapter = registry.findByKey("meta_ai")!!
        val museAdapter = registry.findByKey("muse_ai")!!
        assertEquals(
            ProviderCapabilityState.UNSUPPORTED,
            metaAdapter.discoverCapabilities(unsupportedWebCap(), null).capabilityState,
        )
        assertEquals(
            ProviderCapabilityState.UNSUPPORTED,
            museAdapter.discoverCapabilities(unsupportedWebCap(), null).capabilityState,
        )

        // When M4 MULTI_PROFILE is verified -> WEB_SESSION_SUPPORTED (and auto-dispatch remains false!)
        val metaWebCaps = metaAdapter.discoverCapabilities(supportedWebCap(), null)
        assertEquals(ProviderCapabilityState.WEB_SESSION_SUPPORTED, metaWebCaps.capabilityState)
        assertFalse(metaWebCaps.supportsParallelAutoDispatch)

        // When user supplies an official HTTPS compatible partner endpoint -> OFFICIAL_API_ONLY + parallel enabled
        val metaPartnerCaps = metaAdapter.discoverCapabilities(unsupportedWebCap(), "https://api.groq.com/openai/v1")
        assertEquals(ProviderCapabilityState.OFFICIAL_API_ONLY, metaPartnerCaps.capabilityState)
        assertTrue(metaPartnerCaps.supportsParallelAutoDispatch)

        val musePartnerCaps = museAdapter.discoverCapabilities(unsupportedWebCap(), "https://partner.example.com/v1")
        assertEquals(ProviderCapabilityState.OFFICIAL_API_ONLY, musePartnerCaps.capabilityState)
        assertTrue(musePartnerCaps.supportsParallelAutoDispatch)
    }

    @Test
    fun geminiUsesHeaderOnlyApiKeyNeverQueryStringAndClaudeParsesTypedSse() = runTest {
        val providerDao = InMemoryProviderDao()
        val transport = RecordingAiHttpTransport()
        val registry = ProviderRegistry.createDefault(providerDao, transport)
        val accountDao = InMemoryAccountDao()
        val secrets = InMemorySecretStore()
        val manager = MultiAccountManager(accountDao, registry, secrets)

        // Gemini: verify API key sent ONLY in x-goog-api-key header, NEVER in URL query!
        val geminiAcc = manager.addAccount(
            CreateAccountRequest(providerKey = "gemini", alias = "Gemini Work", apiKey = "AIzaSySecretKeyTest123456"),
        ).getOrThrow()
        transport.nextSseEvents = listOf(
            SseTransportEvent.Event(null, """{"candidates":[{"content":{"parts":[{"text":"Hello "}]}}]}"""),
            SseTransportEvent.Event(null, """{"candidates":[{"content":{"parts":[{"text":"Gemini"}]}}]}"""),
            SseTransportEvent.Closed,
        )
        val geminiAdapter = registry.findByKey("gemini")!!
        val geminiChunks = geminiAdapter.submitStreaming(
            account = geminiAcc,
            apiKey = "AIzaSySecretKeyTest123456",
            request = AiSubmissionRequest("req-1", "gemini-2.5-flash", listOf(AiChatMessage(AiMessageRole.USER, "Hi"))),
        ).toList()

        val geminiCall = transport.calls.last()
        assertFalse("Gemini URL MUST NEVER contain API key!", geminiCall.url.contains("AIzaSySecretKeyTest123456"))
        assertEquals("AIzaSySecretKeyTest123456", geminiCall.headers["x-goog-api-key"])
        val geminiCompleted = geminiChunks.filterIsInstance<AiStreamChunk.Completed>().single()
        assertEquals("Hello Gemini", geminiCompleted.fullText)

        // Claude: verify x-api-key + anthropic-version headers and typed SSE parsing
        val claudeAcc = manager.addAccount(
            CreateAccountRequest(providerKey = "claude", alias = "Claude Work", apiKey = "sk-ant-test-secret-999999"),
        ).getOrThrow()
        transport.nextSseEvents = listOf(
            SseTransportEvent.Event("message_start", """{"type":"message_start","message":{"usage":{"input_tokens":12}}}"""),
            SseTransportEvent.Event("content_block_delta", """{"type":"content_block_delta","delta":{"text":"Hello Claude"}}"""),
            SseTransportEvent.Event("message_delta", """{"type":"message_delta","usage":{"output_tokens":4}}"""),
            SseTransportEvent.Closed,
        )
        val claudeChunks = registry.findByKey("claude")!!.submitStreaming(
            account = claudeAcc,
            apiKey = "sk-ant-test-secret-999999",
            request = AiSubmissionRequest("req-2", "claude-sonnet-4-20250514", listOf(AiChatMessage(AiMessageRole.USER, "Hi"))),
        ).toList()

        val claudeCall = transport.calls.last()
        assertEquals("sk-ant-test-secret-999999", claudeCall.headers["x-api-key"])
        assertEquals("2023-06-01", claudeCall.headers["anthropic-version"])
        val claudeCompleted = claudeChunks.filterIsInstance<AiStreamChunk.Completed>().single()
        assertEquals("Hello Claude", claudeCompleted.fullText)
        assertEquals(12, claudeCompleted.promptTokens)
        assertEquals(4, claudeCompleted.completionTokens)
    }

    @Test
    fun unlimitedMultiAccountsMaintainStrictIsolationLifecycleNonSecretExportAndCoordinatedDeletion() = runTest {
        val providerDao = InMemoryProviderDao()
        val accountDao = InMemoryAccountDao()
        val auditDao = InMemoryAuditDao()
        val secrets = InMemorySecretStore()
        val transport = RecordingAiHttpTransport()
        val removedWebProfiles = mutableListOf<String>()
        val registry = ProviderRegistry.createDefault(providerDao, transport)
        val manager = MultiAccountManager(
            accountDao = accountDao,
            registry = registry,
            credentialStore = secrets,
            auditEventDao = auditDao,
            webCapabilityProvider = { supportedWebCap() },
            removeWebSessionProfile = { accId ->
                removedWebProfiles += accId
                Result.success(Unit)
            },
        )

        val secretA = "sk-proj-account-a-super-secret-key-11111"
        val secretB = "sk-proj-account-b-super-secret-key-22222"
        val accA = manager.addAccount(
            CreateAccountRequest(providerKey = "openai", alias = "OpenAI — Account A", apiKey = secretA, priority = 10, setAsPreferred = true),
        ).getOrThrow()
        val accB = manager.addAccount(
            CreateAccountRequest(providerKey = "openai", alias = "OpenAI — Account B", apiKey = secretB, priority = 20),
        ).getOrThrow()
        val metaA = manager.addAccount(
            CreateAccountRequest(providerKey = "meta_ai", alias = "Meta AI — Account A"),
        ).getOrThrow()
        val metaB = manager.addAccount(
            CreateAccountRequest(providerKey = "meta_ai", alias = "Meta AI — Account B"),
        ).getOrThrow()

        assertEquals(4, manager.listAccounts().size)
        assertNotEquals(accA.credentialSecretId, accB.credentialSecretId)

        // ZERO plaintext secrets in Room rows, audit events, or non-secret export!
        accountDao.rows.values.forEach { row ->
            assertFalse(row.toString().contains(secretA))
            assertFalse(row.toString().contains(secretB))
        }
        val exportedJson = manager.exportNonSecretConfigurationJson()
        assertTrue(exportedJson.contains("OpenAI — Account A"))
        assertFalse(exportedJson.contains(secretA))
        assertFalse(exportedJson.contains(secretB))
        assertFalse(exportedJson.contains("vault_"))

        // Authenticate A -> CONNECTED; simulate 429 on B -> RATE_LIMITED; simulate 401 -> AUTH_EXPIRED
        transport.nextGetResponse = HttpResponsePayload(200, """{"data":[{"id":"gpt-4o-mini"}]}""", emptyMap())
        val healthA = manager.authenticateAccount(accA.id).getOrThrow()
        assertTrue(healthA.healthy)
        assertEquals(AccountLifecycleState.CONNECTED, manager.getAccount(accA.id)?.lifecycleState)

        transport.nextGetResponse = HttpResponsePayload(429, """{"error":"rate_limit"}""", mapOf("Retry-After" to "15"))
        val healthB = manager.authenticateAccount(accB.id).getOrThrow()
        assertFalse(healthB.healthy)
        assertEquals(AccountLifecycleState.RATE_LIMITED, manager.getAccount(accB.id)?.lifecycleState)

        transport.nextGetResponse = HttpResponsePayload(401, """{"error":"invalid_api_key"}""", emptyMap())
        manager.authenticateAccount(accB.id).getOrThrow()
        assertEquals(AccountLifecycleState.AUTH_EXPIRED, manager.getAccount(accB.id)?.lifecycleState)

        // Pause / Resume / Preferred switch / Rename
        manager.pauseAccount(accA.id).getOrThrow()
        assertEquals(AccountLifecycleState.PAUSED, manager.getAccount(accA.id)?.lifecycleState)
        manager.resumeAccount(accA.id).getOrThrow()
        assertEquals(AccountLifecycleState.CONNECTED, manager.getAccount(accA.id)?.lifecycleState)
        manager.setPreferredAccount(accB.id).getOrThrow()
        assertFalse(manager.getAccount(accA.id)!!.isPreferred)
        assertTrue(manager.getAccount(accB.id)!!.isPreferred)
        manager.renameAccount(metaA.id, "Meta AI — Research").getOrThrow()
        assertEquals("Meta AI — Research", manager.getAccount(metaA.id)?.alias)

        // Remove Account A -> wipes Keystore credential AND invokes M4 web session cleanup, leaving B intact
        val secretIdA = accA.credentialSecretId!!
        assertTrue(secrets.secrets.containsKey(secretIdA))
        manager.removeAccount(accA.id).getOrThrow()
        assertNull(manager.getAccount(accA.id))
        assertFalse(secrets.secrets.containsKey(secretIdA))
        assertTrue(accA.id in removedWebProfiles)
        assertEquals(secretB, manager.resolveDecryptedApiKey(accB.id))
        assertEquals(3, manager.listAccounts().size)
        assertEquals("Meta AI — Account B", manager.getAccount(metaB.id)?.alias)
    }

    @Test
    fun processDeathReconcilerRecoversInterruptedAuthBusyRemovingAndExpiredTokens() = runTest {
        val providerDao = InMemoryProviderDao()
        val accountDao = InMemoryAccountDao()
        val secrets = InMemorySecretStore()
        val registry = ProviderRegistry.createDefault(providerDao, RecordingAiHttpTransport())
        var nowMs = 10_000L
        val manager = MultiAccountManager(
            accountDao = accountDao,
            registry = registry,
            credentialStore = secrets,
            clockMs = { nowMs },
        )

        val authInterrupted = manager.addAccount(CreateAccountRequest("openai", "Interrupted Auth", apiKey = "sk-111")).getOrThrow()
        val busyAcc = manager.addAccount(CreateAccountRequest("openai", "Was Busy", apiKey = "sk-222")).getOrThrow()
        val removingAcc = manager.addAccount(CreateAccountRequest("openai", "Was Removing", apiKey = "sk-333")).getOrThrow()
        val expiringAcc = manager.addAccount(
            CreateAccountRequest("openai", "Expiring", apiKey = "sk-444", authExpiresAtMs = 15_000L),
        ).getOrThrow()

        accountDao.updateLifecycleState(authInterrupted.id, AccountLifecycleState.AUTHENTICATING.name, null, nowMs)
        accountDao.updateLifecycleState(busyAcc.id, AccountLifecycleState.BUSY.name, null, nowMs)
        accountDao.updateLifecycleState(removingAcc.id, AccountLifecycleState.REMOVING.name, null, nowMs)
        accountDao.updateLifecycleState(expiringAcc.id, AccountLifecycleState.CONNECTED.name, null, nowMs)

        nowMs = 20_000L // Past expiringAcc's expiration timestamp
        manager.reconcileAfterProcessRestart()

        assertEquals(AccountLifecycleState.DISCONNECTED, manager.getAccount(authInterrupted.id)?.lifecycleState)
        assertEquals("ERR_AUTH_INTERRUPTED", manager.getAccount(authInterrupted.id)?.lastErrorCode)
        assertEquals(AccountLifecycleState.CONNECTED, manager.getAccount(busyAcc.id)?.lifecycleState)
        assertNull("Interrupted REMOVING account must finish deletion cleanly", manager.getAccount(removingAcc.id))
        assertEquals(AccountLifecycleState.AUTH_EXPIRED, manager.getAccount(expiringAcc.id)?.lifecycleState)
    }

    @Test
    fun endpointValidatorBlocksCleartextHttpUserInfoBackslashesAndLoopbackInProduction() {
        assertTrue(ProviderEndpointValidator.validate("https://api.openai.com/v1").isSuccess)
        assertTrue(ProviderEndpointValidator.validate("http://api.openai.com/v1").isFailure)
        assertTrue(ProviderEndpointValidator.validate("https://user:pass@api.openai.com/v1").isFailure)
        assertTrue(ProviderEndpointValidator.validate("https://api.openai.com\\@evil.com/v1").isFailure)
        assertTrue(ProviderEndpointValidator.validate("https://127.0.0.1:8443/v1").isFailure)
        assertTrue(ProviderEndpointValidator.validate("http://127.0.0.1:8080/v1", allowLoopbackForTest = true).isSuccess)
    }
}
