package com.orbitdesk.feature.execution

import com.orbitdesk.core.database.dao.AccountDao
import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.NoteDao
import com.orbitdesk.core.database.dao.ProviderDao
import com.orbitdesk.core.database.dao.TaskDao
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.NoteEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.core.database.entity.TaskEntity
import com.orbitdesk.core.database.entity.TaskTargetEntity
import com.orbitdesk.feature.execution.engine.ParallelAiExecutionEngine
import com.orbitdesk.feature.execution.files.AiFileAnalysisCoordinator
import com.orbitdesk.feature.execution.model.AccountTaskStatus
import com.orbitdesk.feature.execution.model.AiFileAttachmentInput
import com.orbitdesk.feature.execution.model.AiFileExternalConsent
import com.orbitdesk.feature.execution.model.ExecutionConfig
import com.orbitdesk.feature.execution.model.ExecutionRunStatus
import com.orbitdesk.feature.providers.account.CreateAccountRequest
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.adapter.AiHttpTransport
import com.orbitdesk.feature.providers.adapter.HttpResponsePayload
import com.orbitdesk.feature.providers.adapter.SseTransportEvent
import com.orbitdesk.feature.providers.model.AccountLifecycleState
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import com.orbitdesk.feature.providers.vault.AccountCredentialStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class TestProviderDao : ProviderDao {
    private val map = LinkedHashMap<String, ProviderEntity>()
    override fun observeAll(): Flow<List<ProviderEntity>> = MutableStateFlow(map.values.toList())
    override suspend fun findAll(): List<ProviderEntity> = map.values.toList()
    override suspend fun findById(id: String): ProviderEntity? = map.values.firstOrNull { it.id == id }
    override suspend fun findByKey(key: String): ProviderEntity? = map[key]
    override suspend fun upsert(provider: ProviderEntity) { map[provider.providerKey] = provider }
    override suspend fun upsertAll(providers: List<ProviderEntity>) { providers.forEach { map[it.providerKey] = it } }
}

private class TestAccountDao : AccountDao {
    private val rows = LinkedHashMap<String, AccountEntity>()
    override fun observeAll(): Flow<List<AccountEntity>> = MutableStateFlow(rows.values.toList())
    override suspend fun findAll(): List<AccountEntity> = rows.values.toList()
    override suspend fun findByProviderId(providerId: String): List<AccountEntity> = rows.values.filter { it.providerId == providerId }
    override suspend fun findById(id: String): AccountEntity? = rows[id]
    override suspend fun upsert(account: AccountEntity) { rows[account.id] = account }
    override suspend fun updateLifecycleState(id: String, state: String, lastErrorCode: String?, updatedAtMs: Long) {
        rows[id]?.let { rows[id] = it.copy(accountState = state, lastErrorCode = lastErrorCode, updatedAtMs = updatedAtMs) }
    }
    override suspend fun clearPreferredForProvider(providerId: String, updatedAtMs: Long) {
        rows.values.filter { it.providerId == providerId }.forEach { rows[it.id] = it.copy(isPreferred = false) }
    }
    override suspend fun deleteById(id: String) { rows.remove(id) }
}

private class TestTaskDao : TaskDao {
    val tasks = LinkedHashMap<String, TaskEntity>()
    val targets = mutableListOf<TaskTargetEntity>()
    override fun observeAllTasks(): Flow<List<TaskEntity>> = MutableStateFlow(tasks.values.toList())
    override fun observeTargetsForTask(taskId: String): Flow<List<TaskTargetEntity>> =
        MutableStateFlow(targets.filter { it.taskId == taskId })
    override suspend fun upsertTask(task: TaskEntity) { tasks[task.id] = task }
    override suspend fun upsertTargets(targets: List<TaskTargetEntity>) {
        this.targets.removeAll { existing -> targets.any { it.id == existing.id } }
        this.targets.addAll(targets)
    }
    override suspend fun deleteTask(taskId: String) { tasks.remove(taskId) }
}

private class TestNoteDao : NoteDao {
    val notes = mutableListOf<NoteEntity>()
    override fun observeAll(): Flow<List<NoteEntity>> = MutableStateFlow(notes)
    override suspend fun upsert(note: NoteEntity) { notes += note }
    override suspend fun deleteById(id: String) { notes.removeAll { it.id == id } }
}

