package com.orbitdesk.platform.webview.security

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Security policy governing allowed origins and WebView hardening flags.
 */
data class WebSessionPolicy(
    val allowedHttpsHosts: Set<String>,
    val allowLoopbackHttpsForTest: Boolean = false,
    val allowLoopbackHttpForTest: Boolean = false,
    val javascriptEnabled: Boolean = true,
    val allowGeolocation: Boolean = false,
    val allowDebugging: Boolean = false,
    val clearHistoryOnSuspend: Boolean = true,
) {
    companion object {
        fun strictProduction(allowedHosts: Set<String>): WebSessionPolicy = WebSessionPolicy(
            allowedHttpsHosts = allowedHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet(),
            allowLoopbackHttpsForTest = false,
            allowLoopbackHttpForTest = false,
            javascriptEnabled = true,
            allowGeolocation = false,
            allowDebugging = false,
            clearHistoryOnSuspend = true,
        )
    }
}

sealed interface NavigationDecision {
    data class Allow(val normalizedOrigin: String) : NavigationDecision
    data class Deny(val reason: String) : NavigationDecision
}

/**
 * Validates every top-level URL before `loadUrl()` / redirects AND every subresource request in
 * `shouldInterceptRequest` (preventing localhost/private-IP SSRF, userinfo authority confusion,
 * backslash differentials, and dangerous schemes).
 */
object WebNavigationGuard {
    private val FORBIDDEN_SCHEMES = setOf("file", "content", "javascript", "data", "intent", "blob", "about", "chrome")

    fun evaluate(rawUrl: String, policy: WebSessionPolicy): NavigationDecision {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return NavigationDecision.Deny("Empty URL")
        if (containsUnsafeUrlChars(trimmed)) {
            return NavigationDecision.Deny("URL contains forbidden backslash or control characters")
        }

        val scheme = trimmed.substringBefore(":", missingDelimiterValue = "").lowercase()
        if (scheme.isEmpty() || scheme in FORBIDDEN_SCHEMES) {
            return NavigationDecision.Deny("Forbidden URL scheme: $scheme")
        }

        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull()
            ?: return NavigationDecision.Deny("Malformed URL")
        if (!parsed.rawUserInfo.isNullOrEmpty()) {
            return NavigationDecision.Deny("Embedded URL credentials/userinfo are prohibited")
        }
        val host = parsed.host?.lowercase()?.trimEnd('.')
            ?: return NavigationDecision.Deny("URL missing host")

        val isLoopback = isLoopbackHost(host)
        when (scheme) {
            "https" -> {
                if (isLoopback && policy.allowLoopbackHttpsForTest) {
                    return NavigationDecision.Allow("https://$host")
                }
                if (isLoopback || isPrivateOrLinkLocalHost(host)) {
                    return NavigationDecision.Deny("Loopback and private network hosts are prohibited")
                }
                if (hostAllowed(host, policy.allowedHttpsHosts)) {
                    return NavigationDecision.Allow("https://$host")
                }
                return NavigationDecision.Deny("Host '$host' is not in the account's allowed host list")
            }

            "http" -> {
                if (isLoopback && policy.allowLoopbackHttpForTest) {
                    return NavigationDecision.Allow("http://$host")
                }
                return NavigationDecision.Deny("Cleartext HTTP is prohibited outside explicit loopback test mode")
            }

            else -> return NavigationDecision.Deny("Unsupported URL scheme: $scheme")
        }
    }

    /**
     * Subresource guard for `WebViewClient.shouldInterceptRequest`.
     * Blocks `file://`, `content://`, cleartext `http://`, and loopback/private-IP SSRF probes
     * (critical because `network_security_config.xml` permits loopback sockets for future local proxy).
     */
    fun evaluateSubresource(rawUrl: String, policy: WebSessionPolicy): NavigationDecision {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return NavigationDecision.Deny("Empty subresource URL")
        if (containsUnsafeUrlChars(trimmed)) {
            return NavigationDecision.Deny("Subresource URL contains forbidden characters")
        }

        val scheme = trimmed.substringBefore(":", missingDelimiterValue = "").lowercase()
        if (scheme == "data" || scheme == "blob") {
            // Standard inline assets (data:image/..., blob:https://...) inside an already-verified document.
            return NavigationDecision.Allow(scheme)
        }
        if (scheme.isEmpty() || scheme in FORBIDDEN_SCHEMES) {
            return NavigationDecision.Deny("Forbidden subresource scheme: $scheme")
        }

        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull()
            ?: return NavigationDecision.Deny("Malformed subresource URL")
        if (!parsed.rawUserInfo.isNullOrEmpty()) {
            return NavigationDecision.Deny("Subresource URL userinfo is prohibited")
        }
        val host = parsed.host?.lowercase()?.trimEnd('.')
            ?: return NavigationDecision.Deny("Subresource URL missing host")

        val isLoopback = isLoopbackHost(host)
        val isPrivate = isPrivateOrLinkLocalHost(host)

        return when (scheme) {
            "https" -> {
                if (isLoopback) {
                    if (policy.allowLoopbackHttpsForTest) {
                        NavigationDecision.Allow("https://$host")
                    } else {
                        NavigationDecision.Deny("Loopback subresource SSRF blocked")
                    }
                } else if (isPrivate) {
                    NavigationDecision.Deny("Private/link-local subresource SSRF blocked")
                } else {
                    NavigationDecision.Allow("https://$host")
                }
            }

            "http" -> {
                if (isLoopback && policy.allowLoopbackHttpForTest) {
                    NavigationDecision.Allow("http://$host")
                } else {
                    NavigationDecision.Deny("Cleartext HTTP subresource blocked")
                }
            }

            else -> NavigationDecision.Deny("Unsupported subresource scheme: $scheme")
        }
    }

