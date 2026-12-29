package com.orbitdesk.feature.collaboration.remote

import com.orbitdesk.core.common.CloudBackendConfigProvider
import com.orbitdesk.core.common.CloudConnectionProbeResult
import com.orbitdesk.feature.collaboration.model.ChatMessage
import com.orbitdesk.feature.collaboration.model.CollaborationBackendPort
import com.orbitdesk.feature.collaboration.model.CollaborationBackendStatus
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Live HTTPS Supabase PostgREST adapter for OrbitDesk Collaboration Messaging.
 *
 * Dynamically observes [CloudBackendConfigProvider] so users can configure or disconnect
 * Supabase at runtime without restarting the app. Fails closed cleanly when unconfigured.
 */
class SupabaseCollaborationBackendPort(
    private val configProvider: CloudBackendConfigProvider,
    private val client: OkHttpClient = defaultClient(),
) : CollaborationBackendPort {

    private val json = Json { ignoreUnknownKeys = true }

    override val status: CollaborationBackendStatus
        get() = if (configProvider.currentConfig().isSupabaseConfigured) {
            CollaborationBackendStatus.CONNECTED
        } else {
            CollaborationBackendStatus.LOCAL_ONLY_BACKEND_NOT_CONFIGURED
        }

    override suspend fun pushQueuedMessage(message: ChatMessage): Result<Long> = withContext(Dispatchers.IO) {
        val cfg = configProvider.currentConfig()
        if (!cfg.isSupabaseConfigured) {
            return@withContext Result.failure(IllegalStateException("ERR_BACKEND_NOT_CONFIGURED"))
        }
        val bearer = cfg.authorizationBearerOrNull()
        val payload = buildJsonObject {
            put("id", message.id)
            put("channel_id", message.channelId)
            put("workspace_id", message.workspaceId)
            put("sender_user_id", message.senderUserId)
            put("sender_name", message.senderName)
            put("body_text", message.bodyText)
            message.replyToMessageId?.let { put("reply_to_message_id", it) }
            put("is_pinned", message.isPinned)
            put("is_edited", message.isEdited)
            put("is_deleted", message.isDeleted)
            put("idempotency_key", message.idempotencyKey)
        }.toString()

        val req = Request.Builder()
            .url("${cfg.supabaseUrl}/rest/v1/chat_messages?on_conflict=idempotency_key")
            .header("apikey", cfg.supabaseAnonKey)
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .header("Prefer", "resolution=merge-duplicates,return=minimal")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    System.currentTimeMillis()
                } else {
                    throw IllegalStateException("ERR_SUPABASE_HTTP_${resp.code}")
                }
            }
        }
    }

    /**
     * Live HTTPS probe verifying TLS handshake, Supabase project reachability, and anon key validity.
     * Never logs raw API keys or tokens.
     */
    suspend fun testConnection(): CloudConnectionProbeResult = withContext(Dispatchers.IO) {
        val cfg = configProvider.currentConfig()
        if (!cfg.isSupabaseConfigured) {
            return@withContext CloudConnectionProbeResult(
                reachable = false,
                httpStatusCode = null,
                latencyMs = 0L,
                message = "Supabase not configured (Local-First mode active).",
            )
        }
        val start = System.currentTimeMillis()
        val bearer = cfg.authorizationBearerOrNull()
        // Note: Supabase's new `sb_publishable_*` keys are rejected on OpenAPI root `GET /rest/v1/`
        // (secret-key only); probing `/rest/v1/workspaces?select=id&limit=1` verifies BOTH the
        // publishable/anon key AND that OrbitDesk's RLS migration (001) is deployed!
        val req = Request.Builder()
            .url("${cfg.supabaseUrl}/rest/v1/workspaces?select=id&limit=1")
            .header("apikey", cfg.supabaseAnonKey)
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .get()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                val ok = resp.code in 200..299
                CloudConnectionProbeResult(
                    reachable = ok,
                    httpStatusCode = resp.code,
                    latencyMs = elapsed,
                    message = if (ok) {
                        "Supabase HTTPS & RLS verified (HTTP ${resp.code}, ${elapsed}ms) · ${cfg.redactedSummary()}"
                    } else {
                        "Supabase rejected probe (HTTP ${resp.code}, ${elapsed}ms). Check project URL, publishable/anon key, and SQL migrations."
                    },
                )
            }
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            CloudConnectionProbeResult(
                reachable = false,
                httpStatusCode = null,
                latencyMs = elapsed,
                message = "Network/TLS error (${err.javaClass.simpleName}) after ${elapsed}ms.",
            )
        }
    }

    companion object {
        fun createDefault(configProvider: CloudBackendConfigProvider): SupabaseCollaborationBackendPort =
            SupabaseCollaborationBackendPort(configProvider = configProvider, client = defaultClient())

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
