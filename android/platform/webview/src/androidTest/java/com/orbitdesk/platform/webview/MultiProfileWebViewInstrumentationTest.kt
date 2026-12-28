package com.orbitdesk.platform.webview

import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.util.Log
import android.widget.FrameLayout
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.orbitdesk.core.database.OrbitDatabase
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.platform.webview.capability.AndroidWebKitFeatureProbe
import com.orbitdesk.platform.webview.capability.AndroidWebViewCapabilityDetector
import com.orbitdesk.platform.webview.capability.WebCapabilityStatus
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.lifecycle.WebSessionLifecycleReconciler
import com.orbitdesk.platform.webview.profile.AndroidProfileStoreGateway
import com.orbitdesk.platform.webview.profile.WebProfileManager
import com.orbitdesk.platform.webview.security.WebSessionPolicy
import com.orbitdesk.platform.webview.session.IsolatedWebViewHost
import com.orbitdesk.platform.webview.session.WebSessionManager
import com.orbitdesk.platform.webview.session.WebSessionState
import com.orbitdesk.platform.webview.session.WebSessionSwitchResult
import com.orbitdesk.platform.webview.test.R
import com.orbitdesk.platform.webview.testing.IsolationMarkerSet
import com.orbitdesk.platform.webview.testing.IsolationSecurityAssertions
import com.orbitdesk.platform.webview.testing.StorageProbeSnapshot
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end physical-device AndroidX WebView `MULTI_PROFILE` instrumentation suite driving the
 * REAL production stack: `OrbitDatabase` + `WebSessionManager` + `IsolatedWebViewHost` +
 * `WebProfileManager` + `WebSessionLifecycleReconciler` + `AndroidWebViewCapabilityDetector`
 * against a controlled local **HTTPS** test server (using `androidTest`-only trusted CA).
 */
@RunWith(AndroidJUnit4::class)
class MultiProfileWebViewInstrumentationTest {

