package com.orbitdesk.feature.providers.registry

import com.orbitdesk.core.database.dao.ProviderDao
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.feature.providers.adapter.AiHttpTransport
import com.orbitdesk.feature.providers.adapter.AiProviderAdapter
import com.orbitdesk.feature.providers.adapter.ClaudeProviderAdapter
import com.orbitdesk.feature.providers.adapter.CustomOpenAiProviderAdapter
import com.orbitdesk.feature.providers.adapter.DeepSeekProviderAdapter
import com.orbitdesk.feature.providers.adapter.GeminiProviderAdapter
import com.orbitdesk.feature.providers.adapter.MetaAiProviderAdapter
import com.orbitdesk.feature.providers.adapter.MistralProviderAdapter
import com.orbitdesk.feature.providers.adapter.MuseAiProviderAdapter
import com.orbitdesk.feature.providers.adapter.OpenAiProviderAdapter
import com.orbitdesk.feature.providers.adapter.QwenProviderAdapter
import com.orbitdesk.feature.providers.model.ProviderCapabilities
import com.orbitdesk.feature.providers.model.ProviderDescriptor
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import java.util.concurrent.ConcurrentHashMap

data class RegisteredProviderView(
    val descriptor: ProviderDescriptor,
    val liveCapabilities: ProviderCapabilities,
)

/**
 * Extensible multi-provider AI registry managing all built-in and custom official API adapters
 * and synchronizing truthful capability states into Room `providers`.
 */
class ProviderRegistry(
    private val providerDao: ProviderDao,
    initialAdapters: List<AiProviderAdapter>,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val adaptersByKey = ConcurrentHashMap<String, AiProviderAdapter>()
    private val adaptersById = ConcurrentHashMap<String, AiProviderAdapter>()

    init {
        initialAdapters.forEach { register(it) }
    }

    fun register(adapter: AiProviderAdapter) {
        adaptersByKey[adapter.descriptor.providerKey] = adapter
        adaptersById[adapter.descriptor.id] = adapter
    }

    fun findByKey(providerKey: String): AiProviderAdapter? = adaptersByKey[providerKey.trim().lowercase()]

    fun findById(providerId: String): AiProviderAdapter? = adaptersById[providerId]

    fun allAdapters(): List<AiProviderAdapter> = adaptersByKey.values
        .sortedWith(compareBy<AiProviderAdapter> { providerSortWeight(it.descriptor.providerKey) }.thenBy { it.descriptor.displayName })

    fun buildCapabilityMatrix(webSessionCapability: WebSessionCapability?): List<RegisteredProviderView> =
        allAdapters().map { adapter ->
            RegisteredProviderView(
                descriptor = adapter.descriptor,
                liveCapabilities = adapter.discoverCapabilities(webSessionCapability),
            )
        }

    /**
     * Seeds or updates Room `providers` with accurate capability states without overwriting user favorites.
     */
    suspend fun syncCatalogToDatabase(webSessionCapability: WebSessionCapability?) {
        val now = clockMs()
        val existingByKey = providerDao.findAll().associateBy { it.providerKey }
        val entities = allAdapters().map { adapter ->
            val desc = adapter.descriptor
            val caps = adapter.discoverCapabilities(webSessionCapability)
            val prev = existingByKey[desc.providerKey]
            ProviderEntity(
                id = prev?.id ?: desc.id,
                providerKey = desc.providerKey,
                displayName = desc.displayName,
                shortName = desc.shortName,
                integrationMode = if (caps.supportsOfficialApi && !caps.requiresCustomEndpointForApi) {
                    "official_api"
                } else {
                    "hybrid_api_or_web"
                },
                availabilityStatus = caps.capabilityState.wireName,
                entryUrl = desc.officialApiBaseUrl ?: desc.officialWebUrl,
                supportsStreaming = caps.supportsStreaming,
                supportsAttachments = caps.supportsFileUpload || caps.supportsImageInput,
                supportsCancellation = caps.supportsCancellation,
                supportsModelSelection = caps.supportsModelDiscovery,
                supportsProxy = caps.supportsPerAccountProxy,
                isCustom = desc.providerKey == "custom_openai",
                isFavorite = prev?.isFavorite ?: (desc.providerKey in DEFAULT_FAVORITES),
                lastCompatibilityCheckMs = now,
                createdAtMs = prev?.createdAtMs ?: now,
                updatedAtMs = now,
            )
        }
        providerDao.upsertAll(entities)
    }

    companion object {
        private val DEFAULT_FAVORITES = setOf("openai", "gemini", "claude", "deepseek")

        private fun providerSortWeight(key: String): Int = when (key) {
            "openai" -> 1
            "gemini" -> 2
            "claude" -> 3
            "deepseek" -> 4
            "meta_ai" -> 5
            "muse_ai" -> 6
            "mistral" -> 7
            "qwen" -> 8
            "custom_openai" -> 9
            else -> 50
        }

        fun createDefault(
            providerDao: ProviderDao,
            transport: AiHttpTransport,
            allowLoopbackForTest: Boolean = false,
        ): ProviderRegistry = ProviderRegistry(
            providerDao = providerDao,
            initialAdapters = listOf(
                OpenAiProviderAdapter(transport, allowLoopbackForTest),
                GeminiProviderAdapter(transport, allowLoopbackForTest),
                ClaudeProviderAdapter(transport, allowLoopbackForTest),
                DeepSeekProviderAdapter(transport, allowLoopbackForTest),
                MistralProviderAdapter(transport, allowLoopbackForTest),
                QwenProviderAdapter(transport, allowLoopbackForTest),
                MetaAiProviderAdapter(transport, allowLoopbackForTest),
                MuseAiProviderAdapter(transport, allowLoopbackForTest),
                CustomOpenAiProviderAdapter(transport, allowLoopbackForTest),
            ),
        )
    }
}
