package com.orbitdesk.core.rustbridge

import uniffi.orbit_uniffi.OrbitComparisonEntry
import uniffi.orbit_uniffi.OrbitEngine
import uniffi.orbit_uniffi.OrbitFfiException
import uniffi.orbit_uniffi.analyzeResponseComparison as ffiAnalyzeResponseComparison
import uniffi.orbit_uniffi.computeBackoffDelayMs as ffiComputeBackoffDelayMs
import uniffi.orbit_uniffi.computeRequestIdempotencyKey as ffiComputeRequestIdempotencyKey
import uniffi.orbit_uniffi.evaluatePinLockout as ffiEvaluatePinLockout
import uniffi.orbit_uniffi.hashPinSalted as ffiHashPinSalted
import uniffi.orbit_uniffi.verifyPinSalted as ffiVerifyPinSalted

/**
 * Runtime status of the Kotlin <-> Rust UniFFI bridge.
 */
sealed interface RustBridgeState {
    data class Ready(
        val engineVersion: String,
        val contractVersion: Int,
        val targetArch: String,
        val targetOs: String,
    ) : RustBridgeState

    data class ContractMismatch(
        val expected: Int,
        val actual: Int,
        val message: String,
    ) : RustBridgeState

    data class Unavailable(
        val reason: String,
    ) : RustBridgeState
}

data class EnginePingResult(
    val echoedNonce: String,
    val sequence: Long,
    val engineVersion: String,
    val contractVersion: Int,
)

data class PinLockoutStatus(
    val isLocked: Boolean,
    val retryAfterMs: Long,
    val nextLockoutDurationMs: Long,
)

data class ComparisonEntryInput(
    val accountId: String,
    val accountLabel: String,
    val providerKey: String,
    val responseText: String,
)

data class AccountComparisonInsight(
    val accountId: String,
    val accountLabel: String,
    val wordCount: Int,
    val uniqueTerms: List<String>,
    val missingConsensusTerms: List<String>,
)

data class ComparisonAnalysisResult(
    val consensusTerms: List<String>,
    val insights: List<AccountComparisonInsight>,
    val consolidatedMarkdown: String,
)

/**
 * Abstraction over the UniFFI Rust engine so Android ViewModels and tests never couple
 * directly to JNA native loading.
 */
interface RustBridgeClient : AutoCloseable {
    val state: RustBridgeState
    fun ping(nonce: String): Result<EnginePingResult>
    fun redactDiagnosticText(rawText: String): String
    fun hashPinSalted(pin: String): Result<String>
    fun verifyPinSalted(pin: String, phcHash: String): Result<Boolean>
    fun evaluatePinLockout(
        failedAttempts: Int,
        nowEpochMs: Long,
        lockedUntilMs: Long,
    ): PinLockoutStatus

    fun computeBackoffDelayMs(
        attempt: Int,
        baseDelayMs: Long,
        maxDelayMs: Long,
        retryAfterMs: Long?,
        jitterSeed: Long,
    ): Long = fallbackBackoffDelayMs(attempt, baseDelayMs, maxDelayMs, retryAfterMs, jitterSeed)

    fun computeRequestIdempotencyKey(
        prompt: String,
        accountIds: List<String>,
        fileFingerprint: String? = null,
    ): String = fallbackIdempotencyKey(prompt, accountIds, fileFingerprint)

    fun analyzeResponseComparison(entries: List<ComparisonEntryInput>): ComparisonAnalysisResult =
        fallbackAnalyzeComparison(entries)
}

/**
 * Production UniFFI-backed implementation loading `liborbit_uniffi.so`.
 */
