package com.orbitdesk.feature.providers.adapter

import com.orbitdesk.feature.providers.model.AccountUsageQuota
import com.orbitdesk.feature.providers.model.AiAccount
import com.orbitdesk.feature.providers.model.AiMessageRole
import com.orbitdesk.feature.providers.model.AiModelInfo
import com.orbitdesk.feature.providers.model.AiProviderError
import com.orbitdesk.feature.providers.model.AiStreamChunk
import com.orbitdesk.feature.providers.model.AiSubmissionRequest
import com.orbitdesk.feature.providers.model.ProviderAuthMode
import com.orbitdesk.feature.providers.model.ProviderCapabilities
import com.orbitdesk.feature.providers.model.ProviderCapabilityState
import com.orbitdesk.feature.providers.model.ProviderDescriptor
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Unified contract implemented by every OrbitDesk AI provider adapter.
 */
interface AiProviderAdapter {
    val descriptor: ProviderDescriptor

    fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String? = null,
    ): ProviderCapabilities

    suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String>

    suspend fun discoverModels(
        account: AiAccount,
        apiKey: String?,
    ): Result<List<AiModelInfo>>

    fun submitStreaming(
        account: AiAccount,
        apiKey: String?,
        request: AiSubmissionRequest,
    ): Flow<AiStreamChunk>

    suspend fun fetchUsageQuota(
        account: AiAccount,
        apiKey: String?,
    ): AccountUsageQuota

    fun normalizeHttpError(
        statusCode: Int,
        rawBody: String,
        retryAfterMs: Long? = null,
    ): AiProviderError = defaultNormalizeHttpError(statusCode, rawBody, retryAfterMs)
}

internal fun defaultNormalizeHttpError(
    statusCode: Int,
    rawBody: String,
    retryAfterMs: Long? = null,
): AiProviderError = when (statusCode) {
    401, 403 -> AiProviderError.AuthExpired("Provider rejected API credentials (HTTP $statusCode)")
    402 -> AiProviderError.QuotaExceeded("Provider billing or credit quota exhausted (HTTP 402)")
    429 -> {
        val lower = rawBody.lowercase()
        if (lower.contains("insufficient_quota") || lower.contains("quota")) {
            AiProviderError.QuotaExceeded("Provider quota exceeded (HTTP 429)")
        } else {
            AiProviderError.RateLimited(retryAfterMs, "Provider rate limit reached (HTTP 429)")
        }
    }
    in 500..599 -> AiProviderError.ProviderUnavailable(statusCode)
    else -> AiProviderError.InvalidConfiguration("Provider returned HTTP $statusCode")
}

internal val providerJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * Reusable base adapter for official OpenAI-compatible REST/SSE endpoints
 * (`OpenAI`, `DeepSeek`, `Mistral`, `Qwen/DashScope`, `Custom`, and authorized Llama/Muse partner endpoints).
 */
