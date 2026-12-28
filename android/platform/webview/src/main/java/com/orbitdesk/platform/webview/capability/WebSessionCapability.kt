package com.orbitdesk.platform.webview.capability

import android.content.Context
import android.content.pm.PackageInfo
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Truthful runtime capability states for Android WebView MULTI_PROFILE isolation.
 * Unsupported devices MUST fail closed and never report [SUPPORTED].
 */
enum class WebCapabilityStatus {
    SUPPORTED,
    UNSUPPORTED,
    PROVIDER_OUTDATED,
    API_MISSING,
    INITIALIZATION_FAILED,
    UNKNOWN,
}

data class WebSessionCapability(
    val status: WebCapabilityStatus,
    val providerPackage: String?,
    val providerVersionName: String?,
    val providerMajorVersion: Int?,
    val multiProfileFeatureSupported: Boolean,
    val deleteBrowsingDataSupported: Boolean,
    val httpCacheManagerSupported: Boolean,
    val serviceWorkerSupported: Boolean,
    val checkedAtMs: Long,
    val explanation: String,
) {
    val webSessionsAllowed: Boolean
        get() = status == WebCapabilityStatus.SUPPORTED && multiProfileFeatureSupported
}

interface WebViewCapabilityDetector {
    suspend fun detect(forceRefresh: Boolean = false): WebSessionCapability
}

/**
 * Abstract probe surface over AndroidX WebKit static calls for deterministic security testing.
 */
interface WebKitFeatureProbe {
    fun currentWebViewPackage(): PackageInfo?
    fun isFeatureSupported(feature: String): Boolean

    /**
     * Verifies `ProfileStore` is accessible at runtime.
     * Implementations touching AndroidX `ProfileStore` MUST dispatch onto Android's Main thread (`@UiThread`).
     */
    suspend fun verifyProfileStoreAccessible()
}

class AndroidWebKitFeatureProbe(
    private val context: Context,
) : WebKitFeatureProbe {
    override fun currentWebViewPackage(): PackageInfo? =
        runCatching { WebViewCompat.getCurrentWebViewPackage(context.applicationContext) }.getOrNull()

    override fun isFeatureSupported(feature: String): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(feature) }.getOrDefault(false)

    override suspend fun verifyProfileStoreAccessible() {
        withContext(Dispatchers.Main.immediate) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().allProfileNames
            } else {
                throw UnsupportedOperationException("MULTI_PROFILE feature unsupported")
            }
        }
    }
}

/**
 * Runtime WebView capability detector with automatic provider-change revalidation.
 * Chromium WebView >= 119 is required for `MULTI_PROFILE`.
 */
class AndroidWebViewCapabilityDetector(
    private val probe: WebKitFeatureProbe,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : WebViewCapabilityDetector {

    private val mutex = Mutex()
    private var cachedSignature: String? = null
    private var cachedCapability: WebSessionCapability? = null

    override suspend fun detect(forceRefresh: Boolean): WebSessionCapability = mutex.withLock {
        val pkgInfo = probe.currentWebViewPackage()
        val pkgName = pkgInfo?.packageName
        val versionName = pkgInfo?.versionName
        val signature = "${pkgName.orEmpty()}@${versionName.orEmpty()}"

        val existing = cachedCapability
        if (!forceRefresh && existing != null && cachedSignature == signature) {
            return@withLock existing
        }

        val capability = evaluate(pkgName, versionName)
        cachedSignature = signature
        cachedCapability = capability
        capability
    }

    private suspend fun evaluate(pkgName: String?, versionName: String?): WebSessionCapability {
        val now = clockMs()
        val major = parseMajorVersion(versionName)
        val deleteData = probe.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
        val httpCache = probe.isFeatureSupported(WebViewFeature.HTTP_CACHE_MANAGER)
        val swBasic = probe.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)

        if (pkgName.isNullOrBlank()) {
            return WebSessionCapability(
                status = WebCapabilityStatus.UNKNOWN,
                providerPackage = null,
                providerVersionName = null,
                providerMajorVersion = null,
                multiProfileFeatureSupported = false,
                deleteBrowsingDataSupported = deleteData,
                httpCacheManagerSupported = httpCache,
                serviceWorkerSupported = swBasic,
                checkedAtMs = now,
                explanation = "No Android System WebView provider detected. Web sessions disabled; Official APIs remain available.",
            )
        }

        val hasMultiProfile = probe.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        if (!hasMultiProfile) {
            val isOutdated = major != null && major < MIN_CHROMIUM_MULTI_PROFILE_MAJOR
            return WebSessionCapability(
                status = if (isOutdated) WebCapabilityStatus.PROVIDER_OUTDATED else WebCapabilityStatus.UNSUPPORTED,
                providerPackage = pkgName,
                providerVersionName = versionName,
                providerMajorVersion = major,
                multiProfileFeatureSupported = false,
                deleteBrowsingDataSupported = deleteData,
                httpCacheManagerSupported = httpCache,
                serviceWorkerSupported = swBasic,
                checkedAtMs = now,
                explanation = if (isOutdated) {
                    "Installed WebView ($pkgName $versionName) is below Chromium $MIN_CHROMIUM_MULTI_PROFILE_MAJOR. Update Android System WebView to enable isolated web sessions; Official APIs remain available."
                } else {
                    "Installed WebView ($pkgName ${versionName.orEmpty()}) does not expose MULTI_PROFILE isolation. Web sessions remain disabled to prevent cross-account leakage."
                },
            )
        }

        return try {
            probe.verifyProfileStoreAccessible()
            WebSessionCapability(
                status = WebCapabilityStatus.SUPPORTED,
                providerPackage = pkgName,
                providerVersionName = versionName,
                providerMajorVersion = major,
                multiProfileFeatureSupported = true,
                deleteBrowsingDataSupported = deleteData,
                httpCacheManagerSupported = httpCache,
                serviceWorkerSupported = swBasic,
                checkedAtMs = now,
                explanation = "AndroidX WebKit MULTI_PROFILE verified on $pkgName ${versionName.orEmpty()}.",
            )
        } catch (_: UnsupportedOperationException) {
            WebSessionCapability(
                status = WebCapabilityStatus.API_MISSING,
                providerPackage = pkgName,
                providerVersionName = versionName,
                providerMajorVersion = major,
                multiProfileFeatureSupported = false,
                deleteBrowsingDataSupported = deleteData,
                httpCacheManagerSupported = httpCache,
                serviceWorkerSupported = swBasic,
                checkedAtMs = now,
                explanation = "ProfileStore API unavailable at runtime despite feature flag. Failing closed.",
            )
        } catch (t: Throwable) {
            WebSessionCapability(
                status = WebCapabilityStatus.INITIALIZATION_FAILED,
                providerPackage = pkgName,
                providerVersionName = versionName,
                providerMajorVersion = major,
                multiProfileFeatureSupported = false,
                deleteBrowsingDataSupported = deleteData,
                httpCacheManagerSupported = httpCache,
                serviceWorkerSupported = swBasic,
                checkedAtMs = now,
                explanation = "WebView ProfileStore failed initialization (${t::class.java.simpleName}). Failing closed.",
            )
        }
    }

    companion object {
        const val MIN_CHROMIUM_MULTI_PROFILE_MAJOR: Int = 119

        fun parseMajorVersion(versionName: String?): Int? {
            if (versionName.isNullOrBlank()) return null
            val firstSegment = versionName.trim().substringBefore('.')
            return firstSegment.toIntOrNull()
        }
    }
}
