package com.orbitdesk.platform.webview.session

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.orbitdesk.platform.webview.profile.OpaqueProfileHandle
import com.orbitdesk.platform.webview.security.HardenedWebChromeClient
import com.orbitdesk.platform.webview.security.NavigationDecision
import com.orbitdesk.platform.webview.security.SslFailClosedHandler
import com.orbitdesk.platform.webview.security.StrictWebViewConfigurator
import com.orbitdesk.platform.webview.security.WebNavigationGuard
import com.orbitdesk.platform.webview.security.WebSessionPolicy
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production Android `WebView` host enforcing strict single-profile binding, subresource SSRF
 * defense, hardened `WebChromeClient`, and zero Activity leaks (`WeakReference` container).
 */
class IsolatedWebViewHost(
    applicationContext: Context,
) : WebSessionHostPort {

    private val appContext: Context = applicationContext.applicationContext
    private var currentWebView: WebView? = null
    private var boundContainerRef: WeakReference<ViewGroup>? = null
    private val hostGeneration = AtomicLong(0L)

    @Volatile
    override var activeProfileHandle: String? = null
        private set

    fun bindContainer(container: ViewGroup?) {
        boundContainerRef = container?.let { WeakReference(it) }
        val wv = currentWebView ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        container?.addView(
            wv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    /**
     * Detaches any attached WebView from the Activity container and releases the weak reference
     * safely on `Activity.onDestroy` / configuration changes (prevents Activity leaks, RT-009).
     */
    fun unbindContainer(container: ViewGroup? = null) {
        val currentBound = boundContainerRef?.get()
        if (container == null || currentBound === container) {
            boundContainerRef = null
        }
        val wv = currentWebView ?: return
        val parent = wv.parent as? ViewGroup
        if (container == null || parent === container) {
            parent?.removeView(wv)
        }
    }

    fun currentWebViewOrNull(): WebView? = currentWebView

    override suspend fun suspendActiveView(clearHistory: Boolean) = withContext(Dispatchers.Main) {
        val wv = currentWebView ?: return@withContext
        runCatching {
            wv.stopLoading()
            wv.onPause()
            if (clearHistory) {
                wv.clearHistory()
            }
        }
        Unit
    }

    override suspend fun detachAndDestroyActiveView() = withContext(Dispatchers.Main) {
        hostGeneration.incrementAndGet()
        val wv = currentWebView
        currentWebView = null
        activeProfileHandle = null
        if (wv != null) {
            runCatching {
                wv.stopLoading()
                wv.onPause()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
            }
        }
        Unit
    }

    override suspend fun attachProfileAndLoad(
        profileHandle: String,
        url: String,
        policy: WebSessionPolicy,
        onRendererCrash: (profileHandle: String, didCrash: Boolean) -> Unit,
        onSslRejected: (errorCode: Int) -> Unit,
        onPageLoaded: (loadDurationMs: Long) -> Unit,
    ): Result<String> = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return@withContext Result.failure(UnsupportedOperationException("ERR_MULTI_PROFILE_UNSUPPORTED"))
        }

        if (!OpaqueProfileHandle.isValid(profileHandle)) {
            return@withContext Result.failure(IllegalArgumentException("ERR_INVALID_PROFILE_HANDLE"))
        }

        val navDecision = WebNavigationGuard.evaluate(url, policy)
        if (navDecision is NavigationDecision.Deny) {
            return@withContext Result.failure(SecurityException("ERR_NAVIGATION_DENIED"))
        }

        // Guarantee previous WebView is torn down before constructing destination WebView.
        detachAndDestroyActiveView()
        val myGeneration = hostGeneration.incrementAndGet()

        val webView = try {
            WebView(MutableContextWrapper(appContext))
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException("ERR_WEBVIEW_CREATE_FAILED", t))
        }

        try {
            StrictWebViewConfigurator.apply(webView, policy)

            // CRITICAL INVARIANT: Bind profile BEFORE any loadUrl / JS / storage call.
            WebViewCompat.setProfile(webView, profileHandle)
            val attachedProfile = WebViewCompat.getProfile(webView)
            val attachedName = attachedProfile.name
            if (attachedName != profileHandle) {
                webView.destroy()
                return@withContext Result.failure(SecurityException("ERR_PROFILE_BIND_MISMATCH"))
            }

            // Configure profile-scoped cookies strictly (accept cookies on profile only; block 3P cookies).
            attachedProfile.cookieManager.setAcceptCookie(true)
            attachedProfile.cookieManager.setAcceptThirdPartyCookies(webView, false)

            webView.webChromeClient = HardenedWebChromeClient(policy)

            var pageLoadStartedAt = System.currentTimeMillis()
            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val decision = WebNavigationGuard.evaluateAndroidUri(request.url, policy)
                    return decision is NavigationDecision.Deny
                }

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    val decision = WebNavigationGuard.evaluateSubresourceAndroidUri(request.url, policy)
                    if (decision is NavigationDecision.Deny) {
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Forbidden",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, startedUrl, favicon)
                    pageLoadStartedAt = System.currentTimeMillis()
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError?) {
                    SslFailClosedHandler.handleSslError(handler, error) { code ->
                        if (hostGeneration.get() == myGeneration) {
                            onSslRejected(code)
                        }
                    }
                }

                override fun onPageFinished(view: WebView, loadedUrl: String?) {
                    super.onPageFinished(view, loadedUrl)
                    if (hostGeneration.get() == myGeneration) {
                        val elapsed = (System.currentTimeMillis() - pageLoadStartedAt).coerceAtLeast(0L)
                        onPageLoaded(elapsed)
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        detail?.didCrash() ?: true
                    } else {
                        true
                    }
                    if (currentWebView === view) {
                        currentWebView = null
                        activeProfileHandle = null
                    }
                    runCatching {
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.destroy()
                    }
                    if (hostGeneration.get() == myGeneration) {
                        onRendererCrash(profileHandle, didCrash)
                    }
                    return true
                }
            }

            currentWebView = webView
            activeProfileHandle = profileHandle
            boundContainerRef?.get()?.let { container ->
                container.removeAllViews()
                container.addView(
                    webView,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }

            // Load URL ONLY AFTER profile attachment + verification passed.
            webView.loadUrl(url)
            Result.success(attachedName)
        } catch (t: Throwable) {
            runCatching { webView.destroy() }
            currentWebView = null
            activeProfileHandle = null
            Result.failure(t)
        }
    }
}