open class OpenAiCompatibleAdapter(
    override val descriptor: ProviderDescriptor,
    protected val transport: AiHttpTransport,
    private val modelsPath: String = "/models",
    private val chatCompletionsPath: String = "/chat/completions",
    private val allowLoopbackForTest: Boolean = false,
) : AiProviderAdapter {

    override fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String?,
    ): ProviderCapabilities = descriptor.defaultCapabilities

    protected open fun resolveBaseUrl(account: AiAccount): Result<String> {
        val candidate = account.customEndpointUrl?.takeIf { it.isNotBlank() }
            ?: descriptor.officialApiBaseUrl
            ?: return Result.failure(
                AiProviderError.InvalidConfiguration(
                    "${descriptor.displayName} requires an official HTTPS API base URL",
                ),
            )
        return ProviderEndpointValidator.validate(candidate, allowLoopbackForTest).fold(
            onSuccess = { Result.success(it) },
            onFailure = { err -> Result.failure(AiProviderError.InvalidConfiguration(err.message ?: "Invalid base URL")) },
        )
    }

    override suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return Result.failure(AiProviderError.AuthenticationRequired())
        }
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val response = transport.get(
                url = "$baseUrl$modelsPath",
                headers = mapOf("Authorization" to "Bearer $key"),
                timeoutMs = 15_000L,
            )
            if (response.statusCode in 200..299) {
                Result.success("Official API credentials verified (HTTP ${response.statusCode})")
            } else {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(response.headers)
                Result.failure(normalizeHttpError(response.statusCode, response.body, retryAfter))
            }
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Network error validating credentials"))
        }
    }

    override suspend fun discoverModels(
        account: AiAccount,
        apiKey: String?,
    ): Result<List<AiModelInfo>> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(AiProviderError.AuthenticationRequired())
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val response = transport.get(
                url = "$baseUrl$modelsPath",
                headers = mapOf("Authorization" to "Bearer $key"),
                timeoutMs = 15_000L,
            )
            if (response.statusCode !in 200..299) {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(response.headers)
                return Result.failure(normalizeHttpError(response.statusCode, response.body, retryAfter))
            }
            val root = runCatching { providerJson.parseToJsonElement(response.body).jsonObject }.getOrNull()
            val dataArray = root?.get("data") as? JsonArray
            val models = dataArray.orEmpty().mapNotNull { elem ->
                val id = (elem as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.trim()
                if (id.isNullOrEmpty()) null else AiModelInfo(id = id, displayName = id)
            }
            Result.success(models)
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Model discovery network failure"))
        }
    }

    override fun submitStreaming(
        account: AiAccount,
        apiKey: String?,
        request: AiSubmissionRequest,
    ): Flow<AiStreamChunk> = flow {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            emit(AiStreamChunk.Failed(AiProviderError.AuthenticationRequired()))
            return@flow
        }
        val baseUrl = resolveBaseUrl(account).getOrElse { err ->
            emit(AiStreamChunk.Failed(err as? AiProviderError ?: AiProviderError.InvalidConfiguration(err.message ?: "Invalid URL")))
            return@flow
        }
        val bodyJson = buildJsonObject {
            put("model", request.modelId)
            put("stream", request.stream)
            request.temperature?.let { put("temperature", it) }
            request.maxOutputTokens?.let { put("max_tokens", it) }
            put(
                "messages",
                buildJsonArray {
                    request.messages.forEach { msg ->
                        add(
                            buildJsonObject {
                                put(
                                    "role",
                                    when (msg.role) {
                                        AiMessageRole.SYSTEM -> "system"
                                        AiMessageRole.USER -> "user"
                                        AiMessageRole.ASSISTANT -> "assistant"
                                    },
                                )
                                put("content", msg.content)
                            },
                        )
                    }
                },
            )
        }.toString()

        val headers = mapOf("Authorization" to "Bearer $key")
        if (!request.stream) {
            try {
                val resp = transport.postJson("$baseUrl$chatCompletionsPath", headers, bodyJson, request.timeoutMs)
                if (resp.statusCode !in 200..299) {
                    val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(resp.headers)
                    emit(AiStreamChunk.Failed(normalizeHttpError(resp.statusCode, resp.body, retryAfter)))
                    return@flow
                }
                val root = providerJson.parseToJsonElement(resp.body).jsonObject
                val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                val usage = root["usage"]?.jsonObject
                emit(
                    AiStreamChunk.Completed(
                        fullText = content,
                        modelUsed = root["model"]?.jsonPrimitive?.contentOrNull ?: request.modelId,
                        promptTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull,
                        completionTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull,
                    ),
                )
            } catch (t: Throwable) {
                emit(AiStreamChunk.Failed(AiProviderError.NetworkFailure(t.message ?: "Request failed")))
            }
            return@flow
        }

        val accumulated = StringBuilder()
        var modelUsed = request.modelId
        var finishReason: String? = null
        var failed = false
        transport.postJsonSse("$baseUrl$chatCompletionsPath", headers, bodyJson, request.timeoutMs).collect { ev ->
            when (ev) {
                is SseTransportEvent.Event -> {
                    val raw = ev.data.trim()
                    if (raw == "[DONE]" || raw.isEmpty()) return@collect
                    val chunkObj = runCatching { providerJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                        ?: return@collect
                    chunkObj["model"]?.jsonPrimitive?.contentOrNull?.let { modelUsed = it }
                    val choice = chunkObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    choice?.get("finish_reason")?.jsonPrimitive?.contentOrNull?.let { finishReason = it }
                    val delta = choice?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                    if (!delta.isNullOrEmpty()) {
                        accumulated.append(delta)
                        emit(AiStreamChunk.Delta(delta))
                    }
                }
                is SseTransportEvent.HttpError -> {
                    failed = true
                    emit(AiStreamChunk.Failed(normalizeHttpError(ev.statusCode, ev.body, ev.retryAfterMs)))
                }
                is SseTransportEvent.NetworkError -> {
                    failed = true
                    emit(AiStreamChunk.Failed(AiProviderError.NetworkFailure(ev.detail)))
                }
                SseTransportEvent.Closed -> Unit
            }
        }
        if (!failed) {
            emit(
                AiStreamChunk.Completed(
                    fullText = accumulated.toString(),
                    modelUsed = modelUsed,
                    finishReason = finishReason,
                ),
            )
        }
    }

    override suspend fun fetchUsageQuota(account: AiAccount, apiKey: String?): AccountUsageQuota =
        AccountUsageQuota(
            supportedByProvider = false,
            summary = "${descriptor.displayName} does not expose a client-key quota balance endpoint; rate limits are tracked from HTTP headers.",
        )
}