private class TestAuditDao : AuditEventDao {
    val events = mutableListOf<AuditEventEntity>()
    override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = MutableStateFlow(events)
    override fun observeCount(): Flow<Int> = MutableStateFlow(events.size)
    override suspend fun insert(event: AuditEventEntity) { events += event }
}

private class TestSecretStore : AccountCredentialStore {
    private val map = LinkedHashMap<String, String>()
    private var i = 0
    override suspend fun storeApiKey(accountId: String, secretValue: String): Result<String> {
        val id = "v_${++i}"
        map[id] = secretValue
        return Result.success(id)
    }
    override suspend fun readApiKey(credentialSecretId: String): Result<String> =
        map[credentialSecretId]?.let { Result.success(it) } ?: Result.failure(IllegalStateException("missing"))
    override suspend fun deleteCredential(credentialSecretId: String): Result<Unit> {
        map.remove(credentialSecretId)
        return Result.success(Unit)
    }
}

private class ConcurrencyTrackingTransport(
    private val handler: suspend (url: String, headers: Map<String, String>, attemptNum: Int) -> List<SseTransportEvent>,
) : AiHttpTransport {
    val currentInFlight = AtomicInteger(0)
    val peakInFlight = AtomicInteger(0)
    private val callCounts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long): HttpResponsePayload =
        HttpResponsePayload(200, """{"data":[]}""", emptyMap())

    override suspend fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeoutMs: Long): HttpResponsePayload =
        HttpResponsePayload(200, "{}", emptyMap())

    override fun postJsonSse(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Long,
    ): Flow<SseTransportEvent> = flow {
        val now = currentInFlight.incrementAndGet()
        peakInFlight.accumulateAndGet(now, ::maxOf)
        val key = "${url}_${headers["Authorization"] ?: headers["x-goog-api-key"] ?: headers["x-api-key"]}"
        val num = callCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        try {
            val events = handler(url, headers, num)
            events.forEach { emit(it) }
        } finally {
            currentInFlight.decrementAndGet()
        }
    }
}

class ParallelExecutionAndFileAnalysisTest {

