package com.orbitdesk.feature.providers.adapter

import com.orbitdesk.feature.providers.model.AccountUsageQuota
import com.orbitdesk.feature.providers.model.AiAccount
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

/**
 * Dedicated Meta AI provider adapter (`provider-meta-ai`).
 *
 * Truthful integration policy (verified 2026-12-28 in `docs/M5_PROVIDER_COMPATIBILITY.md`):
 * 1. Consumer `https://www.meta.ai/` has NO official public developer API — never scraped or
 *    cookie-extracted. On M4-verified `MULTI_PROFILE` devices it exposes `WEB_SESSION_SUPPORTED`
 *    (interactive isolated profile only); on unsupported devices it fails closed to `UNSUPPORTED`.
 * 2. Meta officially retired first-party `api.llama.com`. Users with an official OpenAI-compatible
 *    Llama hosting partner (e.g., Groq, Together AI, DeepInfra, OpenRouter, or self-hosted Llama
 *    Stack / vLLM HTTPS endpoint) may configure that official endpoint + Bearer key per account to
 *    unlock `OFFICIAL_API_ONLY` streaming & parallel dispatch.
 */
class MetaAiProviderAdapter(
    private val transport: AiHttpTransport,
    private val allowLoopbackForTest: Boolean = false,
) : AiProviderAdapter {

    override val descriptor: ProviderDescriptor = ProviderDescriptor(
        id = "prov_meta_ai",
        providerKey = "meta_ai",
        displayName = "Meta AI",
        shortName = "Meta AI",
        category = "Meta & Llama",
        authMode = ProviderAuthMode.API_OR_WEB_SESSION,
        officialApiBaseUrl = null,
        officialWebUrl = "https://www.meta.ai/",
        defaultModelId = null,
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.WEB_SESSION_SUPPORTED,
            supportsOfficialApi = true,
            supportsStreaming = false,
            supportsModelDiscovery = false,
            supportsImageInput = false,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = false,
            supportsPerAccountProxy = false,
            requiresCustomEndpointForApi = true,
            explanation = "Consumer meta.ai has no public developer API (interactive M4 isolated web session only; retired api.llama.com is not used). Configure an authorized Llama OpenAI-compatible HTTPS partner endpoint to enable automated streaming & parallel dispatch.",
        ),
        documentationNote = "Separates consumer meta.ai (M4 isolated web only) from authorized OpenAI-compatible Llama API partners. Zero private-endpoint scraping or cookie extraction.",
    )

    private val partnerApiDelegate = OpenAiCompatibleAdapter(
        descriptor = descriptor,
        transport = transport,
        allowLoopbackForTest = allowLoopbackForTest,
    )

    override fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String?,
    ): ProviderCapabilities {
        val hasApiEndpoint = !customEndpointUrl.isNullOrBlank() &&
            ProviderEndpointValidator.validate(customEndpointUrl, allowLoopbackForTest).isSuccess
        if (hasApiEndpoint) {
            return ProviderCapabilities(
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
                explanation = "Authorized Llama OpenAI-compatible HTTPS partner endpoint configured. Supports SSE streaming and parallel multi-account execution.",
            )
        }
        val webAllowed = webSessionCapability?.webSessionsAllowed == true
        return if (webAllowed) {
            descriptor.defaultCapabilities.copy(
                capabilityState = ProviderCapabilityState.WEB_SESSION_SUPPORTED,
                supportsParallelAutoDispatch = false,
                explanation = "M4 MULTI_PROFILE verified: consumer meta.ai runs inside an isolated per-account WebView session only (no public chat API; automated parallel dispatch requires an authorized Llama API partner endpoint).",
            )
        } else {
            descriptor.defaultCapabilities.copy(
                capabilityState = ProviderCapabilityState.UNSUPPORTED,
                supportsOfficialApi = true,
                supportsParallelAutoDispatch = false,
                explanation = "Device lacks verified WebView MULTI_PROFILE isolation and no authorized Llama API partner endpoint is configured. Add an official OpenAI-compatible Llama partner URL + key to connect.",
            )
        }
    }

    override suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return partnerApiDelegate.validateAuthentication(account, apiKey, webSessionCapability)
        }
        return if (webSessionCapability?.webSessionsAllowed == true) {
            Result.success("Isolated M4 WebView session ready for interactive login at https://www.meta.ai/ (no cookie extraction)")
        } else {
            Result.failure(
                AiProviderError.UnsupportedCapability(
                    "Consumer meta.ai requires verified WebView MULTI_PROFILE isolation or an authorized Llama API partner endpoint.",
                ),
            )
        }
    }

    override suspend fun discoverModels(account: AiAccount, apiKey: String?): Result<List<AiModelInfo>> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return partnerApiDelegate.discoverModels(account, apiKey)
        }
        return Result.failure(
            AiProviderError.UnsupportedCapability(
                "Consumer meta.ai has no public model discovery API. Configure an authorized Llama partner endpoint.",
            ),
        )
    }

    override fun submitStreaming(
        account: AiAccount,
        apiKey: String?,
        request: AiSubmissionRequest,
    ): Flow<AiStreamChunk> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return partnerApiDelegate.submitStreaming(account, apiKey, request)
        }
        return flow {
            emit(
                AiStreamChunk.Failed(
                    AiProviderError.UnsupportedCapability(
                        "Consumer meta.ai does not expose a public chat API; automated dispatch is disabled by policy. Open the isolated WebView session or configure an authorized Llama API partner endpoint.",
                    ),
                ),
            )
        }
    }

    override suspend fun fetchUsageQuota(account: AiAccount, apiKey: String?): AccountUsageQuota =
        AccountUsageQuota(
            supportedByProvider = false,
            summary = "Meta AI consumer sessions do not expose a quota API; Llama partner limits follow the configured endpoint.",
        )
}

