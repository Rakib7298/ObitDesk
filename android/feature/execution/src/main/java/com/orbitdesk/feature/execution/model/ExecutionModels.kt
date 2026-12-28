package com.orbitdesk.feature.execution.model

import com.orbitdesk.core.rustbridge.ComparisonAnalysisResult

/**
 * Bounded concurrency & retry configuration — strictly forbids unbounded parallel dispatch.
 */
data class ExecutionConfig(
    val maxGlobalConcurrency: Int = 4,
    val maxPerProviderConcurrency: Int = 2,
    val maxRetries: Int = 2,
    val baseBackoffMs: Long = 400L,
    val maxBackoffMs: Long = 10_000L,
    val requestTimeoutMs: Long = 45_000L,
    val duplicateWindowMs: Long = 4_000L,
) {
    init {
        require(maxGlobalConcurrency in 1..16) { "maxGlobalConcurrency must be in 1..16" }
        require(maxPerProviderConcurrency in 1..maxGlobalConcurrency) {
            "maxPerProviderConcurrency must be in 1..maxGlobalConcurrency"
        }
        require(maxRetries in 0..5) { "maxRetries must be in 0..5" }
    }
}

enum class AccountTaskStatus {
    QUEUED,
    RUNNING,
    STREAMING,
    RETRYING,
    RATE_LIMITED,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    UNSUPPORTED,
}

enum class ExecutionRunStatus {
    RUNNING,
    COMPLETED,
    PARTIAL_SUCCESS,
    FAILED,
    CANCELLED,
}

data class AccountExecutionTaskState(
    val accountId: String,
    val accountAlias: String,
    val providerKey: String,
    val modelId: String,
    val status: AccountTaskStatus,
    val queuePosition: Int,
    val retryCount: Int = 0,
    val durationMs: Long = 0L,
    val streamedText: String = "",
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val rateLimitRetryAfterMs: Long? = null,
    val isPinned: Boolean = false,
    val isSavedToNotes: Boolean = false,
) {
    val isTerminal: Boolean
        get() = status in setOf(
            AccountTaskStatus.SUCCEEDED,
            AccountTaskStatus.FAILED,
            AccountTaskStatus.CANCELLED,
            AccountTaskStatus.UNSUPPORTED,
        )
}

data class ParallelExecutionSnapshot(
    val executionId: String,
    val idempotencyKey: String,
    val promptText: String,
    val attachedFileLabel: String? = null,
    val status: ExecutionRunStatus,
    val tasks: List<AccountExecutionTaskState>,
    val comparison: ComparisonAnalysisResult? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val completedCount: Int
        get() = tasks.count { it.isTerminal }

    val succeededCount: Int
        get() = tasks.count { it.status == AccountTaskStatus.SUCCEEDED }
}

/**
 * Explicit user confirmation required before transmitting any local/workspace file to external AI accounts.
 */
data class AiFileAttachmentInput(
    val displayName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

data class AiFileExternalConsent(
    val fileDisplayName: String,
    val fileSha256Hex: String,
    val confirmedAccountIds: Set<String>,
    val userConfirmedExternalTransmission: Boolean,
    val confirmedAtMs: Long,
)

data class AiFileAccountStrategy(
    val accountId: String,
    val accountAlias: String,
    val providerKey: String,
    val nativeUploadSupported: Boolean,
    val strategySummary: String,
)

data class AiFileAnalysisPlan(
    val fileDisplayName: String,
    val normalizedMimeType: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val extractedLocalPreview: String?,
    val perAccountStrategies: List<AiFileAccountStrategy>,
    val requiresExplicitConsent: Boolean = true,
)
