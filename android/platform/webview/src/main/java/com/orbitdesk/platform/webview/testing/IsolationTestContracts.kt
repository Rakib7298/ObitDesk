package com.orbitdesk.platform.webview.testing

import java.util.UUID

/**
 * Unique per-run random test markers for cross-account WebView storage isolation assertions.
 */
data class IsolationMarkerSet(
    val identityLabel: String,
    val cookieMarker: String,
    val httpOnlyCookieMarker: String,
    val secureCookieMarker: String,
    val localStorageMarker: String,
    val sessionStorageMarker: String,
    val indexedDbMarker: String,
    val cacheStorageMarker: String,
    val httpCacheMarker: String,
) {
    companion object {
        fun generateRandom(identityLabel: String): IsolationMarkerSet {
            val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
            val prefix = identityLabel.lowercase().replace(Regex("[^a-z0-9]"), "-")
            return IsolationMarkerSet(
                identityLabel = identityLabel,
                cookieMarker = "$prefix-cookie-$nonce",
                httpOnlyCookieMarker = "$prefix-httponly-$nonce",
                secureCookieMarker = "$prefix-secure-$nonce",
                localStorageMarker = "$prefix-ls-$nonce",
                sessionStorageMarker = "$prefix-ss-$nonce",
                indexedDbMarker = "$prefix-idb-$nonce",
                cacheStorageMarker = "$prefix-cache-$nonce",
                httpCacheMarker = "$prefix-httpcache-$nonce",
            )
        }
    }
}

/**
 * Observed storage snapshot read from inside an isolated WebView profile + server HTTP echo.
 */
data class StorageProbeSnapshot(
    val accountId: String,
    val profileHandle: String,
    val documentCookie: String,
    val serverSeenCookieHeader: String,
    val localStorageValue: String?,
    val sessionStorageValue: String?,
    val indexedDbValue: String?,
    val cacheStorageValue: String?,
    val httpCacheValue: String? = null,
    val serviceWorkerSupported: Boolean,
    val serviceWorkerRegistered: Boolean,
    val serviceWorkerScopeMarker: String? = null,
)

/**
 * Structured outcome of automated cross-account isolation verification.
 */
data class WebSessionIsolationResult(
    val passed: Boolean,
    val failures: List<String>,
    val verifiedCategories: List<String>,
    val unverifiedLimitations: List<String>,
    val durationMs: Long,
)

/**
 * Automated security assertion evaluator guaranteeing ZERO foreign markers leak across profiles.
 */
object IsolationSecurityAssertions {
    fun assertNoCrossAccountLeakage(
        observerSnapshot: StorageProbeSnapshot,
        expectedOwnMarkers: IsolationMarkerSet,
        foreignMarkers: IsolationMarkerSet,
        foreignProfileHandle: String,
        requireHttpsStorage: Boolean = false,
    ): List<String> {
        val violations = mutableListOf<String>()

        if (observerSnapshot.profileHandle == foreignProfileHandle) {
            violations += "CRITICAL: Foreign profile handle attached to active account!"
        }
        if (observerSnapshot.documentCookie.contains(foreignMarkers.cookieMarker) ||
            observerSnapshot.documentCookie.contains(foreignMarkers.secureCookieMarker)
        ) {
            violations += "LEAK: Foreign JS-visible/Secure cookie detected in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.serverSeenCookieHeader.contains(foreignMarkers.cookieMarker) ||
            observerSnapshot.serverSeenCookieHeader.contains(foreignMarkers.httpOnlyCookieMarker) ||
            observerSnapshot.serverSeenCookieHeader.contains(foreignMarkers.secureCookieMarker)
        ) {
            violations += "LEAK: Foreign Cookie/HttpOnly/Secure header sent by ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.localStorageValue?.contains(foreignMarkers.localStorageMarker) == true) {
            violations += "LEAK: Foreign localStorage marker visible in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.sessionStorageValue?.contains(foreignMarkers.sessionStorageMarker) == true) {
            violations += "LEAK: Foreign sessionStorage marker visible in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.indexedDbValue?.contains(foreignMarkers.indexedDbMarker) == true) {
            violations += "LEAK: Foreign IndexedDB record visible in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.cacheStorageValue?.contains(foreignMarkers.cacheStorageMarker) == true) {
            violations += "LEAK: Foreign Cache Storage entry visible in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.httpCacheValue?.contains(foreignMarkers.httpCacheMarker) == true) {
            violations += "LEAK: Foreign HTTP cache response visible in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.serviceWorkerScopeMarker?.contains(foreignMarkers.identityLabel) == true) {
            violations += "LEAK: Foreign Service Worker marker visible in ${observerSnapshot.accountId}"
        }

        // Positive presence checks (ensure the profile actually persisted its OWN isolated data).
        if (!observerSnapshot.documentCookie.contains(expectedOwnMarkers.cookieMarker)) {
            violations += "MISSING: Own cookie marker not persisted in ${observerSnapshot.accountId}"
        }
        if (!observerSnapshot.serverSeenCookieHeader.contains(expectedOwnMarkers.httpOnlyCookieMarker)) {
            violations += "MISSING: Own HttpOnly cookie not echoed by server for ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.localStorageValue != expectedOwnMarkers.localStorageMarker) {
            violations += "MISSING: Own localStorage marker not persisted in ${observerSnapshot.accountId}"
        }
        if (observerSnapshot.indexedDbValue != expectedOwnMarkers.indexedDbMarker) {
            violations += "MISSING: Own IndexedDB marker not persisted in ${observerSnapshot.accountId}"
        }
        if (requireHttpsStorage) {
            if (!observerSnapshot.serverSeenCookieHeader.contains(expectedOwnMarkers.secureCookieMarker)) {
                violations += "MISSING: Own Secure cookie not echoed over HTTPS for ${observerSnapshot.accountId}"
            }
            if (observerSnapshot.cacheStorageValue != expectedOwnMarkers.cacheStorageMarker) {
                violations += "MISSING: Own Cache Storage marker not persisted over HTTPS in ${observerSnapshot.accountId}"
            }
        }

        return violations
    }
}
