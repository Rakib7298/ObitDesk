package com.orbitdesk.core.common

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBackendConfigValidatorTest {

    private fun fakeJwtWithRole(role: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val payload = enc.encodeToString("""{"iss":"supabase","role":"$role","exp":9999999999}""".toByteArray())
        return "$header.$payload.sig_placeholder"
    }

    @Test
    fun strictlyBlocksServiceRoleKeysCleartextHttpAndCleartextWs() {
        val serviceRoleJwt = fakeJwtWithRole("service_role")
        val blockedJwt = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "https://demo.supabase.co",
            rawAnonKey = serviceRoleJwt,
        )
        assertTrue(blockedJwt.isFailure)
        assertEquals("ERR_PRIVILEGED_SERVICE_ROLE_KEY_BLOCKED", blockedJwt.exceptionOrNull()?.message)

        val blockedSecretPrefix = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "https://demo.supabase.co",
            rawAnonKey = "sb_secret_0123456789abcdef0123456789",
        )
        assertEquals("ERR_PRIVILEGED_SERVICE_ROLE_KEY_BLOCKED", blockedSecretPrefix.exceptionOrNull()?.message)

        val blockedHttp = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "http://demo.supabase.co",
            rawAnonKey = fakeJwtWithRole("anon"),
        )
        assertEquals("ERR_SUPABASE_URL_MUST_BE_HTTPS", blockedHttp.exceptionOrNull()?.message)

        val blockedWs = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "https://demo.supabase.co",
            rawAnonKey = fakeJwtWithRole("anon"),
            rawLiveKitWsUrl = "ws://livekit.example.com",
        )
        assertEquals("ERR_LIVEKIT_URL_MUST_BE_WSS", blockedWs.exceptionOrNull()?.message)
    }

    @Test
    fun acceptsValidHttpsSupabaseAnonKeyAndWssLiveKitUrlWithRedactedSummary() {
        val anonKey = fakeJwtWithRole("anon")
        val ok = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "https://myproj.supabase.co/",
            rawAnonKey = anonKey,
            rawLiveKitWsUrl = "wss://myproj.livekit.cloud/",
        ).getOrThrow()

        assertTrue(ok.isSupabaseConfigured)
        assertTrue(ok.isLiveKitConfigured)
        assertEquals("https://myproj.supabase.co", ok.supabaseUrl)
        assertEquals("wss://myproj.livekit.cloud", ok.liveKitWsUrl)

        val summary = ok.redactedSummary()
        assertTrue(summary.contains("myproj.supabase.co"))
        assertTrue(summary.contains("myproj.livekit.cloud"))
        assertFalse("Redacted summary must NEVER contain raw anon key", summary.contains(anonKey))
        assertEquals(anonKey, ok.authorizationBearerOrNull())

        // New 2027 Supabase `sb_publishable_...` key MUST NOT be sent as Authorization: Bearer
        val publishableCfg = CloudBackendConfigValidator.validateAndNormalize(
            rawSupabaseUrl = "https://myproj.supabase.co",
            rawAnonKey = "sb_publishable_1234567890abcdef1234567890",
        ).getOrThrow()
        assertTrue(publishableCfg.isSupabaseConfigured)
        assertEquals(null, publishableCfg.authorizationBearerOrNull())
    }
}