    fun evaluateAndroidUri(uri: Uri?, policy: WebSessionPolicy): NavigationDecision {
        if (uri == null) return NavigationDecision.Deny("Null URI")
        return evaluate(uri.toString(), policy)
    }

    fun evaluateSubresourceAndroidUri(uri: Uri?, policy: WebSessionPolicy): NavigationDecision {
        if (uri == null) return NavigationDecision.Deny("Null subresource URI")
        return evaluateSubresource(uri.toString(), policy)
    }

    private fun containsUnsafeUrlChars(url: String): Boolean =
        url.any { ch -> ch == '\\' || ch.code < 0x20 || ch.code == 0x7F }

    private fun isLoopbackHost(host: String): Boolean {
        val clean = host.trim('[', ']')
        if (clean == "localhost" || clean.endsWith(".localhost") || clean == "::1" || clean == "0.0.0.0") {
            return true
        }
        return clean.startsWith("127.")
    }

    private fun isPrivateOrLinkLocalHost(host: String): Boolean {
        val clean = host.trim('[', ']')
        if (clean.startsWith("10.") || clean.startsWith("169.254.") || clean.startsWith("192.168.")) {
            return true
        }
        if (clean.startsWith("fe80:") || clean.startsWith("fc") || clean.startsWith("fd")) {
            return true
        }
        if (clean.startsWith("172.")) {
            val second = clean.split('.').getOrNull(1)?.toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        return false
    }

    private fun hostAllowed(host: String, allowedHosts: Set<String>): Boolean {
        if (allowedHosts.isEmpty()) return false
        return allowedHosts.any { allowed ->
            val clean = allowed.lowercase().trimStart('.')
            clean.isNotEmpty() && clean != "*" && (host == clean || host.endsWith(".$clean"))
        }
    }
}

/**
 * Applies hardened security settings to every isolated OrbitDesk WebView.
 * Strictly forces `setWebContentsDebuggingEnabled(false)` on non-debuggable (release) builds.
 */
object StrictWebViewConfigurator {
    fun resolveDebuggingEnabled(isAppDebuggable: Boolean, policy: WebSessionPolicy): Boolean =
        isAppDebuggable && policy.allowDebugging

    @SuppressLint("SetJavaScriptEnabled")
    fun apply(webView: WebView, policy: WebSessionPolicy) {
        val isAppDebuggable =
            (webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        WebView.setWebContentsDebuggingEnabled(resolveDebuggingEnabled(isAppDebuggable, policy))

        webView.settings.apply {
            javaScriptEnabled = policy.javascriptEnabled
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            saveFormData = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(policy.allowGeolocation)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
    }
}

/**
 * Least-privilege `WebChromeClient` explicitly denying sensitive browser permissions, popups,
 * and untrusted JS dialog spoofing.
 */
class HardenedWebChromeClient(
    private val policy: WebSessionPolicy,
) : WebChromeClient() {
    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?,
    ) {
        callback?.invoke(origin, policy.allowGeolocation, false)
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        request?.deny()
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?,
    ): Boolean = false

    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
        result?.cancel()
        return true
    }

    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
        result?.cancel()
        return true
    }

    override fun onJsPrompt(
        view: WebView?,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult?,
    ): Boolean {
        result?.cancel()
        return true
    }
}

/**
 * Fail-closed TLS error policy: NEVER automatically proceeds on SSL/TLS errors.
 */
object SslFailClosedHandler {
    fun handleSslError(
        handler: SslErrorHandler,
        error: SslError?,
        onRejected: (errorCode: Int) -> Unit,
    ) {
        handler.cancel()
        onRejected(error?.primaryError ?: -1)
    }
}
