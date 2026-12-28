package com.orbitdesk.platform.webview.diagnostics

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.platform.webview.capability.WebCapabilityStatus
import com.orbitdesk.platform.webview.session.WebSessionHealth
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * All 11 mandatory redacted diagnostic events required for M4 session isolation observability.
 */
enum class WebSessionDiagnosticEvent {
    PROFILE_CREATED,
    PROFILE_INITIALIZATION_FAILED,
    PROFILE_ACTIVATED,
    PROFILE_SUSPENDED,
    PROFILE_DELETED,
    PROFILE_OWNERSHIP_VALIDATION_FAILED,
    SESSION_SWITCH_STARTED,
    SESSION_SWITCH_COMPLETED,
    SESSION_SWITCH_FAILED,
    CAPABILITY_UNAVAILABLE,
    ISOLATION_TEST_FAILED,
}

data class RedactedSessionLogEntry(
    val event: WebSessionDiagnosticEvent,
    val severity: String,
    val redactedSummary: String,
    val timestampMs: Long,
)

data class WebSessionPerfMetrics(
    val lastProfileCreateMs: Long? = null,
    val lastSwitchMs: Long? = null,
    val lastPageLoadMs: Long? = null,
)

data class WebSessionDiagnosticsSnapshot(
    val capabilityStatus: WebCapabilityStatus = WebCapabilityStatus.UNKNOWN,
    val capabilityExplanation: String = "Not evaluated yet",
    val webViewProviderPackage: String? = null,
    val webViewProviderVersion: String? = null,
    val redactedActiveAccountId: String = "none",
    val redactedActiveProfileHandle: String = "none",
    val sessionHealth: WebSessionHealth = WebSessionHealth.UNAVAILABLE,
    val lastIsolationVerifiedAtMs: Long? = null,
    val lastErrorCode: String? = null,
    val managedProfileCount: Int = 0,
    val orphanProfileCount: Int = 0,
    val perfMetrics: WebSessionPerfMetrics = WebSessionPerfMetrics(),
    val recentEvents: List<RedactedSessionLogEntry> = emptyList(),
)

private val SAFE_ERROR_CODE_REGEX = Regex("^[A-Z0-9_]{3,64}$")

/**
 * Normalizes any error identifier to a static, non-sensitive code token so raw URLs,
 * profile handles, or exception payloads can never enter `last_error_code`.
 */
fun sanitizeErrorCode(raw: String?): String? {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val prefix = clean.substringBefore(':').trim().uppercase()
    return if (SAFE_ERROR_CODE_REGEX.matches(prefix)) {
        prefix
    } else {
        "ERR_SESSION_INTERNAL"
    }
}

/**
 * Redacts arbitrary identifiers into short, non-reversible opaque tags (`prefix…suffix`).
 * Never reveals emails, tokens, or full UUIDs in UI/log streams.
 */
fun redactOpaqueIdentifier(raw: String?): String {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return "none"
    if (clean.contains("@") || clean.contains("=") || clean.contains("://")) {
        return "[REDACTED_ID]"
    }
    return if (clean.length <= 8) {
        "${clean.take(2)}…${clean.takeLast(2)}"
    } else {
        "${clean.take(6)}…${clean.takeLast(4)}"
    }
}

/**
 * Centralized redacted audit logger for all M4 session lifecycle events.
 * Routes every message through Rust `orbit-diagnostics` secret redaction AND full Kotlin
 * defense-in-depth scrubbing (ensuring full parity even if the native bridge is unavailable).
 */
class WebSessionAuditLogger(
    private val rustBridge: RustBridgeClient?,
    private val auditEventDao: AuditEventDao?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _recentEntries = MutableStateFlow<List<RedactedSessionLogEntry>>(emptyList())
    val recentEntries: StateFlow<List<RedactedSessionLogEntry>> = _recentEntries.asStateFlow()

    suspend fun record(
        event: WebSessionDiagnosticEvent,
        summary: String,
        severity: String = defaultSeverity(event),
    ): RedactedSessionLogEntry {
        val scrubbed = scrub(summary)
        val now = clockMs()
        val entry = RedactedSessionLogEntry(
            event = event,
            severity = severity,
            redactedSummary = scrubbed,
            timestampMs = now,
        )
        _recentEntries.value = (listOf(entry) + _recentEntries.value).take(MAX_RECENT_EVENTS)
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = event.name,
                severity = severity,
                redactedSummary = scrubbed,
                actorScope = "platform.webview",
                createdAtMs = now,
            ),
        )
        return entry
    }

    private fun scrub(raw: String): String {
        val rustScrubbed = rustBridge?.redactDiagnosticText(raw)
        val base = if (rustScrubbed != null &&
            rustScrubbed != "[BRIDGE_UNAVAILABLE_REDACTED]" &&
            rustScrubbed != "[BRIDGE_ERROR_REDACTED]"
        ) {
            rustScrubbed
        } else {
            raw
        }
        // Full defense-in-depth Kotlin scrub mirroring Rust rules + fragments + raw opaque handles.
        return base
            .replace(URL_CREDENTIALS_REGEX, "$1[REDACTED]@")
            .replace(SENSITIVE_HEADER_REGEX, "$1: [REDACTED]")
            .replace(BEARER_TOKEN_REGEX, "Bearer [REDACTED]")
            .replace(KNOWN_TOKEN_PREFIX_REGEX, "[REDACTED]")
            .replace(URL_QUERY_REGEX, "?[REDACTED_QUERY]")
            .replace(URL_FRAGMENT_REGEX, "#[REDACTED_FRAGMENT]")
            .replace(INLINE_KV_SECRET_REGEX, "$1=[REDACTED]")
            .replace(RAW_OPAQUE_HANDLE_REGEX) { match -> redactOpaqueIdentifier(match.value) }
    }

    private fun defaultSeverity(event: WebSessionDiagnosticEvent): String =
        when (event) {
            WebSessionDiagnosticEvent.PROFILE_INITIALIZATION_FAILED,
            WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED,
            WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
            WebSessionDiagnosticEvent.ISOLATION_TEST_FAILED,
            -> "error"

            WebSessionDiagnosticEvent.CAPABILITY_UNAVAILABLE -> "warn"

            else -> "info"
        }

    companion object {
        private const val MAX_RECENT_EVENTS = 50
        private val URL_CREDENTIALS_REGEX = Regex("([a-zA-Z][a-zA-Z0-9+.-]*://)[^\\s/@\"']+@")
        private val SENSITIVE_HEADER_REGEX =
            Regex("(?i)(cookie|set-cookie|authorization|x-api-key|proxy-authorization)\\s*:\\s*[^\\n]+")
        private val BEARER_TOKEN_REGEX = Regex("(?i)bearer\\s+[A-Za-z0-9._\\-+/=]+")
        private val KNOWN_TOKEN_PREFIX_REGEX =
            Regex("(?:sk-proj-|sk-ant-|sk-|AIza|xai-|pplx-)[A-Za-z0-9_\\-.]{12,}")
        private val URL_QUERY_REGEX = Regex("\\?[^\\s#\"')\\]]+")
        private val URL_FRAGMENT_REGEX = Regex("#[^\\s\"')\\]]+")
        private val INLINE_KV_SECRET_REGEX =
            Regex("(?i)\\b(access_token|id_token|refresh_token|api_key|password|passwd|secret|session|token|sid)=[^\\s&;,\"')\\]]+")
        private val RAW_OPAQUE_HANDLE_REGEX = Regex("\\bodp_[0-9a-f]{32}\\b")
    }
}