    private lateinit var context: Context
    private lateinit var db: OrbitDatabase
    private lateinit var httpsServer: ControlledHttpsIsolationServer
    private lateinit var untrustedHttpsServer: ControlledHttpsIsolationServer
    private lateinit var testScope: CoroutineScope
    private val createdHandles = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        db = Room.inMemoryDatabaseBuilder(context, OrbitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            db.providerDao().upsert(
                ProviderEntity(
                    id = "prov-test",
                    providerKey = "orbit-test-https",
                    displayName = "Orbit Test HTTPS",
                    shortName = "Test",
                    integrationMode = "web_session",
                    availabilityStatus = "web_session_supported",
                    entryUrl = "https://127.0.0.1/",
                    supportsStreaming = false,
                    supportsAttachments = false,
                    supportsCancellation = false,
                    supportsModelSelection = false,
                    supportsProxy = false,
                    isCustom = true,
                    isFavorite = false,
                    lastCompatibilityCheckMs = 1L,
                    createdAtMs = 1L,
                    updatedAtMs = 1L,
                ),
            )
            listOf("ACCOUNT_A", "ACCOUNT_B").forEachIndexed { idx, accId ->
                db.accountDao().upsert(
                    AccountEntity(
                        id = accId,
                        providerId = "prov-test",
                        alias = accId,
                        category = "Research",
                        avatarToken = "cobalt",
                        accountState = "active",
                        isFavorite = false,
                        sortOrder = idx,
                        selectedModel = null,
                        lastValidatedAtMs = 1L,
                        lastOpenedAtMs = 1L,
                        createdAtMs = 1L,
                        updatedAtMs = 1L,
                    ),
                )
            }
        }
        httpsServer = ControlledHttpsIsolationServer(context, R.raw.orbit_test_server)
        httpsServer.start()
        untrustedHttpsServer = ControlledHttpsIsolationServer(context, R.raw.orbit_untrusted_server)
        untrustedHttpsServer.start()
    }

    @After
    fun tearDown() {
        httpsServer.stop()
        untrustedHttpsServer.stop()
        testScope.cancel()
        db.close()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val latch = CountDownLatch(1)
            androidx.core.content.ContextCompat.getMainExecutor(context).execute {
                val store = ProfileStore.getInstance()
                createdHandles.forEach { handle ->
                    runCatching { store.deleteProfile(handle) }
                }
                latch.countDown()
            }
            latch.await(5, TimeUnit.SECONDS)
        }
    }

    private fun buildProductionManager(): Pair<WebSessionManager, IsolatedWebViewHost> {
        val logger = WebSessionAuditLogger(rustBridge = null, auditEventDao = db.auditEventDao())
        val detector = AndroidWebViewCapabilityDetector(AndroidWebKitFeatureProbe(context))
        val gateway = AndroidProfileStoreGateway()
        val profileManager = WebProfileManager(
            sessionProfileDao = db.sessionProfileDao(),
            storeGateway = gateway,
            auditLogger = logger,
            accountExists = { id -> db.accountDao().findById(id) != null },
        )
        val reconciler = WebSessionLifecycleReconciler(db.sessionProfileDao(), gateway, logger)
        val host = IsolatedWebViewHost(context)
        val manager = WebSessionManager(
            capabilityDetector = detector,
            profileManager = profileManager,
            reconciler = reconciler,
            hostPort = host,
            sessionProfileDao = db.sessionProfileDao(),
            auditLogger = logger,
            callbackScope = testScope,
        )
        return manager to host
    }

    // === RT-002 Regression: Capability detection called from Dispatchers.IO succeeds on Main thread ===
    @Test
    fun detectCalledFromDispatchersIoSucceedsOnMainThreadWithoutThreadViolation() = runBlocking {
        val detector = AndroidWebViewCapabilityDetector(AndroidWebKitFeatureProbe(context))
        val capability = withContext(Dispatchers.IO) {
            detector.detect(forceRefresh = true)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            assertEquals(
                "Expected SUPPORTED when called from Dispatchers.IO, got ${capability.status}: ${capability.explanation}",
                WebCapabilityStatus.SUPPORTED,
                capability.status,
            )
            assertTrue(capability.webSessionsAllowed)
        } else {
            assertFalse(capability.webSessionsAllowed)
            assertFalse(capability.status == WebCapabilityStatus.SUPPORTED)
        }
    }

    // === RT-001 End-to-End Production Isolation over Controlled HTTPS ===
    @Test
    fun endToEndProductionManagerIsolatesAllStorageCategoriesOverHttpsAndSurvivesProcessRestartAndDeletion() = runBlocking {
        val (manager1, host1) = buildProductionManager()
        manager1.initializeAndReconcile(forceRefreshCapability = true)
        val capability = manager1.currentCapability()

        if (!capability.webSessionsAllowed) {
            assertFalse(capability.status == WebCapabilityStatus.SUPPORTED)
            return@runBlocking
        }

        val httpsPolicy = WebSessionPolicy(
            allowedHttpsHosts = setOf("127.0.0.1"),
            allowLoopbackHttpsForTest = true,
            allowLoopbackHttpForTest = false,
            javascriptEnabled = true,
            allowGeolocation = false,
            allowDebugging = false,
            clearHistoryOnSuspend = true,
        )

        val profileA = manager1.ensureProfileForAccount("ACCOUNT_A", httpsServer.baseUrl).getOrThrow()
            .also { createdHandles += it.profileHandle }
        val profileB = manager1.ensureProfileForAccount("ACCOUNT_B", httpsServer.baseUrl).getOrThrow()
            .also { createdHandles += it.profileHandle }
        val markersA = IsolationMarkerSet.generateRandom("ACCOUNT_A")
        val markersB = IsolationMarkerSet.generateRandom("ACCOUNT_B")

        // Container bind/unbind check simulating Activity attachment (RT-009)
        withContext(Dispatchers.Main) {
            host1.bindContainer(FrameLayout(context))
        }

        // Seed ACCOUNT_A over controlled HTTPS
        httpsServer.nextCacheableBody = markersA.httpCacheMarker
        val seedUrlA = buildSeedUrl(markersA)
        assertTrue(manager1.switchToAccount("ACCOUNT_A", seedUrlA, httpsPolicy) is WebSessionSwitchResult.Activated)
        awaitSeedCompletion(host1, markersA.cookieMarker)

        // Seed ACCOUNT_B over controlled HTTPS
        httpsServer.nextCacheableBody = markersB.httpCacheMarker
        val seedUrlB = buildSeedUrl(markersB)
        assertTrue(manager1.switchToAccount("ACCOUNT_B", seedUrlB, httpsPolicy) is WebSessionSwitchResult.Activated)
        awaitSeedCompletion(host1, markersB.cookieMarker)

        // Flip server payload to sentinel so /probe proves each profile reads its OWN HTTP cache
        httpsServer.nextCacheableBody = "SERVER-CACHE-MISS"

        // Switch -> ACCOUNT_A and assert ZERO ACCOUNT_B leakage
        assertTrue(manager1.switchToAccount("ACCOUNT_A", "${httpsServer.baseUrl}/probe", httpsPolicy) is WebSessionSwitchResult.Activated)
        val snapA = awaitProbeSnapshot(host1, "ACCOUNT_A", profileA.profileHandle)
        val violationsA = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = snapA,
            expectedOwnMarkers = markersA,
            foreignMarkers = markersB,
            foreignProfileHandle = profileB.profileHandle,
            requireHttpsStorage = true,
        )
        assertTrue("Cross-account leaks in ACCOUNT_A: $violationsA (snap=$snapA)", violationsA.isEmpty())

        // Switch -> ACCOUNT_B and assert ZERO ACCOUNT_A leakage
        assertTrue(manager1.switchToAccount("ACCOUNT_B", "${httpsServer.baseUrl}/probe", httpsPolicy) is WebSessionSwitchResult.Activated)
        val snapB = awaitProbeSnapshot(host1, "ACCOUNT_B", profileB.profileHandle)
        val violationsB = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = snapB,
            expectedOwnMarkers = markersB,
            foreignMarkers = markersA,
            foreignProfileHandle = profileA.profileHandle,
            requireHttpsStorage = true,
        )
        assertTrue("Cross-account leaks in ACCOUNT_B: $violationsB (snap=$snapB)", violationsB.isEmpty())

        // Simulate Activity destroy + process restart (detach view, construct brand-new WebSessionManager & reconcile)
        withContext(Dispatchers.Main) { host1.unbindContainer() }
        manager1.suspendActiveSession(clearHistory = true)
        assertNull(host1.currentWebViewOrNull())

        val (manager2, host2) = buildProductionManager()
        manager2.initializeAndReconcile(forceRefreshCapability = true)
        assertEquals(WebSessionState.SUSPENDED.name, db.sessionProfileDao().findByAccountId("ACCOUNT_A")?.profileState)
        assertEquals(WebSessionState.SUSPENDED.name, db.sessionProfileDao().findByAccountId("ACCOUNT_B")?.profileState)

        // Re-verify ACCOUNT_A after simulated process death
        assertTrue(manager2.switchToAccount("ACCOUNT_A", "${httpsServer.baseUrl}/probe", httpsPolicy) is WebSessionSwitchResult.Activated)
        val snapARestart = awaitProbeSnapshot(host2, "ACCOUNT_A", profileA.profileHandle)
        val violationsARestart = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = snapARestart,
            expectedOwnMarkers = markersA,
            foreignMarkers = markersB,
            foreignProfileHandle = profileB.profileHandle,
            requireHttpsStorage = true,
        )
        assertTrue("Post-restart leaks in ACCOUNT_A: $violationsARestart", violationsARestart.isEmpty())

        // Delete ACCOUNT_A while actively browsing:
        // Chromium AwBrowserContextStore keeps an instantiated profile resident in-process until
        // process restart (`ERR_PROFILE_DELETE_BUSY`). Either way:
        // 1) Active WebView MUST be torn down immediately,
        // 2) ACCOUNT_A MUST be deleted or locked in `DELETING` (subsequent switch DENIED),
        // 3) ACCOUNT_A's cookies & storage MUST be wiped immediately, and
        // 4) ACCOUNT_B MUST remain 100% intact.
        val removed = manager2.removeAccountProfile("ACCOUNT_A")
        assertNull(host2.currentWebViewOrNull())
        if (removed.isSuccess) {
            assertNull(db.sessionProfileDao().findByAccountId("ACCOUNT_A"))
        } else {
            assertEquals("ERR_PROFILE_DELETE_BUSY", removed.exceptionOrNull()?.message)
            assertEquals(WebSessionState.DELETING.name, db.sessionProfileDao().findByAccountId("ACCOUNT_A")?.profileState)
            val blockedSwitch = manager2.switchToAccount("ACCOUNT_A", "${httpsServer.baseUrl}/probe", httpsPolicy)
            assertTrue("Deleted/DELETING account MUST never be re-attached", blockedSwitch is WebSessionSwitchResult.Denied)
            val remainingCookiesA = withContext(Dispatchers.Main) {
                ProfileStore.getInstance().getProfile(profileA.profileHandle)?.cookieManager?.getCookie(httpsServer.baseUrl)
            }
            assertTrue(
                "Profile A cookies MUST be wiped immediately even when delete is deferred until restart, got: $remainingCookiesA",
                remainingCookiesA.isNullOrBlank(),
            )
        }

        assertTrue(manager2.switchToAccount("ACCOUNT_B", "${httpsServer.baseUrl}/probe", httpsPolicy) is WebSessionSwitchResult.Activated)
        val snapBAfterDelete = awaitProbeSnapshot(host2, "ACCOUNT_B", profileB.profileHandle)
        val violationsBAfterDelete = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = snapBAfterDelete,
            expectedOwnMarkers = markersB,
            foreignMarkers = markersA,
            foreignProfileHandle = profileA.profileHandle,
            requireHttpsStorage = true,
        )
        assertTrue("ACCOUNT_B corrupted after deleting ACCOUNT_A: $violationsBAfterDelete", violationsBAfterDelete.isEmpty())

        // Record verification & emit redacted hardware benchmark telemetry (latency + PSS memory)
        manager2.recordIsolationVerificationResult(listOf("ACCOUNT_B"), passed = true, summary = "HTTPS isolation verified")
        val diag = manager2.diagnostics.value
        assertNotNull(diag.lastIsolationVerifiedAtMs)
        val memInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val benchLine =
            "provider=${diag.webViewProviderPackage}@${diag.webViewProviderVersion} " +
                "createMs=${manager1.diagnostics.value.perfMetrics.lastProfileCreateMs} " +
                "switchMs=${diag.perfMetrics.lastSwitchMs} " +
                "loadMs=${diag.perfMetrics.lastPageLoadMs} " +
                "pssKb=${memInfo.totalPss} " +
                "httpCacheA=${snapA.httpCacheValue == markersA.httpCacheMarker} " +
                "httpCacheB=${snapB.httpCacheValue == markersB.httpCacheMarker} " +
                "swA=${snapA.serviceWorkerRegistered} swB=${snapB.serviceWorkerRegistered} " +
                "inProcessDeleteDeferred=${removed.isFailure}"
        Log.i("OrbitM4Bench", benchLine)
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply { putString("orbit_m4_bench", benchLine) },
        )
        manager2.suspendActiveSession(clearHistory = true)
    }

    // === Fail-Closed TLS Test: Untrusted self-signed cert MUST be cancelled and audited ===
    @Test
    fun untrustedTlsCertificateIsRejectedFailClosedAndAudited() = runBlocking {
        val (manager, _) = buildProductionManager()
        manager.initializeAndReconcile(forceRefreshCapability = true)
        if (!manager.currentCapability().webSessionsAllowed) return@runBlocking

        val httpsPolicy = WebSessionPolicy(
            allowedHttpsHosts = setOf("127.0.0.1"),
            allowLoopbackHttpsForTest = true,
            allowLoopbackHttpForTest = false,
        )
        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", untrustedHttpsServer.baseUrl).getOrThrow()
            .also { createdHandles += it.profileHandle }
        assertTrue(
            manager.switchToAccount("ACCOUNT_A", "${untrustedHttpsServer.baseUrl}/probe", httpsPolicy) is WebSessionSwitchResult.Activated,
        )

        // Wait up to 4 seconds for Chromium TLS handshake failure -> onReceivedSslError -> cancel()
        var sslCode: String? = null
        repeat(40) {
            sslCode = manager.diagnostics.value.lastErrorCode
            if (sslCode != null && sslCode!!.startsWith("ERR_SSL_REJECTED")) return@repeat
            delay(100L)
        }
        assertTrue("Expected ERR_SSL_REJECTED_* on untrusted cert, got $sslCode", sslCode?.startsWith("ERR_SSL_REJECTED") == true)
        manager.suspendActiveSession(clearHistory = true)
        manager.removeAccountProfile("ACCOUNT_A")
        createdHandles.remove(profileA.profileHandle)
    }

    private fun buildSeedUrl(markers: IsolationMarkerSet): String =
        "${httpsServer.baseUrl}/seed?js=${markers.cookieMarker}&ho=${markers.httpOnlyCookieMarker}" +
            "&sec=${markers.secureCookieMarker}&ls=${markers.localStorageMarker}" +
            "&ss=${markers.sessionStorageMarker}&idb=${markers.indexedDbMarker}" +
            "&cs=${markers.cacheStorageMarker}&hc=${markers.httpCacheMarker}"

    private suspend fun awaitSeedCompletion(host: IsolatedWebViewHost, expectedJsCookie: String) {
        var seeded = false
        repeat(60) {
            delay(150L)
            val value = evaluateJs(host, "window.__ORBIT_SEED_DONE__ || ''")
            if (value == "OK") {
                seeded = true
                return@repeat
            }
        }
        assertTrue("Timed out waiting for HTTPS storage seeding ($expectedJsCookie)", seeded)
        // Ensure cookies flush to profile SQLite storage before switch
        delay(200L)
    }

    private suspend fun awaitProbeSnapshot(
        host: IsolatedWebViewHost,
        accountId: String,
        profileHandle: String,
    ): StorageProbeSnapshot {
        var raw = ""
        repeat(60) {
            delay(150L)
            val result = evaluateJs(host, "window.__ORBIT_PROBE_RESULT__ || ''")
            if (result.contains("|")) {
                raw = result
                return@repeat
            }
        }
        assertTrue("Timed out waiting for HTTPS probe result for $accountId", raw.contains("|"))
        val parts = raw.split("|")
        return StorageProbeSnapshot(
            accountId = accountId,
            profileHandle = profileHandle,
            documentCookie = parts.getOrElse(0) { "" },
            serverSeenCookieHeader = parts.getOrElse(1) { "" },
            localStorageValue = parts.getOrNull(2)?.takeIf { it.isNotEmpty() },
            sessionStorageValue = parts.getOrNull(3)?.takeIf { it.isNotEmpty() },
            indexedDbValue = parts.getOrNull(4)?.takeIf { it.isNotEmpty() },
            cacheStorageValue = parts.getOrNull(5)?.takeIf { it.isNotEmpty() },
            httpCacheValue = parts.getOrNull(6)?.takeIf { it.isNotEmpty() },
            serviceWorkerSupported = WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE),
            serviceWorkerRegistered = parts.getOrNull(7) == "sw:ok",
            serviceWorkerScopeMarker = parts.getOrNull(8)?.takeIf { it.isNotEmpty() },
        )
    }

    private suspend fun evaluateJs(host: IsolatedWebViewHost, script: String): String =
        withTimeoutOrNull(3_000L) {
            withContext(Dispatchers.Main) {
                val wv = host.currentWebViewOrNull() ?: return@withContext ""
                suspendCancellableCoroutine { cont ->
                    wv.evaluateJavascript(script) { value ->
                        if (cont.isActive) {
                            cont.resume((value ?: "").trim('"').replace("\\\"", "\""))
                        }
                    }
                }
            }
        } ?: ""
}