class OpenAiProviderAdapter(
    transport: AiHttpTransport,
    allowLoopbackForTest: Boolean = false,
) : OpenAiCompatibleAdapter(
    descriptor = ProviderDescriptor(
        id = "prov_openai",
        providerKey = "openai",
        displayName = "OpenAI",
        shortName = "OpenAI",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_BEARER,
        officialApiBaseUrl = "https://api.openai.com/v1",
        officialWebUrl = "https://chatgpt.com/",
        defaultModelId = "gpt-4o-mini",
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = true,
            supportsFileUpload = true,
            supportsVoiceInputOutput = true,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            explanation = "Official OpenAI REST/SSE API (`api.openai.com/v1`). Supports streaming, model discovery, vision, file upload, and audio transcription.",
        ),
        documentationNote = "Official OpenAI Platform API using Bearer token stored in Android Keystore Vault.",
    ),
    transport = transport,
    allowLoopbackForTest = allowLoopbackForTest,
)

class DeepSeekProviderAdapter(
    transport: AiHttpTransport,
    allowLoopbackForTest: Boolean = false,
) : OpenAiCompatibleAdapter(
    descriptor = ProviderDescriptor(
        id = "prov_deepseek",
        providerKey = "deepseek",
        displayName = "DeepSeek",
        shortName = "DeepSeek",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_BEARER,
        officialApiBaseUrl = "https://api.deepseek.com",
        officialWebUrl = "https://chat.deepseek.com/",
        defaultModelId = "deepseek-chat",
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = false,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            explanation = "Official DeepSeek OpenAI-compatible API (`api.deepseek.com`). File analysis uses local text extraction.",
        ),
        documentationNote = "Official DeepSeek API using Bearer token authentication.",
    ),
    transport = transport,
    allowLoopbackForTest = allowLoopbackForTest,
)

class MistralProviderAdapter(
    transport: AiHttpTransport,
    allowLoopbackForTest: Boolean = false,
) : OpenAiCompatibleAdapter(
    descriptor = ProviderDescriptor(
        id = "prov_mistral",
        providerKey = "mistral",
        displayName = "Mistral AI",
        shortName = "Mistral",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_BEARER,
        officialApiBaseUrl = "https://api.mistral.ai/v1",
        officialWebUrl = "https://chat.mistral.ai/",
        defaultModelId = "mistral-small-latest",
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = true,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            explanation = "Official Mistral AI REST/SSE API (`api.mistral.ai/v1`). Supports streaming, model discovery, and Pixtral vision.",
        ),
        documentationNote = "Official Mistral AI Platform API using Bearer token authentication.",
    ),
    transport = transport,
    allowLoopbackForTest = allowLoopbackForTest,
)

class QwenProviderAdapter(
    transport: AiHttpTransport,
    allowLoopbackForTest: Boolean = false,
) : OpenAiCompatibleAdapter(
    descriptor = ProviderDescriptor(
        id = "prov_qwen",
        providerKey = "qwen",
        displayName = "Qwen (DashScope)",
        shortName = "Qwen",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_BEARER,
        officialApiBaseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        officialWebUrl = "https://chat.qwen.ai/",
        defaultModelId = "qwen-plus",
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = true,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            explanation = "Official Alibaba Cloud DashScope OpenAI-compatible API (International default; CN endpoint configurable per account).",
        ),
        documentationNote = "Official DashScope compatible-mode endpoint (`dashscope-intl.aliyuncs.com` or `dashscope.aliyuncs.com`).",
    ),
    transport = transport,
    allowLoopbackForTest = allowLoopbackForTest,
)

class CustomOpenAiProviderAdapter(
    transport: AiHttpTransport,
    allowLoopbackForTest: Boolean = false,
) : OpenAiCompatibleAdapter(
    descriptor = ProviderDescriptor(
        id = "prov_custom_openai",
        providerKey = "custom_openai",
        displayName = "Custom Official API",
        shortName = "Custom API",
        category = "Configurable",
        authMode = ProviderAuthMode.API_KEY_BEARER,
        officialApiBaseUrl = null,
        officialWebUrl = null,
        defaultModelId = null,
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = false,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            requiresCustomEndpointForApi = true,
            explanation = "User-configured official OpenAI-compatible HTTPS endpoint (e.g. xAI Grok, Perplexity, Groq, Together, OpenRouter, or self-hosted vLLM/Ollama).",
        ),
        documentationNote = "Requires an explicit HTTPS base URL and Bearer API key configured per account.",
    ),
    transport = transport,
    allowLoopbackForTest = allowLoopbackForTest,
)
