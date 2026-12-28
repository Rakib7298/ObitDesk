package com.orbitdesk.feature.providers.adapter

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

data class HttpResponsePayload(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, String>,
)

sealed interface SseTransportEvent {
    data class Event(val eventType: String?, val data: String) : SseTransportEvent
    data object Closed : SseTransportEvent
    data class HttpError(val statusCode: Int, val body: String, val retryAfterMs: Long?) : SseTransportEvent
    data class NetworkError(val detail: String) : SseTransportEvent
}

/**
 * Clean HTTP/SSE transport seam honoring Android TLS & `network_security_config.xml` in M5,
 * testable deterministically on JVM, and replaceable by per-account Rust proxy transport in M9.
 */
interface AiHttpTransport {
    suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long = 20_000L,
    ): HttpResponsePayload

    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Long = 45_000L,
    ): HttpResponsePayload

    fun postJsonSse(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Long = 60_000L,
    ): Flow<SseTransportEvent>
}

/**
 * Validates provider API URLs before dispatch (strict HTTPS by default; rejects embedded userinfo,
 * backslashes, and dangerous schemes; permits loopback HTTP only when explicitly configured for tests).
 */
object ProviderEndpointValidator {
    fun validate(url: String, allowLoopbackForTest: Boolean = false): Result<String> {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Endpoint URL is blank"))
        if (trimmed.any { it == '\\' || it.code < 0x20 || it.code == 0x7F }) {
            return Result.failure(IllegalArgumentException("Endpoint URL contains forbidden characters"))
        }
        val parsed = runCatching { URI(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Malformed endpoint URL"))
        if (!parsed.rawUserInfo.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("Embedded URL credentials are prohibited"))
        }
        val scheme = parsed.scheme?.lowercase().orEmpty()
        val host = parsed.host?.lowercase()?.trimEnd('.').orEmpty()
        if (host.isEmpty()) return Result.failure(IllegalArgumentException("Endpoint URL missing host"))
        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1" || host.startsWith("127.")
        return when (scheme) {
            "https" -> {
                if (isLoopback && !allowLoopbackForTest) {
                    Result.failure(IllegalArgumentException("Loopback endpoints require explicit local/test opt-in"))
                } else {
                    Result.success(trimmed)
                }
            }
            "http" -> {
                if (isLoopback && allowLoopbackForTest) {
                    Result.success(trimmed)
                } else {
                    Result.failure(IllegalArgumentException("Cleartext HTTP endpoints are prohibited; use HTTPS"))
                }
            }
            else -> Result.failure(IllegalArgumentException("Unsupported URL scheme: $scheme"))
        }
    }

    fun parseRetryAfterMs(headers: Map<String, String>): Long? {
        val raw = headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value
            ?.trim() ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return (seconds.coerceIn(1L, 300L)) * 1_000L
    }
}

class OkHttpAiHttpTransport(
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    private val allowLoopbackForTest: Boolean = false,
) : AiHttpTransport {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
    ): HttpResponsePayload = withContext(Dispatchers.IO) {
        ProviderEndpointValidator.validate(url, allowLoopbackForTest).getOrThrow()
        val client = baseClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        client.newCall(reqBuilder.build()).execute().use { response ->
            val hdrs = response.headers.names().associateWith { name -> response.header(name).orEmpty() }
            HttpResponsePayload(
                statusCode = response.code,
                body = response.body?.string().orEmpty(),
                headers = hdrs,
            )
        }
    }

    override suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Long,
    ): HttpResponsePayload = withContext(Dispatchers.IO) {
        ProviderEndpointValidator.validate(url, allowLoopbackForTest).getOrThrow()
        val client = baseClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(jsonMediaType))
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        client.newCall(reqBuilder.build()).execute().use { response ->
            val hdrs = response.headers.names().associateWith { name -> response.header(name).orEmpty() }
            HttpResponsePayload(
                statusCode = response.code,
                body = response.body?.string().orEmpty(),
                headers = hdrs,
            )
        }
    }

    override fun postJsonSse(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        timeoutMs: Long,
    ): Flow<SseTransportEvent> = callbackFlow {
        val validUrl = ProviderEndpointValidator.validate(url, allowLoopbackForTest).getOrElse { err ->
            trySend(SseTransportEvent.NetworkError(err.message ?: "Invalid URL"))
            close()
            return@callbackFlow
        }
        val client = baseClient.newBuilder()
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(validUrl)
            .header("Accept", "text/event-stream")
            .post(jsonBody.toRequestBody(jsonMediaType))
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                trySend(SseTransportEvent.Event(type, data))
            }

            override fun onClosed(eventSource: EventSource) {
                trySend(SseTransportEvent.Closed)
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (response != null && !response.isSuccessful) {
                    val hdrs = response.headers.names().associateWith { n -> response.header(n).orEmpty() }
                    val retryAfter = ProviderEndpointValidator.parseRetryAfterMs(hdrs)
                    val body = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    trySend(SseTransportEvent.HttpError(response.code, body, retryAfter))
                } else {
                    val msg = if (t is IOException) t.message ?: "Stream IO failure" else t?.message ?: "Stream failure"
                    trySend(SseTransportEvent.NetworkError(msg))
                }
                close()
            }
        }

        val eventSource = EventSources.createFactory(client).newEventSource(reqBuilder.build(), listener)
        awaitClose { eventSource.cancel() }
    }.flowOn(Dispatchers.IO)

    companion object {
        fun createDefault(allowLoopbackForTest: Boolean = false): AiHttpTransport =
            OkHttpAiHttpTransport(allowLoopbackForTest = allowLoopbackForTest)
    }
}