internal class ControlledHttpsIsolationServer(
    private val context: Context,
    private val pkcs12RawResId: Int,
    private val fixedPort: Int = 0,
) {
    private var serverSocket: SSLServerSocket? = null
    @Volatile
    private var running = false
    @Volatile
    var nextCacheableBody: String = "UNSET"

    val baseUrl: String
        get() = "https://127.0.0.1:${serverSocket?.localPort ?: 0}"

    fun start() {
        val password = "orbit-test-only".toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            context.resources.openRawResource(pkcs12RawResId).use { input ->
                load(input, password)
            }
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
        val srv = (sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), fixedPort), 16)
        }
        serverSocket = srv
        running = true

        Thread {
            while (running) {
                val client = runCatching { srv.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        client.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val requestLine = reader.readLine() ?: return@use
                            val path = requestLine.split(" ").getOrElse(1) { "/" }
                            var cookieHeader = ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Cookie:", ignoreCase = true)) {
                                    cookieHeader = line.substringAfter(":").trim()
                                }
                            }

                            val (contentType, extraHeaders, body) = when {
                                path.startsWith("/seed") -> {
                                    val params = parseQuery(path.substringAfter("?", ""))
                                    val jsCookie = params["js"].orEmpty()
                                    val hoCookie = params["ho"].orEmpty()
                                    val secCookie = params["sec"].orEmpty()
                                    val lsVal = params["ls"].orEmpty()
                                    val ssVal = params["ss"].orEmpty()
                                    val idbVal = params["idb"].orEmpty()
                                    val csVal = params["cs"].orEmpty()
                                    val hcVal = params["hc"].orEmpty()
                                    val headers = buildString {
                                        append("Cache-Control: no-store\r\n")
                                        append("Set-Cookie: orbit_js=$jsCookie; Path=/; Max-Age=3600; SameSite=Lax\r\n")
                                        append("Set-Cookie: orbit_httponly=$hoCookie; Path=/; Max-Age=3600; HttpOnly; SameSite=Lax\r\n")
                                        append("Set-Cookie: orbit_secure=$secCookie; Path=/; Max-Age=3600; Secure; SameSite=Strict\r\n")
                                    }
                                    val html = """
                                        <!doctype html><html><body><script>
                                        (async () => {
                                          localStorage.setItem('orbit_ls', '$lsVal');
                                          sessionStorage.setItem('orbit_ss', '$ssVal');
                                          await new Promise((resolve) => {
                                            const req = indexedDB.open('orbit_m4_db', 1);
                                            req.onupgradeneeded = () => req.result.createObjectStore('kv');
                                            req.onerror = () => resolve();
                                            req.onsuccess = () => {
                                              const tx = req.result.transaction('kv', 'readwrite');
                                              tx.objectStore('kv').put('$idbVal', 'marker');
                                              tx.oncomplete = () => resolve();
                                              tx.onerror = () => resolve();
                                            };
                                          });
                                          if (window.caches) {
                                            const cache = await caches.open('orbit_m4_cache');
                                            await cache.put('/marker', new Response('$csVal'));
                                          }
                                          await fetch('/cacheable-shared');
                                          if (navigator.serviceWorker) {
                                            try {
                                              await navigator.serviceWorker.register('/sw.js?id=$lsVal');
                                            } catch (e) {}
                                          }
                                          window.__ORBIT_SEED_DONE__ = 'OK';
                                        })();
                                        </script>seeded</body></html>
                                    """.trimIndent()
                                    Triple("text/html; charset=utf-8", headers, html)
                                }

                                path.startsWith("/cacheable-shared") -> {
                                    Triple("text/plain; charset=utf-8", "Cache-Control: public, max-age=3600\r\n", nextCacheableBody)
                                }

                                path.startsWith("/sw.js") -> {
                                    Triple(
                                        "application/javascript; charset=utf-8",
                                        "Cache-Control: no-store\r\n",
                                        "self.addEventListener('install', () => self.skipWaiting());",
                                    )
                                }

                                else -> {
                                    val safeCookieEcho = cookieHeader.replace("'", "")
                                    val html = """
                                        <!doctype html><html><body><script>
                                        (async () => {
                                          const ls = localStorage.getItem('orbit_ls') || '';
                                          const ss = sessionStorage.getItem('orbit_ss') || '';
                                          const idb = await new Promise((resolve) => {
                                            const req = indexedDB.open('orbit_m4_db', 1);
                                            req.onupgradeneeded = () => req.result.createObjectStore('kv');
                                            req.onerror = () => resolve('');
                                            req.onsuccess = () => {
                                              try {
                                                const tx = req.result.transaction('kv', 'readonly');
                                                const getReq = tx.objectStore('kv').get('marker');
                                                getReq.onsuccess = () => resolve(getReq.result || '');
                                                getReq.onerror = () => resolve('');
                                              } catch (e) { resolve(''); }
                                            };
                                          });
                                          let cs = '';
                                          if (window.caches) {
                                            try {
                                              const cache = await caches.open('orbit_m4_cache');
                                              const match = await cache.match('/marker');
                                              if (match) cs = await match.text();
                                            } catch (e) {}
                                          }
                                          let hc = '';
                                          try {
                                            hc = await (await fetch('/cacheable-shared')).text();
                                          } catch (e) {}
                                          let swStatus = 'sw:none';
                                          let swMarker = '';
                                          if (navigator.serviceWorker) {
                                            try {
                                              const regs = await navigator.serviceWorker.getRegistrations();
                                              if (regs && regs.length > 0) {
                                                swStatus = 'sw:ok';
                                                swMarker = regs.map(r => (r.active || r.installing || r.waiting)?.scriptURL || '').join(',');
                                              }
                                            } catch (e) {}
                                          }
                                          window.__ORBIT_PROBE_RESULT__ = [document.cookie, '$safeCookieEcho', ls, ss, idb, cs, hc, swStatus, swMarker].join('|');
                                        })();
                                        </script>probed</body></html>
                                    """.trimIndent()
                                    Triple("text/html; charset=utf-8", "Cache-Control: no-store\r\n", html)
                                }
                            }

                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val resp = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: $contentType\r\n")
                                append(extraHeaders)
                                append("Content-Length: ${bytes.size}\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                            s.getOutputStream().write(bytes)
                            s.getOutputStream().flush()
                        }
                    }
                }.start()
            }
        }.start()
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
    }

    private fun parseQuery(query: String): Map<String, String> =
        query.split("&").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
        }.toMap()
}
