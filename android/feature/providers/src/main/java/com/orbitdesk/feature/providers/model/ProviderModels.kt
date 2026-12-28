package com.orbitdesk.feature.providers.model

import kotlinx.serialization.Serializable

/**
 * Authoritative M5 provider capability states.
 * Never report a capability as available if the underlying provider does not officially support it.
 */
@Serializable
enum class ProviderCapabilityState(val wireName: String) {
    AVAILABLE("available"),
    EXPERIMENTAL("experimental"),
    OFFICIAL_API_ONLY("official_api_only"),
    WEB_SESSION_SUPPORTED("web_session_supported"),
    UNSUPPORTED("unsupported"),
    TEMPORARILY_UNAVAILABLE("temporarily_unavailable"),
    AUTHENTICATION_REQUIRED("authentication_required"),
}

@Serializable
enum class ProviderAuthMode {
    API_KEY_BEARER,
    API_KEY_CUSTOM_HEADER,
    ISOLATED_WEB_SESSION,
    API_OR_WEB_SESSION,
}

@Serializable
data class ProviderCapabilities(
    val capabilityState: ProviderCapabilityState,
    val supportsOfficialApi: Boolean,
    val supportsStreaming: Boolean,
    val supportsModelDiscovery: Boolean,
    val supportsImageInput: Boolean,
    val supportsFileUpload: Boolean,
    val supportsVoiceInputOutput: Boolean,
    val supportsUsageQuotaApi: Boolean,
    val supportsCancellation: Boolean,
    val supportsParallelAutoDispatch: Boolean,
    val supportsPerAccountProxy: Boolean,
    val requiresCustomEndpointForApi: Boolean = false,
    val explanation: String,
)

data class ProviderDescriptor(
    val id: String,
    val providerKey: String,
    val displayName: String,
    val shortName: String,
    val category: String,
    val authMode: ProviderAuthMode,
    val officialApiBaseUrl: String?,
    val officialWebUrl: String?,
    val defaultModelId: String?,
    val defaultCapabilities: ProviderCapabilities,
    val documentationNote: String,
)

/**
 * Strict M5 multi-account lifecycle state machine.
 * Core path: `DISCONNECTED -> AUTHENTICATING -> CONNECTED -> BUSY -> CONNECTED`
 */
@Serializable
enum class AccountLifecycleState {
    DISCONNECTED,
    AUTHENTICATING,
    CONNECTED,
    BUSY,
    PAUSED,
    RATE_LIMITED,
    AUTH_EXPIRED,
    ERROR,
    UNSUPPORTED,
    REMOVING,
}

@Serializable
data class AccountUsageQuota(
    val supportedByProvider: Boolean,
    val requestsRemaining: Long? = null,
    val tokensRemaining: Long? = null,
    val resetAtEpochMs: Long? = null,
    val summary: String,
)

data class AiAccount(
    val id: String,
    val providerId: String,
    val providerKey: String,
    val alias: String,
    val description: String,
    val category: String,
    val avatarToken: String,
    val colorHex: String,
    val labels: List<String>,
    val lifecycleState: AccountLifecycleState,
    val isEnabled: Boolean,
    val isPaused: Boolean,
    val isPreferred: Boolean,
    val priority: Int,
    val selectedModel: String?,
    val customEndpointUrl: String?,
    val credentialSecretId: String?,
    val hasStoredCredential: Boolean,
    val authExpiresAtMs: Long?,
    val lastValidatedAtMs: Long?,
    val lastErrorCode: String?,
    val quota: AccountUsageQuota?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    fun isAuthExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        authExpiresAtMs != null && authExpiresAtMs <= nowMs

    fun isEligibleForParallelExecution(
        capabilities: ProviderCapabilities,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = isEnabled &&
        !isPaused &&
        capabilities.supportsParallelAutoDispatch &&
        !isAuthExpired(nowMs) &&
        lifecycleState in setOf(AccountLifecycleState.CONNECTED, AccountLifecycleState.BUSY) &&
        hasStoredCredential
}

@Serializable
data class AiModelInfo(
    val id: String,
    val displayName: String,
    val supportsStreaming: Boolean = true,
    val supportsVision: Boolean = false,
)

@Serializable
enum class AiMessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
}

@Serializable
data class AiChatMessage(
    val role: AiMessageRole,
    val content: String,
)

data class AiSubmissionRequest(
    val requestId: String,
    val modelId: String,
    val messages: List<AiChatMessage>,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val stream: Boolean = true,
    val timeoutMs: Long = 45_000L,
)

sealed interface AiStreamChunk {
    data class Delta(val text: String) : AiStreamChunk
    data class Completed(
        val fullText: String,
        val modelUsed: String,
        val finishReason: String? = null,
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
    ) : AiStreamChunk
    data class Failed(val error: AiProviderError) : AiStreamChunk
}

data class AccountHealthReport(
    val accountId: String,
    val providerKey: String,
    val healthy: Boolean,
    val capabilityState: ProviderCapabilityState,
    val lifecycleState: AccountLifecycleState,
    val latencyMs: Long?,
    val summary: String,
    val errorCode: String? = null,
    val checkedAtMs: Long,
)

/**
 * Normalized, redacted provider error hierarchy (zero raw API keys/tokens allowed in messages).
 */
sealed class AiProviderError(
    val code: String,
    override val message: String,
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
) : Exception(message) {
    class AuthenticationRequired(detail: String = "Authentication credentials required") :
        AiProviderError("ERR_AUTH_REQUIRED", detail, retryable = false)

    class AuthExpired(detail: String = "Provider rejected credentials (401/403)") :
        AiProviderError("ERR_AUTH_EXPIRED", detail, retryable = false)

    class RateLimited(retryAfterMs: Long?, detail: String = "Provider rate limit reached (429)") :
        AiProviderError("ERR_RATE_LIMITED", detail, retryable = true, retryAfterMs = retryAfterMs)

    class QuotaExceeded(detail: String = "Provider quota or billing limit exceeded") :
        AiProviderError("ERR_QUOTA_EXCEEDED", detail, retryable = false)

    class UnsupportedCapability(detail: String) :
        AiProviderError("ERR_UNSUPPORTED_CAPABILITY", detail, retryable = false)

    class InvalidConfiguration(detail: String) :
        AiProviderError("ERR_INVALID_CONFIG", detail, retryable = false)

    class ProviderUnavailable(httpStatus: Int, detail: String = "Upstream provider returned HTTP $httpStatus") :
        AiProviderError("ERR_PROVIDER_UNAVAILABLE", detail, retryable = true)

    class NetworkFailure(detail: String = "Network transport failure") :
        AiProviderError("ERR_NETWORK_FAILURE", detail, retryable = true)

    class Cancelled(detail: String = "Request cancelled") :
        AiProviderError("ERR_CANCELLED", detail, retryable = false)
}

/**
 * Non-secret export model: strictly excludes API keys, tokens, cookies, and vault IDs.
 */
@Serializable
data class NonSecretAccountConfigExport(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long,
    val accounts: List<NonSecretAccountEntry>,
)

@Serializable
data class NonSecretAccountEntry(
    val id: String,
    val providerKey: String,
    val alias: String,
    val description: String,
    val category: String,
    val avatarToken: String,
    val colorHex: String,
    val labels: List<String>,
    val isEnabled: Boolean,
    val isPaused: Boolean,
    val isPreferred: Boolean,
    val priority: Int,
    val selectedModel: String?,
    val customEndpointUrl: String?,
)
