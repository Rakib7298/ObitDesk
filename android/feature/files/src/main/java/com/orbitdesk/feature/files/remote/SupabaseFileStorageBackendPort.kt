package com.orbitdesk.feature.files.remote

import com.orbitdesk.core.common.CloudBackendConfigProvider
import com.orbitdesk.feature.files.model.FileStorageBackendPort
import com.orbitdesk.feature.files.model.FileStorageBackendStatus
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Live HTTPS Supabase Private Storage + `file-sign-url` Edge Function adapter.
 *
 * Security:
 * - Uploads exclusively to private bucket `orbitdesk-private-files`.
 * - Short-lived signed URLs (`<= 300s`) are minted strictly server-side by `file-sign-url`.
 * - Never exposes permanent public URLs.
 */
class SupabaseFileStorageBackendPort(
    private val configProvider: CloudBackendConfigProvider,
    private val client: OkHttpClient = defaultClient(),
) : FileStorageBackendPort {

    private val json = Json { ignoreUnknownKeys = true }

    override val status: FileStorageBackendStatus
        get() = if (configProvider.currentConfig().isSupabaseConfigured) {
            FileStorageBackendStatus.CONNECTED
        } else {
            FileStorageBackendStatus.LOCAL_PRIVATE_ONLY
        }

    override suspend fun uploadPrivateObject(
        workspaceId: String,
        storagePath: String,
        mimeType: String,
        payload: ByteArray,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cfg = configProvider.currentConfig()
        if (!cfg.isSupabaseConfigured) {
            return@withContext Result.failure(IllegalStateException("ERR_STORAGE_BACKEND_NOT_CONFIGURED"))
        }
        val bearer = cfg.authorizationBearerOrNull()
        val req = Request.Builder()
            .url("${cfg.supabaseUrl}/storage/v1/object/orbitdesk-private-files/$storagePath")
            .header("apikey", cfg.supabaseAnonKey)
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .header("x-upsert", "true")
            .post(payload.toRequestBody(mimeType.toMediaType()))
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("ERR_STORAGE_UPLOAD_HTTP_${resp.code}")
                }
            }
        }
    }

    override suspend fun mintShortLivedSignedUrl(
        workspaceId: String,
        storagePath: String,
        ttlSeconds: Long,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = configProvider.currentConfig()
        if (!cfg.isSupabaseConfigured) {
            return@withContext Result.failure(IllegalStateException("ERR_STORAGE_BACKEND_NOT_CONFIGURED"))
        }
        val fileId = storagePath.split('/').getOrNull(1).orEmpty()
        val bearer = cfg.authorizationBearerOrNull()
        val body = buildJsonObject {
            put("file_id", fileId)
            put("ttl_seconds", ttlSeconds.coerceIn(30L, 300L))
        }.toString()

        val req = Request.Builder()
            .url("${cfg.supabaseUrl}/functions/v1/file-sign-url")
            .header("apikey", cfg.supabaseAnonKey)
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("ERR_SIGN_URL_HTTP_${resp.code}")
                }
                val parsed = json.parseToJsonElement(raw).jsonObject
                parsed["signed_url"]?.jsonPrimitive?.content
                    ?: throw IllegalStateException("ERR_SIGN_URL_MISSING_IN_RESPONSE")
            }
        }
    }

    override suspend fun deletePrivateObject(storagePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cfg = configProvider.currentConfig()
        if (!cfg.isSupabaseConfigured) return@withContext Result.success(Unit)
        val bearer = cfg.authorizationBearerOrNull()
        val req = Request.Builder()
            .url("${cfg.supabaseUrl}/storage/v1/object/orbitdesk-private-files/$storagePath")
            .header("apikey", cfg.supabaseAnonKey)
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .delete()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    throw IllegalStateException("ERR_STORAGE_DELETE_HTTP_${resp.code}")
                }
            }
        }
    }

    companion object {
        fun createDefault(configProvider: CloudBackendConfigProvider): SupabaseFileStorageBackendPort =
            SupabaseFileStorageBackendPort(configProvider = configProvider, client = defaultClient())

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
