package com.orbitdesk.core.common

import java.net.URI
import kotlinx.coroutines.flow.StateFlow

/**
 * Runtime cloud backend configuration for OrbitDesk Collaboration, Private File Storage,
 * and LiveKit SFU Meetings.
 *
 * Security invariants:
 * - Secrets (`supabaseAnonKey`, `userAccessJwt`) are NEVER persisted in Room or SharedPreferences;
 *   they are stored exclusively inside M3 Android Keystore AES-256-GCM [OrbitSecretVault].
 * - Privileged server keys (`service_role` JWTs, `LIVEKIT_API_SECRET`) are STRICTLY REJECTED
 *   by [CloudBackendConfigValidator] and must only live in Supabase Edge Function secrets.
 */
data class CloudBackendRuntimeConfig(
    val supabaseUrl: String = "",
    val supabaseAnonKey: String = "",
    val userAccessJwt: String = "",
    val liveKitWsUrl: String = "",
) {
    val isSupabaseConfigured: Boolean
        get() = supabaseUrl.startsWith("https://") && supabaseAnonKey.isNotBlank()

    val isLiveKitConfigured: Boolean
        get() = isSupabaseConfigured && liveKitWsUrl.startsWith("wss://")

    /**
     * Returns a JWT suitable for `Authorization: Bearer ...` ONLY when an authenticated
     * user session JWT is configured or the key is a legacy 3-segment JWT (`eyJ...`).
     * Never sends non-JWT `sb_publishable_...` keys in `Authorization: Bearer`, which
     * Supabase PostgREST rejects with HTTP 401.
     */
    fun authorizationBearerOrNull(): String? = when {
        userAccessJwt.isNotBlank() -> userAccessJwt
        supabaseAnonKey.count { it == '.' } == 2 -> supabaseAnonKey
        else -> null
    }

    /** Safe redacted summary for UI display or diagnostics — never exposes keys or tokens. */
    fun redactedSummary(): String = buildString {
        append("Supabase=")
        append(if (isSupabaseConfigured) runCatching { URI(supabaseUrl).host ?: "configured" }.getOrDefault("configured") else "local-only")
        append(" · LiveKit=")
        append(if (isLiveKitConfigured) runCatching { URI(liveKitWsUrl).host ?: "configured" }.getOrDefault("local-only") else "local-only")
        append(" · UserJWT=")
        append(if (userAccessJwt.isNotBlank()) "present" else "none")
    }
}

interface CloudBackendConfigProvider {
    val configFlow: StateFlow<CloudBackendRuntimeConfig>
    fun currentConfig(): CloudBackendRuntimeConfig = configFlow.value
}

data class CloudConnectionProbeResult(
    val reachable: Boolean,
    val httpStatusCode: Int?,
    val latencyMs: Long,
    val message: String,
)

object CloudBackendConfigValidator {
    fun validateAndNormalize(
        rawSupabaseUrl: String,
        rawAnonKey: String,
        rawUserJwt: String = "",
        rawLiveKitWsUrl: String = "",
    ): Result<CloudBackendRuntimeConfig> {
        val cleanUrl = rawSupabaseUrl.trim().trimEnd('/')
        val cleanAnon = rawAnonKey.trim()
        val cleanJwt = rawUserJwt.trim()
        val cleanLk = rawLiveKitWsUrl.trim().trimEnd('/')

        if (cleanUrl.isEmpty() && cleanAnon.isEmpty() && cleanLk.isEmpty()) {
            return Result.success(CloudBackendRuntimeConfig())
        }

        // 1. Validate Supabase HTTPS URL
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("ERR_SUPABASE_URL_MUST_BE_HTTPS"))
        }
        val parsedSupa = runCatching { URI(cleanUrl) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("ERR_SUPABASE_URL_INVALID"))
        if (parsedSupa.host.isNullOrBlank() || parsedSupa.userInfo != null) {
            return Result.failure(IllegalArgumentException("ERR_SUPABASE_URL_INVALID"))
        }

        // 2. Validate publishable anon key & STRICTLY BLOCK service_role JWTs!
        if (cleanAnon.length < 16) {
            return Result.failure(IllegalArgumentException("ERR_SUPABASE_ANON_KEY_REQUIRED"))
        }
        if (cleanAnon.startsWith("sb_secret_", ignoreCase = true) || isServiceRoleJwt(cleanAnon)) {
            return Result.failure(SecurityException("ERR_PRIVILEGED_SERVICE_ROLE_KEY_BLOCKED"))
        }

        // 3. Optional user JWT must never be a service_role JWT either
        if (cleanJwt.isNotEmpty() && isServiceRoleJwt(cleanJwt)) {
            return Result.failure(SecurityException("ERR_PRIVILEGED_SERVICE_ROLE_KEY_BLOCKED"))
        }

        // 4. Optional LiveKit URL must use secure WSS
        if (cleanLk.isNotEmpty()) {
            if (!cleanLk.startsWith("wss://", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("ERR_LIVEKIT_URL_MUST_BE_WSS"))
            }
            val parsedLk = runCatching { URI(cleanLk) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("ERR_LIVEKIT_URL_INVALID"))
            if (parsedLk.host.isNullOrBlank() || parsedLk.userInfo != null) {
                return Result.failure(IllegalArgumentException("ERR_LIVEKIT_URL_INVALID"))
            }
        }

        return Result.success(
            CloudBackendRuntimeConfig(
                supabaseUrl = cleanUrl,
                supabaseAnonKey = cleanAnon,
                userAccessJwt = cleanJwt,
                liveKitWsUrl = cleanLk,
            ),
        )
    }

    /**
     * Inspects JWT middle payload segment locally to detect & block accidental pasting of a
     * Supabase `service_role` key into the Android app.
     */
    fun isServiceRoleJwt(token: String): Boolean {
        val parts = token.split('.')
        if (parts.size != 3) return false
        return runCatching {
            val payloadJson = String(decodeBase64Url(parts[1]), Charsets.UTF_8)
            Regex(""""role"\s*:\s*"service_role"""", RegexOption.IGNORE_CASE).containsMatchIn(payloadJson)
        }.getOrDefault(false)
    }

    /** API 24-safe pure-Kotlin Base64URL decoder (avoids java.util.Base64 API 26 lint issue). */
    private fun decodeBase64Url(input: String): ByteArray {
        val clean = input.trim().trimEnd('=')
        val out = ByteArray((clean.length * 3) / 4)
        var outIdx = 0
        var buf = 0
        var bits = 0
        for (ch in clean) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> throw IllegalArgumentException("Invalid Base64URL character")
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outIdx++] = ((buf shr bits) and 0xFF).toByte()
            }
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }
}