class UniFfiRustBridgeClient(
    expectedContractVersion: Int,
) : RustBridgeClient {

    private val engine: OrbitEngine?
    override val state: RustBridgeState

    init {
        var initializedEngine: OrbitEngine? = null
        state = try {
            val handle = OrbitEngine(expectedContractVersion.toUInt())
            val info = handle.versionInfo()
            initializedEngine = handle
            RustBridgeState.Ready(
                engineVersion = info.engineVersion,
                contractVersion = info.contractVersion.toInt(),
                targetArch = info.targetArch,
                targetOs = info.targetOs,
            )
        } catch (mismatch: OrbitFfiException.ContractMismatch) {
            RustBridgeState.ContractMismatch(
                expected = mismatch.expected.toInt(),
                actual = mismatch.actual.toInt(),
                message = mismatch.message ?: "UniFFI contract version mismatch",
            )
        } catch (t: Throwable) {
            RustBridgeState.Unavailable(
                reason = t.message ?: t::class.java.simpleName,
            )
        }
        engine = initializedEngine
    }

    override fun ping(nonce: String): Result<EnginePingResult> {
        val activeEngine = engine
            ?: return Result.failure(IllegalStateException("Rust engine is not initialized: $state"))
        return runCatching {
            val response = activeEngine.ping(nonce)
            EnginePingResult(
                echoedNonce = response.echoedNonce,
                sequence = response.sequence.toLong(),
                engineVersion = response.engineVersion,
                contractVersion = response.contractVersion.toInt(),
            )
        }
    }

    override fun redactDiagnosticText(rawText: String): String {
        val activeEngine = engine ?: return "[BRIDGE_UNAVAILABLE_REDACTED]"
        return runCatching { activeEngine.redactText(rawText) }
            .getOrDefault("[BRIDGE_ERROR_REDACTED]")
    }

    override fun hashPinSalted(pin: String): Result<String> {
        if (engine == null) {
            return Result.failure(IllegalStateException("Rust engine is not initialized: $state"))
        }
        return runCatching { ffiHashPinSalted(pin) }
    }

    override fun verifyPinSalted(pin: String, phcHash: String): Result<Boolean> {
        if (engine == null) {
            return Result.failure(IllegalStateException("Rust engine is not initialized: $state"))
        }
        return runCatching { ffiVerifyPinSalted(pin, phcHash) }
    }

    override fun evaluatePinLockout(
        failedAttempts: Int,
        nowEpochMs: Long,
        lockedUntilMs: Long,
    ): PinLockoutStatus {
        if (engine != null) {
            runCatching {
                val res = ffiEvaluatePinLockout(
                    failedAttempts = failedAttempts.coerceAtLeast(0).toUInt(),
                    nowEpochMs = nowEpochMs.coerceAtLeast(0L).toULong(),
                    lockedUntilMs = lockedUntilMs.coerceAtLeast(0L).toULong(),
                )
                return PinLockoutStatus(
                    isLocked = res.isLocked,
                    retryAfterMs = res.retryAfterMs.toLong(),
                    nextLockoutDurationMs = res.nextLockoutDurationMs.toLong(),
                )
            }
        }
        val retryAfter = (lockedUntilMs - nowEpochMs).coerceAtLeast(0L)
        val nextDuration = when (failedAttempts + 1) {
            in 0..4 -> 0L
            in 5..6 -> 30_000L
            in 7..8 -> 120_000L
            9 -> 300_000L
            else -> 900_000L
        }
        return PinLockoutStatus(
            isLocked = retryAfter > 0L,
            retryAfterMs = retryAfter,
            nextLockoutDurationMs = nextDuration,
        )
    }

    override fun computeBackoffDelayMs(
        attempt: Int,
        baseDelayMs: Long,
        maxDelayMs: Long,
        retryAfterMs: Long?,
        jitterSeed: Long,
    ): Long {
        if (engine != null) {
            runCatching {
                return ffiComputeBackoffDelayMs(
                    attempt = attempt.coerceAtLeast(0).toUInt(),
                    baseDelayMs = baseDelayMs.coerceAtLeast(50L).toULong(),
                    maxDelayMs = maxDelayMs.coerceAtLeast(50L).toULong(),
                    retryAfterMs = retryAfterMs?.takeIf { it > 0L }?.toULong(),
                    jitterSeed = jitterSeed.toULong(),
                ).toLong()
            }
        }
        return fallbackBackoffDelayMs(attempt, baseDelayMs, maxDelayMs, retryAfterMs, jitterSeed)
    }

    override fun computeRequestIdempotencyKey(
        prompt: String,
        accountIds: List<String>,
        fileFingerprint: String?,
    ): String {
        if (engine != null) {
            runCatching {
                return ffiComputeRequestIdempotencyKey(prompt, accountIds, fileFingerprint)
            }
        }
        return fallbackIdempotencyKey(prompt, accountIds, fileFingerprint)
    }

    override fun analyzeResponseComparison(entries: List<ComparisonEntryInput>): ComparisonAnalysisResult {
        if (engine != null) {
            runCatching {
                val ffiInputs = entries.map {
                    OrbitComparisonEntry(
                        accountId = it.accountId,
                        accountLabel = it.accountLabel,
                        providerKey = it.providerKey,
                        responseText = it.responseText,
                    )
                }
                val res = ffiAnalyzeResponseComparison(ffiInputs)
                return ComparisonAnalysisResult(
                    consensusTerms = res.consensusTerms,
                    insights = res.insights.map { ins ->
                        AccountComparisonInsight(
                            accountId = ins.accountId,
                            accountLabel = ins.accountLabel,
                            wordCount = ins.wordCount.toInt(),
                            uniqueTerms = ins.uniqueTerms,
                            missingConsensusTerms = ins.missingConsensusTerms,
                        )
                    },
                    consolidatedMarkdown = res.consolidatedMarkdown,
                )
            }
        }
        return fallbackAnalyzeComparison(entries)
    }

    override fun close() {
        runCatching { engine?.close() }
    }
}

