package com.orbitdesk.feature.execution.engine

import com.orbitdesk.core.database.dao.NoteDao
import com.orbitdesk.core.database.dao.TaskDao
import com.orbitdesk.core.database.entity.NoteEntity
import com.orbitdesk.core.database.entity.TaskEntity
import com.orbitdesk.core.database.entity.TaskTargetEntity
import com.orbitdesk.core.rustbridge.ComparisonAnalysisResult
import com.orbitdesk.core.rustbridge.ComparisonEntryInput
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.feature.execution.model.AccountExecutionTaskState
import com.orbitdesk.feature.execution.model.AccountTaskStatus
import com.orbitdesk.feature.execution.model.ExecutionConfig
import com.orbitdesk.feature.execution.model.ExecutionRunStatus
import com.orbitdesk.feature.execution.model.ParallelExecutionSnapshot
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.model.AccountLifecycleState
import com.orbitdesk.feature.providers.model.AiChatMessage
import com.orbitdesk.feature.providers.model.AiMessageRole
import com.orbitdesk.feature.providers.model.AiProviderError
import com.orbitdesk.feature.providers.model.AiStreamChunk
import com.orbitdesk.feature.providers.model.AiSubmissionRequest
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/**
 * Bounded-concurrency, multi-account parallel AI execution engine.
 *
 * Guarantees:
 * - Global concurrency ceiling (`Semaphore(config.maxGlobalConcurrency)`) — never unbounded `Promise.all`.
 * - Per-provider concurrency ceiling (`Semaphore(config.maxPerProviderConcurrency)`).
 * - Per-account serialized queue (`Mutex` per accountId) so one account never overlaps requests.
 * - Bounded retries with Rust exponential backoff + jitter & HTTP 429 `Retry-After` handling.
 * - Duplicate request protection via Rust canonical idempotency key.
 * - Strict partial-failure isolation (one failing/unsupported account never blocks sibling accounts).
 * - Per-account & whole-run cancellation, Room `tasks`/`task_targets` persistence, and comparison analysis.
 */