    @Test
    fun parallelExecutionEnforcesBoundedConcurrencyIsolatesPartialFailuresRetries429AndBuildsComparison() = runTest {
        val transport = ConcurrencyTrackingTransport { url, headers, attempt ->
            delay(40L)
            when {
                // DeepSeek hits HTTP 429 on first try, succeeds on retry #2!
                url.contains("deepseek") && attempt == 1 -> listOf(
                    SseTransportEvent.HttpError(429, "rate_limited", retryAfterMs = 60L),
                )
                url.contains("deepseek") -> listOf(
                    SseTransportEvent.Event(null, """{"choices":[{"delta":{"content":"Regulatory compliance and margin risks identified."}}]}"""),
                    SseTransportEvent.Event(null, "[DONE]"),
                    SseTransportEvent.Closed,
                )
                url.contains("generativelanguage") -> listOf(
                    SseTransportEvent.Event(null, """{"candidates":[{"content":{"parts":[{"text":"Regulatory compliance and supplychain risks need mitigation."}]}}]}"""),
                    SseTransportEvent.Closed,
                )
                url.contains("openai") && headers["Authorization"]?.contains("BAD") == true -> listOf(
                    SseTransportEvent.HttpError(401, "invalid_key", retryAfterMs = null),
                )
                else -> listOf(
                    SseTransportEvent.Event(null, """{"choices":[{"delta":{"content":"Regulatory compliance and liquidity risks require review."}}]}"""),
                    SseTransportEvent.Event(null, "[DONE]"),
                    SseTransportEvent.Closed,
                )
            }
        }

        val providerDao = TestProviderDao()
        val accountDao = TestAccountDao()
        val taskDao = TestTaskDao()
        val noteDao = TestNoteDao()
        val secrets = TestSecretStore()
        val registry = ProviderRegistry.createDefault(providerDao, transport)
        val manager = MultiAccountManager(accountDao, registry, secrets)

        val openAiOk = manager.addAccount(CreateAccountRequest("openai", "OpenAI Work", apiKey = "sk-good-1")).getOrThrow()
        val openAiBad = manager.addAccount(CreateAccountRequest("openai", "OpenAI BadKey", apiKey = "sk-BAD-2")).getOrThrow()
        val geminiOk = manager.addAccount(CreateAccountRequest("gemini", "Gemini Work", apiKey = "AIza-good-3")).getOrThrow()
        val deepSeekRetry = manager.addAccount(CreateAccountRequest("deepseek", "DeepSeek Retry", apiKey = "sk-ds-4")).getOrThrow()
        val metaWebOnly = manager.addAccount(CreateAccountRequest("meta_ai", "Meta AI Consumer")).getOrThrow()

        val engine = ParallelAiExecutionEngine(
            accountManager = manager,
            providerRegistry = registry,
            taskDao = taskDao,
            noteDao = noteDao,
            config = ExecutionConfig(
                maxGlobalConcurrency = 2,
                maxPerProviderConcurrency = 1,
                maxRetries = 2,
                baseBackoffMs = 50L,
                maxBackoffMs = 200L,
            ),
            engineScope = this,
        )

        val run = engine.dispatchParallel(
            promptText = "Analyze this business proposal and identify the risks.",
            targetAccountIds = listOf(openAiOk.id, openAiBad.id, geminiOk.id, deepSeekRetry.id, metaWebOnly.id),
        ).getOrThrow()

        // Duplicate immediate dispatch MUST be blocked!
        val duplicate = engine.dispatchParallel(
            promptText = "Analyze this business proposal and identify the risks.",
            targetAccountIds = listOf(metaWebOnly.id, openAiOk.id, openAiBad.id, geminiOk.id, deepSeekRetry.id),
        )
        assertTrue(duplicate.isFailure)
        assertEquals("ERR_DUPLICATE_REQUEST_BLOCKED", duplicate.exceptionOrNull()?.message)

        val finalSnap = engine.awaitExecution(run.executionId)!!
        assertTrue("Peak concurrency (${transport.peakInFlight.get()}) must NEVER exceed maxGlobalConcurrency=2!", transport.peakInFlight.get() <= 2)
        assertEquals(ExecutionRunStatus.PARTIAL_SUCCESS, finalSnap.status)

        val byId = finalSnap.tasks.associateBy { it.accountId }
        assertEquals(AccountTaskStatus.SUCCEEDED, byId[openAiOk.id]?.status)
        assertEquals(AccountTaskStatus.SUCCEEDED, byId[geminiOk.id]?.status)
        assertEquals(AccountTaskStatus.SUCCEEDED, byId[deepSeekRetry.id]?.status)
        assertEquals(1, byId[deepSeekRetry.id]?.retryCount)
        assertEquals(AccountTaskStatus.FAILED, byId[openAiBad.id]?.status)
        assertEquals(AccountLifecycleState.AUTH_EXPIRED, manager.getAccount(openAiBad.id)?.lifecycleState)
        assertEquals(AccountTaskStatus.UNSUPPORTED, byId[metaWebOnly.id]?.status)

        // Comparison highlights agreements ("regulatory", "compliance") and consolidated draft
        val comparison = finalSnap.comparison
        assertNotNull(comparison)
        assertTrue(comparison!!.consensusTerms.contains("regulatory"))
        assertTrue(comparison.consensusTerms.contains("compliance"))
        assertTrue(comparison.consolidatedMarkdown.contains("Consolidated Multi-Account Synthesis"))

        // Pin & Save to Notes + Room persistence verified
        engine.togglePin(run.executionId, openAiOk.id)
        val noteId = engine.saveResponseToNotes(run.executionId, openAiOk.id).getOrThrow()
        assertTrue(noteDao.notes.any { it.id == noteId })
        assertTrue(taskDao.tasks.containsKey(run.executionId))
        assertEquals(5, taskDao.targets.size)
    }

