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
 * Official Google Gemini REST/SSE adapter.
 * SECURITY INVARIANT: Sends `x-goog-api-key` strictly via HTTP header — NEVER in URL query string.
 */
class GeminiProviderAdapter(
    private val transport: AiHttpTransport,
    private val allowLoopbackForTest: Boolean = false,
) : AiProviderAdapter {

    override val descriptor: ProviderDescriptor = ProviderDescriptor(
        id = "prov_gemini",
        providerKey = "gemini",
        displayName = "Google Gemini",
        shortName = "Gemini",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_CUSTOM_HEADER,
        officialApiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        officialWebUrl = "https://gemini.google.com/",
        defaultModelId = "gemini-2.5-flash",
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
            explanation = "Official Google Gemini REST/SSE API (`generativelanguage.googleapis.com/v1beta`) with header-only `x-goog-api-key` auth.",
        ),
        documentationNote = "Official Gemini API; API key transmitted strictly in `x-goog-api-key` header.",
    )

    override fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String?,
    ): ProviderCapabilities = descriptor.defaultCapabilities

    private fun resolveBaseUrl(account: AiAccount): Result<String> {
        val candidate = account.customEndpointUrl?.takeIf { it.isNotBlank() }
            ?: descriptor.officialApiBaseUrl!!
        return ProviderEndpointValidator.validate(candidate, allowLoopbackForTest).fold(
            onSuccess = { Result.success(it) },
            onFailure = { err -> Result.failure(AiProviderError.InvalidConfiguration(err.message ?: "Invalid Gemini URL")) },
        )
    }

    override suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(AiProviderError.AuthenticationRequired())
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val resp = transport.get(
                url = "$baseUrl/models",
                headers = mapOf("x-goog-api-key" to key),
                timeoutMs = 15_000L,
            )
            if (resp.statusCode in 200..299) {
                Result.success("Gemini API credentials verified (HTTP ${resp.statusCode})")
            } else {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(resp.headers)
                Result.failure(normalizeHttpError(resp.statusCode, resp.body, retryAfter))
            }
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Gemini validation network error"))
        }
    }

    override suspend fun discoverModels(account: AiAccount, apiKey: String?): Result<List<AiModelInfo>> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(AiProviderError.AuthenticationRequired())
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val resp = transport.get(
                url = "$baseUrl/models",
                headers = mapOf("x-goog-api-key" to key),
                timeoutMs = 15_000L,
            )
            if (resp.statusCode !in 200..299) {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(resp.headers)
                return Result.failure(normalizeHttpError(resp.statusCode, resp.body, retryAfter))
            }
            val root = runCatching { providerJson.parseToJsonElement(resp.body).jsonObject }.getOrNull()
            val arr = root?.get("models") as? JsonArray
            val models = arr.orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val rawName = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val display = obj["displayName"]?.jsonPrimitive?.contentOrNull ?: rawName
                AiModelInfo(id = rawName, displayName = display, supportsStreaming = true, supportsVision = true)
            }
            Result.success(models)
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Gemini model discovery failed"))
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
        val modelSlug = request.modelId.removePrefix("models/")
        val systemText = request.messages.filter { it.role == AiMessageRole.SYSTEM }.joinToString("\n") { it.content }
        val bodyJson = buildJsonObject {
            if (systemText.isNotBlank()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", systemText) }) })
                    },
                )
            }
            put(
                "contents",
                buildJsonArray {
                    request.messages.filter { it.role != AiMessageRole.SYSTEM }.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", if (msg.role == AiMessageRole.ASSISTANT) "model" else "user")
                                put("parts", buildJsonArray { add(buildJsonObject { put("text", msg.content) }) })
                            },
                        )
                    }
                },
            )
            if (request.temperature != null || request.maxOutputTokens != null) {
                put(
                    "generationConfig",
                    buildJsonObject {
                        request.temperature?.let { put("temperature", it) }
                        request.maxOutputTokens?.let { put("maxOutputTokens", it) }
                    },
                )
            }
        }.toString()

        val headers = mapOf("x-goog-api-key" to key)
        val url = "$baseUrl/models/$modelSlug:streamGenerateContent?alt=sse"
        val accumulated = StringBuilder()
        var failed = false

        transport.postJsonSse(url, headers, bodyJson, request.timeoutMs).collect { ev ->
            when (ev) {
                is SseTransportEvent.Event -> {
                    val obj = runCatching { providerJson.parseToJsonElement(ev.data).jsonObject }.getOrNull()
                        ?: return@collect
                    val parts = obj["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray.orEmpty()
                    for (part in parts) {
                        val txt = (part as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                        if (!txt.isNullOrEmpty()) {
                            accumulated.append(txt)
                            emit(AiStreamChunk.Delta(txt))
                        }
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
            emit(AiStreamChunk.Completed(fullText = accumulated.toString(), modelUsed = modelSlug))
        }
    }

    override suspend fun fetchUsageQuota(account: AiAccount, apiKey: String?): AccountUsageQuota =
        AccountUsageQuota(
            supportedByProvider = false,
            summary = "Google Gemini API does not expose a client-side remaining quota REST endpoint.",
        )
}

/**
 * Official Anthropic Claude Messages API adapter (`x-api-key` + `anthropic-version: 2023-06-01`).
 */
class ClaudeProviderAdapter(
    private val transport: AiHttpTransport,
    private val allowLoopbackForTest: Boolean = false,
) : AiProviderAdapter {

    override val descriptor: ProviderDescriptor = ProviderDescriptor(
        id = "prov_claude",
        providerKey = "claude",
        displayName = "Anthropic Claude",
        shortName = "Claude",
        category = "Official API",
        authMode = ProviderAuthMode.API_KEY_CUSTOM_HEADER,
        officialApiBaseUrl = "https://api.anthropic.com/v1",
        officialWebUrl = "https://claude.ai/",
        defaultModelId = "claude-sonnet-4-20250514",
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.OFFICIAL_API_ONLY,
            supportsOfficialApi = true,
            supportsStreaming = true,
            supportsModelDiscovery = true,
            supportsImageInput = true,
            supportsFileUpload = true,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = true,
            supportsPerAccountProxy = true,
            explanation = "Official Anthropic Messages API (`api.anthropic.com/v1/messages`) with typed SSE streaming, vision, and PDF document support.",
        ),
        documentationNote = "Official Anthropic Messages API (`x-api-key` + `anthropic-version: 2023-06-01`).",
    )

    override fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String?,
    ): ProviderCapabilities = descriptor.defaultCapabilities

    private fun resolveBaseUrl(account: AiAccount): Result<String> {
        val candidate = account.customEndpointUrl?.takeIf { it.isNotBlank() }
            ?: descriptor.officialApiBaseUrl!!
        return ProviderEndpointValidator.validate(candidate, allowLoopbackForTest).fold(
            onSuccess = { Result.success(it) },
            onFailure = { err -> Result.failure(AiProviderError.InvalidConfiguration(err.message ?: "Invalid Anthropic URL")) },
        )
    }

    private fun authHeaders(apiKey: String): Map<String, String> = mapOf(
        "x-api-key" to apiKey,
        "anthropic-version" to ANTHROPIC_API_VERSION,
    )

    override suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(AiProviderError.AuthenticationRequired())
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val resp = transport.get("$baseUrl/models", authHeaders(key), timeoutMs = 15_000L)
            if (resp.statusCode in 200..299) {
                Result.success("Anthropic API credentials verified (HTTP ${resp.statusCode})")
            } else {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(resp.headers)
                Result.failure(normalizeHttpError(resp.statusCode, resp.body, retryAfter))
            }
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Anthropic validation network error"))
        }
    }

    override suspend fun discoverModels(account: AiAccount, apiKey: String?): Result<List<AiModelInfo>> {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(AiProviderError.AuthenticationRequired())
        val baseUrl = resolveBaseUrl(account).getOrElse { return Result.failure(it) }
        return try {
            val resp = transport.get("$baseUrl/models", authHeaders(key), timeoutMs = 15_000L)
            if (resp.statusCode !in 200..299) {
                val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(resp.headers)
                return Result.failure(normalizeHttpError(resp.statusCode, resp.body, retryAfter))
            }
            val root = runCatching { providerJson.parseToJsonElement(resp.body).jsonObject }.getOrNull()
            val arr = root?.get("data") as? JsonArray
            val models = arr.orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val display = obj["display_name"]?.jsonPrimitive?.contentOrNull ?: id
                AiModelInfo(id = id, displayName = display, supportsStreaming = true, supportsVision = true)
            }
            Result.success(models)
        } catch (t: Throwable) {
            Result.failure(AiProviderError.NetworkFailure(t.message ?: "Anthropic model discovery failed"))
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
        val systemText = request.messages.filter { it.role == AiMessageRole.SYSTEM }.joinToString("\n") { it.content }
        val bodyJson = buildJsonObject {
            put("model", request.modelId)
            put("max_tokens", request.maxOutputTokens ?: 2048)
            put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            request.temperature?.let { put("temperature", it) }
            put(
                "messages",
                buildJsonArray {
                    request.messages.filter { it.role != AiMessageRole.SYSTEM }.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", if (msg.role == AiMessageRole.ASSISTANT) "assistant" else "user")
                                put("content", msg.content)
                            },
                        )
                    }
                },
            )
        }.toString()

        val accumulated = StringBuilder()
        var promptTokens: Int? = null
        var completionTokens: Int? = null
        var failed = false

        transport.postJsonSse("$baseUrl/messages", authHeaders(key), bodyJson, request.timeoutMs).collect { ev ->
            when (ev) {
                is SseTransportEvent.Event -> {
                    val obj = runCatching { providerJson.parseToJsonElement(ev.data).jsonObject }.getOrNull()
                        ?: return@collect
                    val eventType = ev.eventType ?: obj["type"]?.jsonPrimitive?.contentOrNull
                    when (eventType) {
                        "content_block_delta" -> {
                            val txt = obj["delta"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                            if (!txt.isNullOrEmpty()) {
                                accumulated.append(txt)
                                emit(AiStreamChunk.Delta(txt))
                            }
                        }
                        "message_start" -> {
                            promptTokens = obj["message"]?.jsonObject?.get("usage")?.jsonObject
                                ?.get("input_tokens")?.jsonPrimitive?.intOrNull
                        }
                        "message_delta" -> {
                            completionTokens = obj["usage"]?.jsonObject
                                ?.get("output_tokens")?.jsonPrimitive?.intOrNull
                        }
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
                    modelUsed = request.modelId,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                ),
            )
        }
    }

    override suspend fun fetchUsageQuota(account: AiAccount, apiKey: String?): AccountUsageQuota =
        AccountUsageQuota(
            supportedByProvider = false,
            summary = "Anthropic API communicates rate limits via response headers (`anthropic-ratelimit-*`).",
        )

    private companion object {
        const val ANTHROPIC_API_VERSION = "2023-06-01"
    }
}