fun fallbackBackoffDelayMs(
    attempt: Int,
    baseDelayMs: Long,
    maxDelayMs: Long,
    retryAfterMs: Long?,
    jitterSeed: Long,
): Long {
    val safeBase = baseDelayMs.coerceIn(50L, 60_000L)
    val safeMax = maxDelayMs.coerceAtLeast(safeBase).coerceAtMost(300_000L)
    val shift = attempt.coerceIn(0, 10)
    val expDelay = (safeBase shl shift).coerceAtMost(safeMax)
    val floored = if (retryAfterMs != null && retryAfterMs > 0L) {
        maxOf(expDelay, retryAfterMs.coerceAtMost(safeMax))
    } else {
        expDelay
    }
    val jitterPct = kotlin.math.abs((jitterSeed + attempt * 31L) % 26L)
    return (floored + (floored * jitterPct) / 100L).coerceAtMost(safeMax)
}

fun fallbackIdempotencyKey(
    prompt: String,
    accountIds: List<String>,
    fileFingerprint: String?,
): String {
    val normPrompt = prompt.trim().lowercase().split(Regex("\\s+")).joinToString(" ")
    val normAccounts = accountIds.map { it.trim() }.sorted().distinct().joinToString(",")
    val combined = "$normPrompt|$normAccounts|${fileFingerprint.orEmpty()}"
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(combined.toByteArray(Charsets.UTF_8))
    return "idem_" + digest.take(16).joinToString("") { "%02x".format(it) }
}

fun fallbackAnalyzeComparison(entries: List<ComparisonEntryInput>): ComparisonAnalysisResult {
    if (entries.isEmpty()) {
        return ComparisonAnalysisResult(emptyList(), emptyList(), "No completed responses available to compare.")
    }
    val stopwords = setOf(
        "about", "after", "because", "before", "being", "between", "could", "during", "first",
        "from", "have", "having", "into", "more", "most", "other", "should", "since", "some",
        "such", "than", "that", "their", "them", "then", "there", "these", "they", "this",
        "those", "through", "under", "very", "what", "when", "where", "which", "while", "with", "would",
    )
    val termSets = entries.map { e ->
        e.responseText.lowercase().split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 5 && it !in stopwords }
            .toSet()
    }
    val freq = mutableMapOf<String, Int>()
    termSets.forEach { set -> set.forEach { t -> freq[t] = (freq[t] ?: 0) + 1 } }
    val minAgree = if (entries.size >= 2) 2 else 1
    val consensus = freq.entries.filter { it.value >= minAgree }
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(12).map { it.key }
    val consensusSet = consensus.toSet()
    val insights = entries.mapIndexed { idx, entry ->
        val own = termSets[idx]
        AccountComparisonInsight(
            accountId = entry.accountId,
            accountLabel = entry.accountLabel,
            wordCount = entry.responseText.trim().split(Regex("\\s+")).count { it.isNotEmpty() },
            uniqueTerms = own.filter { freq[it] == 1 }.sorted().take(8),
            missingConsensusTerms = consensusSet.filter { it !in own }.sorted().take(8),
        )
    }
    val md = buildString {
        appendLine("## Consolidated Multi-Account Synthesis")
        appendLine("- **Compared Responses:** ${entries.size}")
        if (consensus.isNotEmpty()) {
            appendLine("- **Shared Key Themes (Agreement):** ${consensus.joinToString(", ")}")
        }
        entries.zip(insights).forEach { (e, ins) ->
            appendLine("\n### ${e.accountLabel} (${e.providerKey}) — ${ins.wordCount} words")
            appendLine(e.responseText.trim().take(240))
        }
    }
    return ComparisonAnalysisResult(consensus, insights, md)
}