    @Test
    fun cancellationStopsInFlightTasksCleanly() = runTest {
        val transport = ConcurrencyTrackingTransport { _, _, _ ->
            delay(5_000L)
            listOf(SseTransportEvent.Closed)
        }
        val registry = ProviderRegistry.createDefault(TestProviderDao(), transport)
        val manager = MultiAccountManager(TestAccountDao(), registry, TestSecretStore())
        val acc = manager.addAccount(CreateAccountRequest("openai", "Slow OpenAI", apiKey = "sk-slow")).getOrThrow()

        val engine = ParallelAiExecutionEngine(
            accountManager = manager,
            providerRegistry = registry,
            engineScope = this,
        )
        val run = engine.dispatchParallel("Long task", listOf(acc.id)).getOrThrow()
        delay(20L)
        engine.cancelExecution(run.executionId)
        val snap = engine.awaitExecution(run.executionId)!!
        assertEquals(ExecutionRunStatus.CANCELLED, snap.status)
        assertEquals(AccountTaskStatus.CANCELLED, snap.tasks.single().status)
    }

    @Test
    fun fileAnalysisEnforcesExplicitConsentBlocksSpoofedExecutablesAndExtractsLocalText() = runTest {
        val auditDao = TestAuditDao()
        val registry = ProviderRegistry.createDefault(TestProviderDao(), ConcurrencyTrackingTransport { _, _, _ -> emptyList() })
        val manager = MultiAccountManager(TestAccountDao(), registry, TestSecretStore())
        val openAi = manager.addAccount(CreateAccountRequest("openai", "OpenAI", apiKey = "sk-1")).getOrThrow()
        val deepSeek = manager.addAccount(CreateAccountRequest("deepseek", "DeepSeek", apiKey = "sk-2")).getOrThrow()

        val coordinator = AiFileAnalysisCoordinator(manager, auditDao)

        // Spoofed ELF executable renamed to `.pdf` MUST be rejected by magic-byte check!
        val elfBytes = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01, 0x01, 0x00)
        val spoofed = coordinator.preparePlan(
            AiFileAttachmentInput("proposal.pdf", "application/pdf", elfBytes),
            listOf(openAi.id),
        )
        assertTrue(spoofed.isFailure)
        assertEquals("ERR_UNSUPPORTED_OR_SPOOFED_MIME", spoofed.exceptionOrNull()?.message)

        // Legitimate CSV file prepares per-provider strategy (native vs local extraction fallback)
        val csvBytes = "quarter,revenue,risk\nQ1,120000,low\nQ2,95000,high".toByteArray(Charsets.UTF_8)
        val plan = coordinator.preparePlan(
            AiFileAttachmentInput("../finance/Q1_report.csv", "text/csv", csvBytes),
            listOf(openAi.id, deepSeek.id),
        ).getOrThrow()
        assertEquals("Q1_report.csv", plan.fileDisplayName)
        assertTrue(plan.perAccountStrategies.first { it.accountId == openAi.id }.nativeUploadSupported)
        assertFalse(plan.perAccountStrategies.first { it.accountId == deepSeek.id }.nativeUploadSupported)

        // Without explicit user consent -> MUST fail closed!
        val unconsented = coordinator.buildConsentedPrompt(
            userPrompt = "Summarize risks",
            plan = plan,
            targetAccountIds = setOf(openAi.id, deepSeek.id),
            consent = null,
        )
        assertTrue(unconsented.isFailure)
        assertEquals("ERR_EXTERNAL_FILE_CONSENT_REQUIRED", unconsented.exceptionOrNull()?.message)

        // With explicit user confirmation matching file SHA-256 & target accounts -> succeeds & logs redacted audit
        val consented = coordinator.buildConsentedPrompt(
            userPrompt = "Summarize risks",
            plan = plan,
            targetAccountIds = setOf(openAi.id, deepSeek.id),
            consent = AiFileExternalConsent(
                fileDisplayName = plan.fileDisplayName,
                fileSha256Hex = plan.sha256Hex,
                confirmedAccountIds = setOf(openAi.id, deepSeek.id),
                userConfirmedExternalTransmission = true,
                confirmedAtMs = 1_000L,
            ),
        ).getOrThrow()
        assertTrue(consented.contains("Q1,120000,low"))
        assertEquals(1, auditDao.events.size)
        assertFalse("Audit log MUST NEVER contain raw file content!", auditDao.events.single().redactedSummary.contains("120000"))
    }
}
