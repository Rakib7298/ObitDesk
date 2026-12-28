package com.orbitdesk.platform.webview.session

import com.orbitdesk.platform.webview.security.WebSessionPolicy

/**
 * Authoritative M4 WebView session lifecycle states.
 */
enum class WebSessionState {
    UNAVAILABLE,
    CHECKING,
    SUPPORTED,
    INITIALIZING,
    READY,
    ACTIVE,
    SUSPENDED,
    REAUTH_REQUIRED,
    ERROR,
    DELETING,
    DELETED,
}

/**
 * Aggregated health of the multi-profile WebView isolation subsystem.
 */
enum class WebSessionHealth {
    HEALTHY,
    DEGRADED,
    RECOVERY_REQUIRED,
    UNAVAILABLE,
}

data class ActiveWebSession(
    val accountId: String,
    val profileHandle: String,
    val currentUrl: String?,
    val state: WebSessionState,
    val activatedAtMs: Long,
)

sealed interface WebSessionSwitchResult {
    data class Activated(
        val session: ActiveWebSession,
        val switchDurationMs: Long,
    ) : WebSessionSwitchResult

    data class Denied(
        val errorCode: String,
        val reason: String,
    ) : WebSessionSwitchResult
}

/**
 * Host abstraction over the live Android `WebView` container so all 10 steps of account switching,
 * profile-before-load invariants, renderer crashes, and teardown order are verified deterministically.
 */
interface WebSessionHostPort {
    val activeProfileHandle: String?

    suspend fun suspendActiveView(clearHistory: Boolean)
    suspend fun detachAndDestroyActiveView()

    /**
     * Create a fresh hardened WebView, attach `profileHandle` via `WebViewCompat.setProfile`,
     * verify `WebViewCompat.getProfile(view).name == profileHandle`, and ONLY THEN load `url`.
     */
    suspend fun attachProfileAndLoad(
        profileHandle: String,
        url: String,
        policy: WebSessionPolicy,
        onRendererCrash: (profileHandle: String, didCrash: Boolean) -> Unit,
        onSslRejected: (errorCode: Int) -> Unit,
        onPageLoaded: (loadDurationMs: Long) -> Unit,
    ): Result<String>
}