class ParallelAiExecutionEngine(
    private val accountManager: MultiAccountManager,
    private val providerRegistry: ProviderRegistry,
    private val taskDao: TaskDao? = null,
    private val noteDao: NoteDao? = null,
    private val rustBridge: RustBridgeClient? = null,
    private val config: ExecutionConfig = ExecutionConfig(),
    private val engineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val globalSemaphore = Semaphore(config.maxGlobalConcurrency)
    private val providerSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val accountQueues = ConcurrentHashMap<String, Mutex>()
    private val stateMutex = Mutex()
    private val recentIdempotencyKeys = ConcurrentHashMap<String, Long>()
    private val runningJobs = ConcurrentHashMap<String, ConcurrentHashMap<String, Job>>()

    private val _activeExecution = MutableStateFlow<ParallelExecutionSnapshot?>(null)
    val activeExecution: StateFlow<ParallelExecutionSnapshot?> = _activeExecution.asStateFlow()

    private val _history = MutableStateFlow<List<ParallelExecutionSnapshot>>(emptyList())
    val history: StateFlow<List<ParallelExecutionSnapshot>> = _history.asStateFlow()

    suspend fun dispatchParallel(
        promptText: String,
        targetAccountIds: List<String>,
        systemPrompt: String? = null,
        attachedFileLabel: String? = null,
        fileFingerprint: String? = null,
        forceAllowDuplicate: Boolean = false,
    ): Result<ParallelExecutionSnapshot> {
        val cleanPrompt = promptText.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("ERR_EMPTY_PROMPT"))
        }
        val uniqueIds = targetAccountIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueIds.isEmpty()) {
            return Result.failure(IllegalArgumentException("ERR_NO_TARGET_ACCOUNTS"))
        }

        val idempotencyKey = rustBridge?.computeRequestIdempotencyKey(cleanPrompt, uniqueIds, fileFingerprint)
            ?: com.orbitdesk.core.rustbridge.fallbackIdempotencyKey(cleanPrompt, uniqueIds, fileFingerprint)

        val now = clockMs()
        if (!forceAllowDuplicate) {
            val prevTs = recentIdempotencyKeys[idempotencyKey]
            if (prevTs != null && (now - prevTs) < config.duplicateWindowMs) {
                return Result.failure(IllegalStateException("ERR_DUPLICATE_REQUEST_BLOCKED"))
            }
        }
        recentIdempotencyKeys[idempotencyKey] = now

        val executionId = "exec_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val initialTasks = uniqueIds.mapIndexed { idx, accId ->
            val acc = accountManager.getAccount(accId)
            val adapter = acc?.let { providerRegistry.findById(it.providerId) }
            val model = acc?.selectedModel ?: adapter?.descriptor?.defaultModelId ?: "default"
            AccountExecutionTaskState(
                accountId = accId,
                accountAlias = acc?.alias ?: "Unknown ($accId)",
                providerKey = acc?.providerKey ?: "unknown",
                modelId = model,
                status = AccountTaskStatus.QUEUED,
                queuePosition = idx + 1,
            )
        }

        val initialSnapshot = ParallelExecutionSnapshot(
            executionId = executionId,
            idempotencyKey = idempotencyKey,
            promptText = cleanPrompt,
            attachedFileLabel = attachedFileLabel,
            status = ExecutionRunStatus.RUNNING,
            tasks = initialTasks,
            createdAtMs = now,
            updatedAtMs = now,
        )

        publishSnapshot(initialSnapshot)
        persistSnapshot(initialSnapshot)

        val jobsMap = ConcurrentHashMap<String, Job>()
        runningJobs[executionId] = jobsMap

        for (task in initialTasks) {
            val job = engineScope.launch {
                executeSingleAccountTask(
                    executionId = executionId,
                    accountId = task.accountId,
                    promptText = cleanPrompt,
                    systemPrompt = systemPrompt,
                )
            }
            jobsMap[task.accountId] = job
        }

        return Result.success(initialSnapshot)
    }

    suspend fun cancelAccountTask(executionId: String, accountId: String) {
        runningJobs[executionId]?.remove(accountId)?.cancel()
        updateTask(executionId, accountId) { prev ->
            if (prev.isTerminal) {
                prev
            } else {
                prev.copy(
                    status = AccountTaskStatus.CANCELLED,
                    errorCode = "ERR_CANCELLED",
                    errorMessage = "Cancelled by user",
                )
            }
        }
        accountManager.transitionExecutionState(accountId, AccountLifecycleState.CONNECTED)
    }

    suspend fun cancelExecution(executionId: String) {
        val jobs = runningJobs.remove(executionId)
        jobs?.values?.forEach { it.cancel() }
        val snap = findSnapshot(executionId) ?: return
        val updatedTasks = snap.tasks.map { task ->
            if (task.isTerminal) {
                task
            } else {
                task.copy(
                    status = AccountTaskStatus.CANCELLED,
                    errorCode = "ERR_CANCELLED",
                    errorMessage = "Execution cancelled",
                )
            }
        }
        val finalized = snap.copy(
            status = ExecutionRunStatus.CANCELLED,
            tasks = updatedTasks,
            updatedAtMs = clockMs(),
        )
        publishSnapshot(finalized)
        persistSnapshot(finalized)
    }

    suspend fun togglePin(executionId: String, accountId: String) {
        updateTask(executionId, accountId) { prev -> prev.copy(isPinned = !prev.isPinned) }
    }

    suspend fun saveResponseToNotes(executionId: String, accountId: String): Result<String> {
        val dao = noteDao ?: return Result.failure(IllegalStateException("ERR_NOTE_DAO_UNAVAILABLE"))
        val snap = findSnapshot(executionId)
            ?: return Result.failure(IllegalArgumentException("ERR_EXECUTION_NOT_FOUND"))
        val task = snap.tasks.firstOrNull { it.accountId == accountId }
            ?: return Result.failure(IllegalArgumentException("ERR_TASK_NOT_FOUND"))
        if (task.streamedText.isBlank()) {
            return Result.failure(IllegalStateException("ERR_EMPTY_RESPONSE"))
        }
        val now = clockMs()
        val noteId = "note_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        dao.upsert(
            NoteEntity(
                id = noteId,
                title = "${task.accountAlias} (${task.providerKey}) — ${snap.promptText.take(40)}",
                bodyMarkdown = buildString {
                    appendLine("## Prompt")
                    appendLine(snap.promptText)
                    appendLine()
                    appendLine("## Response — ${task.accountAlias} (`${task.modelId}`)")
                    appendLine(task.streamedText)
                },
                tagsCsv = "ai-compare,${task.providerKey}",
                isPinned = task.isPinned,
                isFavorite = false,
                sourceTaskId = executionId,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )
        updateTask(executionId, accountId) { prev -> prev.copy(isSavedToNotes = true) }
        return Result.success(noteId)
    }

    /**
     * Suspends until all tasks in [executionId] finish (useful for deterministic testing & background workers).
     */
    suspend fun awaitExecution(executionId: String): ParallelExecutionSnapshot? {
        val jobs = runningJobs[executionId]?.values?.toList().orEmpty()
        jobs.forEach { it.join() }
        return findSnapshot(executionId)
    }

    private suspend fun executeSingleAccountTask(
        executionId: String,
        accountId: String,
        promptText: String,
        systemPrompt: String?,
    ) {
        val startedAt = clockMs()
        val account = accountManager.getAccount(accountId)
        if (account == null) {
            updateTask(executionId, accountId) {
                it.copy(
                    status = AccountTaskStatus.FAILED,
                    errorCode = "ERR_ACCOUNT_NOT_FOUND",
                    errorMessage = "Account not found",
                )
            }
            return
        }

        val adapter = providerRegistry.findById(account.providerId)
        val caps = accountManager.inspectCapabilities(accountId).getOrNull()
        if (adapter == null || caps == null || !caps.supportsParallelAutoDispatch) {
            updateTask(executionId, accountId) {
                it.copy(
                    status = AccountTaskStatus.UNSUPPORTED,
                    errorCode = "ERR_UNSUPPORTED_CAPABILITY",
                    errorMessage = caps?.explanation ?: "Provider does not support automated parallel dispatch",
                )
            }
            return
        }

        if (!account.isEnabled || account.isPaused) {
            updateTask(executionId, accountId) {
                it.copy(
                    status = AccountTaskStatus.FAILED,
                    errorCode = "ERR_ACCOUNT_PAUSED",
                    errorMessage = "Account is paused or disabled",
                )
            }
            return
        }

        if (account.isAuthExpired(clockMs())) {
            accountManager.transitionExecutionState(accountId, AccountLifecycleState.AUTH_EXPIRED, "ERR_AUTH_EXPIRED")
            updateTask(executionId, accountId) {
                it.copy(
                    status = AccountTaskStatus.FAILED,
                    errorCode = "ERR_AUTH_EXPIRED",
                    errorMessage = "Account authentication has expired; reauthenticate to continue",
                )
            }
            return
        }

        val apiKey = accountManager.resolveDecryptedApiKey(accountId)
        if (apiKey.isNullOrBlank()) {
            updateTask(executionId, accountId) {
                it.copy(
                    status = AccountTaskStatus.FAILED,
                    errorCode = "ERR_AUTH_REQUIRED",
                    errorMessage = "No encrypted API credential found in Keystore Vault",
                )
            }
            return
        }

        val accountQueue = accountQueues.computeIfAbsent(accountId) { Mutex() }
        val providerSemaphore = providerSemaphores.computeIfAbsent(account.providerKey) {
            Semaphore(config.maxPerProviderConcurrency)
        }

        val messages = buildList {
            if (!systemPrompt.isNullOrBlank()) add(AiChatMessage(AiMessageRole.SYSTEM, systemPrompt.trim()))
            add(AiChatMessage(AiMessageRole.USER, promptText))
        }
        val modelId = account.selectedModel ?: adapter.descriptor.defaultModelId ?: "default"

        try {
            // Strictly enforce per-account queue -> global semaphore -> per-provider semaphore!
            accountQueue.withLock {
                globalSemaphore.withPermit {
                    providerSemaphore.withPermit {
                        accountManager.transitionExecutionState(accountId, AccountLifecycleState.BUSY)
                        var attempt = 0
                        while (true) {
                            updateTask(executionId, accountId) {
                                it.copy(
                                    status = if (attempt == 0) AccountTaskStatus.RUNNING else AccountTaskStatus.RETRYING,
                                    retryCount = attempt,
                                    errorCode = null,
                                    errorMessage = null,
                                )
                            }

                            var streamError: AiProviderError? = null
                            var completedText: String? = null
                            val buffer = StringBuilder()

                            try {
                                withTimeout(config.requestTimeoutMs) {
                                    adapter.submitStreaming(
                                        account = account,
                                        apiKey = apiKey,
                                        request = AiSubmissionRequest(
                                            requestId = "${executionId}_${accountId}_$attempt",
                                            modelId = modelId,
                                            messages = messages,
                                            stream = true,
                                            timeoutMs = config.requestTimeoutMs,
                                        ),
                                    ).collect { chunk ->
                                        when (chunk) {
                                            is AiStreamChunk.Delta -> {
                                                buffer.append(chunk.text)
                                                val textNow = buffer.toString()
                                                updateTask(executionId, accountId) {
                                                    it.copy(
                                                        status = AccountTaskStatus.STREAMING,
                                                        streamedText = textNow,
                                                        durationMs = (clockMs() - startedAt).coerceAtLeast(0L),
                                                    )
                                                }
                                            }
                                            is AiStreamChunk.Completed -> {
                                                completedText = chunk.fullText.ifEmpty { buffer.toString() }
                                            }
                                            is AiStreamChunk.Failed -> {
                                                streamError = chunk.error
                                            }
                                        }
                                    }
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: TimeoutCancellationException) {
                                streamError = AiProviderError.NetworkFailure("Request timed out after ${config.requestTimeoutMs}ms")
                            } catch (t: Throwable) {
                                streamError = AiProviderError.NetworkFailure(t.message ?: "Unexpected transport error")
                            }

                            val err = streamError
                            if (err == null && completedText != null) {
                                val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
                                accountManager.transitionExecutionState(accountId, AccountLifecycleState.CONNECTED)
                                updateTask(executionId, accountId) {
                                    it.copy(
                                        status = AccountTaskStatus.SUCCEEDED,
                                        streamedText = completedText.orEmpty(),
                                        durationMs = elapsed,
                                        rateLimitRetryAfterMs = null,
                                        errorCode = null,
                                        errorMessage = null,
                                    )
                                }
                                break
                            }

                            val effectiveError = err ?: AiProviderError.NetworkFailure("Stream closed without completion")
                            if (effectiveError.retryable && attempt < config.maxRetries) {
                                val backoffMs = rustBridge?.computeBackoffDelayMs(
                                    attempt = attempt,
                                    baseDelayMs = config.baseBackoffMs,
                                    maxDelayMs = config.maxBackoffMs,
                                    retryAfterMs = effectiveError.retryAfterMs,
                                    jitterSeed = (accountId.hashCode().toLong() xor clockMs()),
                                ) ?: com.orbitdesk.core.rustbridge.fallbackBackoffDelayMs(
                                    attempt = attempt,
                                    baseDelayMs = config.baseBackoffMs,
                                    maxDelayMs = config.maxBackoffMs,
                                    retryAfterMs = effectiveError.retryAfterMs,
                                    jitterSeed = accountId.hashCode().toLong(),
                                )
                                val isRateLimit = effectiveError is AiProviderError.RateLimited
                                if (isRateLimit) {
                                    accountManager.transitionExecutionState(
                                        accountId,
                                        AccountLifecycleState.RATE_LIMITED,
                                        effectiveError.code,
                                    )
                                }
                                updateTask(executionId, accountId) {
                                    it.copy(
                                        status = if (isRateLimit) AccountTaskStatus.RATE_LIMITED else AccountTaskStatus.RETRYING,
                                        retryCount = attempt + 1,
                                        rateLimitRetryAfterMs = backoffMs,
                                        errorCode = effectiveError.code,
                                        errorMessage = effectiveError.message,
                                    )
                                }
                                delay(backoffMs)
                                attempt++
                            } else {
                                val nextLifecycle = when (effectiveError) {
                                    is AiProviderError.AuthExpired -> AccountLifecycleState.AUTH_EXPIRED
                                    is AiProviderError.RateLimited -> AccountLifecycleState.RATE_LIMITED
                                    is AiProviderError.UnsupportedCapability -> AccountLifecycleState.UNSUPPORTED
                                    else -> AccountLifecycleState.ERROR
                                }
                                accountManager.transitionExecutionState(accountId, nextLifecycle, effectiveError.code)
                                updateTask(executionId, accountId) {
                                    it.copy(
                                        status = AccountTaskStatus.FAILED,
                                        durationMs = (clockMs() - startedAt).coerceAtLeast(0L),
                                        errorCode = effectiveError.code,
                                        errorMessage = effectiveError.message,
                                        rateLimitRetryAfterMs = effectiveError.retryAfterMs,
                                    )
                                }
                                break
                            }
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            accountManager.transitionExecutionState(accountId, AccountLifecycleState.CONNECTED)
            updateTask(executionId, accountId) {
                if (it.isTerminal) it else it.copy(
                    status = AccountTaskStatus.CANCELLED,
                    durationMs = (clockMs() - startedAt).coerceAtLeast(0L),
                    errorCode = "ERR_CANCELLED",
                    errorMessage = "Cancelled",
                )
            }
        }
    }

    private suspend fun updateTask(
        executionId: String,
        accountId: String,
        transform: (AccountExecutionTaskState) -> AccountExecutionTaskState,
    ) {
        val updatedSnap = stateMutex.withLock {
            val current = findSnapshotLocked(executionId) ?: return@withLock null
            val newTasks = current.tasks.map { if (it.accountId == accountId) transform(it) else it }
            val allTerminal = newTasks.all { it.isTerminal }
            val nextStatus = if (!allTerminal) {
                ExecutionRunStatus.RUNNING
            } else {
                val okCount = newTasks.count { it.status == AccountTaskStatus.SUCCEEDED }
                val cancelCount = newTasks.count { it.status == AccountTaskStatus.CANCELLED }
                when {
                    okCount == newTasks.size -> ExecutionRunStatus.COMPLETED
                    okCount > 0 -> ExecutionRunStatus.PARTIAL_SUCCESS
                    cancelCount == newTasks.size -> ExecutionRunStatus.CANCELLED
                    else -> ExecutionRunStatus.FAILED
                }
            }
            val comparison: ComparisonAnalysisResult? = if (allTerminal) {
                val entries = newTasks
                    .filter { it.status == AccountTaskStatus.SUCCEEDED && it.streamedText.isNotBlank() }
                    .map { t ->
                        ComparisonEntryInput(
                            accountId = t.accountId,
                            accountLabel = t.accountAlias,
                            providerKey = t.providerKey,
                            responseText = t.streamedText,
                        )
                    }
                if (entries.isNotEmpty()) {
                    rustBridge?.analyzeResponseComparison(entries)
                        ?: com.orbitdesk.core.rustbridge.fallbackAnalyzeComparison(entries)
                } else {
                    null
                }
            } else {
                current.comparison
            }
            val next = current.copy(
                status = nextStatus,
                tasks = newTasks,
                comparison = comparison,
                updatedAtMs = clockMs(),
            )
            publishSnapshotLocked(next)
            if (allTerminal) {
                runningJobs.remove(executionId)
            }
            next
        }
        if (updatedSnap != null && updatedSnap.status != ExecutionRunStatus.RUNNING) {
            persistSnapshot(updatedSnap)
        }
    }

    private suspend fun findSnapshot(executionId: String): ParallelExecutionSnapshot? =
        stateMutex.withLock { findSnapshotLocked(executionId) }

    private fun findSnapshotLocked(executionId: String): ParallelExecutionSnapshot? {
        if (_activeExecution.value?.executionId == executionId) return _activeExecution.value
        return _history.value.firstOrNull { it.executionId == executionId }
    }

    private suspend fun publishSnapshot(snapshot: ParallelExecutionSnapshot) =
        stateMutex.withLock { publishSnapshotLocked(snapshot) }

    private fun publishSnapshotLocked(snapshot: ParallelExecutionSnapshot) {
        _activeExecution.value = snapshot
        val rest = _history.value.filterNot { it.executionId == snapshot.executionId }
        _history.value = (listOf(snapshot) + rest).take(25)
    }

    private suspend fun persistSnapshot(snapshot: ParallelExecutionSnapshot) {
        val dao = taskDao ?: return
        runCatching {
            dao.upsertTask(
                TaskEntity(
                    id = snapshot.executionId,
                    taskType = if (snapshot.tasks.size > 1) "parallel_compare" else "single_chat",
                    promptText = snapshot.promptText,
                    status = snapshot.status.name.lowercase(),
                    dispatchIdempotencyKey = snapshot.idempotencyKey,
                    createdAtMs = snapshot.createdAtMs,
                    updatedAtMs = snapshot.updatedAtMs,
                ),
            )
            dao.upsertTargets(
                snapshot.tasks.map { t ->
                    TaskTargetEntity(
                        id = "${snapshot.executionId}_${t.accountId}",
                        taskId = snapshot.executionId,
                        accountId = t.accountId,
                        modelLabel = t.modelId,
                        status = t.status.name.lowercase(),
                        responseText = t.streamedText,
                        errorMessage = t.errorMessage,
                        latencyMs = t.durationMs,
                        sequenceNo = t.queuePosition,
                        createdAtMs = snapshot.createdAtMs,
                        updatedAtMs = snapshot.updatedAtMs,
                    )
                },
            )
        }
    }
}