/**
 * Dedicated Muse AI provider adapter (`provider-muse-ai`).
 *
 * Truthful disambiguation (verified 2026-12-28 in `docs/M5_PROVIDER_COMPATIBILITY.md`):
 * - `muse.ai` is an AI video hosting & semantic video search platform (NOT a general LLM chat API).
 * - `MusePrime v0.9.13` is OrbitDesk's M0 desktop reference architecture (NOT a chat API provider).
 * - Separate official compatible Muse model endpoints (where authorized by the user with an
 *   explicit HTTPS base URL + Bearer API key) are supported cleanly without fabricating endpoints.
 */
class MuseAiProviderAdapter(
    private val transport: AiHttpTransport,
    private val allowLoopbackForTest: Boolean = false,
) : AiProviderAdapter {

    override val descriptor: ProviderDescriptor = ProviderDescriptor(
        id = "prov_muse_ai",
        providerKey = "muse_ai",
        displayName = "Muse AI",
        shortName = "Muse AI",
        category = "Muse Ecosystem",
        authMode = ProviderAuthMode.API_OR_WEB_SESSION,
        officialApiBaseUrl = null,
        officialWebUrl = "https://muse.ai/",
        defaultModelId = null,
        defaultCapabilities = ProviderCapabilities(
            capabilityState = ProviderCapabilityState.WEB_SESSION_SUPPORTED,
            supportsOfficialApi = true,
            supportsStreaming = false,
            supportsModelDiscovery = false,
            supportsImageInput = false,
            supportsFileUpload = false,
            supportsVoiceInputOutput = false,
            supportsUsageQuotaApi = false,
            supportsCancellation = true,
            supportsParallelAutoDispatch = false,
            supportsPerAccountProxy = false,
            requiresCustomEndpointForApi = true,
            explanation = "Distinguished from MusePrime (desktop app) and muse.ai (video platform): no default public Muse chat API is hardcoded. Use M4 isolated web session or configure an authorized official OpenAI-compatible Muse API endpoint + key.",
        ),
        documentationNote = "Extensible Muse AI adapter; avoids fabricating undocumented endpoints and clearly distinguishes MusePrime from muse.ai video hosting.",
    )

    private val officialApiDelegate = OpenAiCompatibleAdapter(
        descriptor = descriptor,
        transport = transport,
        allowLoopbackForTest = allowLoopbackForTest,
    )

    override fun discoverCapabilities(
        webSessionCapability: WebSessionCapability?,
        customEndpointUrl: String?,
    ): ProviderCapabilities {
        val hasApiEndpoint = !customEndpointUrl.isNullOrBlank() &&
            ProviderEndpointValidator.validate(customEndpointUrl, allowLoopbackForTest).isSuccess
        if (hasApiEndpoint) {
            return ProviderCapabilities(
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
                explanation = "User-configured official compatible Muse API endpoint active. Supports SSE streaming and parallel multi-account execution.",
            )
        }
        val webAllowed = webSessionCapability?.webSessionsAllowed == true
        return if (webAllowed) {
            descriptor.defaultCapabilities.copy(
                capabilityState = ProviderCapabilityState.WEB_SESSION_SUPPORTED,
                supportsParallelAutoDispatch = false,
                explanation = "No official default Muse LLM chat endpoint exists (muse.ai is a video platform; MusePrime is a desktop shell). Interactive M4 isolated WebView session is available; configure an official compatible API URL + key for automated dispatch.",
            )
        } else {
            descriptor.defaultCapabilities.copy(
                capabilityState = ProviderCapabilityState.UNSUPPORTED,
                supportsOfficialApi = true,
                supportsParallelAutoDispatch = false,
                explanation = "No official default Muse chat API exists and WebView MULTI_PROFILE is unavailable on this device. Configure an authorized official compatible API endpoint to enable.",
            )
        }
    }

    override suspend fun validateAuthentication(
        account: AiAccount,
        apiKey: String?,
        webSessionCapability: WebSessionCapability?,
    ): Result<String> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return officialApiDelegate.validateAuthentication(account, apiKey, webSessionCapability)
        }
        return if (webSessionCapability?.webSessionsAllowed == true) {
            Result.success("Isolated M4 WebView session ready for Muse web workspace (zero cookie extraction)")
        } else {
            Result.failure(
                AiProviderError.UnsupportedCapability(
                    "Muse AI requires either verified WebView MULTI_PROFILE isolation or a user-configured official compatible API endpoint.",
                ),
            )
        }
    }

    override suspend fun discoverModels(account: AiAccount, apiKey: String?): Result<List<AiModelInfo>> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return officialApiDelegate.discoverModels(account, apiKey)
        }
        return Result.failure(
            AiProviderError.UnsupportedCapability(
                "No default public Muse model discovery API exists. Configure an official compatible endpoint.",
            ),
        )
    }

    override fun submitStreaming(
        account: AiAccount,
        apiKey: String?,
        request: AiSubmissionRequest,
    ): Flow<AiStreamChunk> {
        if (!account.customEndpointUrl.isNullOrBlank()) {
            return officialApiDelegate.submitStreaming(account, apiKey, request)
        }
        return flow {
            emit(
                AiStreamChunk.Failed(
                    AiProviderError.UnsupportedCapability(
                        "Muse AI has no default public chat API; automated dispatch requires configuring an authorized official compatible API endpoint.",
                    ),
                ),
            )
        }
    }

    override suspend fun fetchUsageQuota(account: AiAccount, apiKey: String?): AccountUsageQuota =
        AccountUsageQuota(
            supportedByProvider = false,
            summary = "Muse AI does not expose a default public quota API.",
        )
}
