package com.orbitdesk.platform.webview

import android.content.Context
import android.os.Bundle
import android.util.Log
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
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.lifecycle.WebSessionLifecycleReconciler
import com.orbitdesk.platform.webview.profile.AndroidProfileStoreGateway
import com.orbitdesk.platform.webview.profile.WebProfileManager
import com.orbitdesk.platform.webview.security.WebSessionPolicy
import com.orbitdesk.platform.webview.session.IsolatedWebViewHost
import com.orbitdesk.platform.webview.session.WebSessionManager
import com.orbitdesk.platform.webview.session.WebSessionSwitchResult
import com.orbitdesk.platform.webview.test.R
import com.orbitdesk.platform.webview.testing.IsolationMarkerSet
import com.orbitdesk.platform.webview.testing.IsolationSecurityAssertions
import com.orbitdesk.platform.webview.testing.StorageProbeSnapshot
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real cross-process OS process-death verification suite:
 * - Run Stage 1 in Process #1 -> seeds ACCOUNT_A & ACCOUNT_B over controlled HTTPS on a fixed
 *   loopback origin, then deletes active ACCOUNT_A (which wipes live storage immediately & marks DELETING).
 * - Kill the test process (`am force-stop`).
 * - Run Stage 2 in Process #2 (brand-new OS process) -> `initializeAndReconcile()` physically
 *   deletes ACCOUNT_A's profile from `ProfileStore` on cold start while ACCOUNT_B's Cookies,
 *   HttpOnly, Secure, localStorage, IndexedDB, and Cache Storage survive real OS process death!
 */
@RunWith(AndroidJUnit4::class)
class RealProcessDeathIsolationTest {

    private lateinit var context: Context
    private lateinit var db: OrbitDatabase
    private lateinit var testScope: CoroutineScope
    private lateinit var httpsServer: ControlledHttpsIsolationServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        db = Room.databaseBuilder(context, OrbitDatabase::class.java, PERSISTENT_TEST_DB_NAME)
            .allowMainThreadQueries()
            .build()
        httpsServer = ControlledHttpsIsolationServer(context, R.raw.orbit_test_server, fixedPort = FIXED_HTTPS_PORT)
        httpsServer.start()
    }

    @After
    fun tearDown() {
        httpsServer.stop()
        testScope.cancel()
        db.close()
    }

    private fun buildManager(): Pair<WebSessionManager, IsolatedWebViewHost> {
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

    @Test
    fun stage1_seedAccountsAndMarkAccountADeleting() = runBlocking {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@runBlocking

        // Reset clean state for Stage 1 (delete accounts before provider due to FK RESTRICT)
        db.sessionProfileDao().deleteByAccountId("PROC_A")
        db.sessionProfileDao().deleteByAccountId("PROC_B")
        db.accountDao().deleteById("PROC_A")
        db.accountDao().deleteById("PROC_B")
        if (db.providerDao().findByKey("orbit-proc-https") == null) {
            db.providerDao().upsert(
                ProviderEntity(
                    id = "prov-proc",
                    providerKey = "orbit-proc-https",
                    displayName = "Orbit Process-Death HTTPS",
                    shortName = "ProcTest",
                    integrationMode = "web_session",
                    availabilityStatus = "web_session_supported",
                    entryUrl = httpsServer.baseUrl,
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
        }
        listOf("PROC_A", "PROC_B").forEachIndexed { idx, accId ->
            db.accountDao().upsert(
                AccountEntity(
                    id = accId,
                    providerId = "prov-proc",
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

        val (manager, host) = buildManager()
        manager.initializeAndReconcile(forceRefreshCapability = true)

        val policy = WebSessionPolicy(
            allowedHttpsHosts = setOf("127.0.0.1"),
            allowLoopbackHttpsForTest = true,
            allowLoopbackHttpForTest = false,
        )
        val profileA = manager.ensureProfileForAccount("PROC_A", httpsServer.baseUrl).getOrThrow()
        val profileB = manager.ensureProfileForAccount("PROC_B", httpsServer.baseUrl).getOrThrow()
        val markersA = IsolationMarkerSet.generateRandom("PROC_A")
        val markersB = IsolationMarkerSet.generateRandom("PROC_B")

        // Seed PROC_A
        httpsServer.nextCacheableBody = markersA.httpCacheMarker
        assertTrue(manager.switchToAccount("PROC_A", buildSeedUrl(markersA), policy) is WebSessionSwitchResult.Activated)
        awaitSeed(host)

        // Seed PROC_B and flush profile cookies + CacheStorage to disk prior to process kill
        httpsServer.nextCacheableBody = markersB.httpCacheMarker
        assertTrue(manager.switchToAccount("PROC_B", buildSeedUrl(markersB), policy) is WebSessionSwitchResult.Activated)
        awaitSeed(host)
        withContext(Dispatchers.Main) {
            ProfileStore.getInstance().getProfile(profileB.profileHandle)?.cookieManager?.flush()
        }
        delay(800L)

        // Switch back to PROC_A and delete PROC_A while actively browsing
        assertTrue(manager.switchToAccount("PROC_A", "${httpsServer.baseUrl}/probe", policy) is WebSessionSwitchResult.Activated)
        manager.removeAccountProfile("PROC_A")
        manager.suspendActiveSession(clearHistory = true)
        delay(500L)

        // Persist synthetic test markers for Stage 2 cross-process assertions (test-only prefs)
        context.getSharedPreferences(STAGE_PREFS, Context.MODE_PRIVATE).edit()
            .putString("handleA", profileA.profileHandle)
            .putString("handleB", profileB.profileHandle)
            .putString("a_js", markersA.cookieMarker)
            .putString("a_ho", markersA.httpOnlyCookieMarker)
            .putString("a_sec", markersA.secureCookieMarker)
            .putString("a_ls", markersA.localStorageMarker)
            .putString("a_ss", markersA.sessionStorageMarker)
            .putString("a_idb", markersA.indexedDbMarker)
            .putString("a_cs", markersA.cacheStorageMarker)
            .putString("a_hc", markersA.httpCacheMarker)
            .putString("b_js", markersB.cookieMarker)
            .putString("b_ho", markersB.httpOnlyCookieMarker)
            .putString("b_sec", markersB.secureCookieMarker)
            .putString("b_ls", markersB.localStorageMarker)
            .putString("b_ss", markersB.sessionStorageMarker)
            .putString("b_idb", markersB.indexedDbMarker)
            .putString("b_cs", markersB.cacheStorageMarker)
            .putString("b_hc", markersB.httpCacheMarker)
            .commit()

        Log.i("OrbitM4ProcDeath", "STAGE1_DONE handleA=${profileA.profileHandle.take(10)} handleB=${profileB.profileHandle.take(10)}")
    }

    @Test
    fun stage2_coldRestartReconcilesDeletesAFromProfileStoreAndPreservesB() = runBlocking {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@runBlocking

        val prefs = context.getSharedPreferences(STAGE_PREFS, Context.MODE_PRIVATE)
        val handleA = prefs.getString("handleA", null) ?: return@runBlocking
        val handleB = prefs.getString("handleB", null) ?: return@runBlocking

        val markersA = IsolationMarkerSet(
            identityLabel = "PROC_A",
            cookieMarker = prefs.getString("a_js", "")!!,
            httpOnlyCookieMarker = prefs.getString("a_ho", "")!!,
            secureCookieMarker = prefs.getString("a_sec", "")!!,
            localStorageMarker = prefs.getString("a_ls", "")!!,
            sessionStorageMarker = prefs.getString("a_ss", "")!!,
            indexedDbMarker = prefs.getString("a_idb", "")!!,
            cacheStorageMarker = prefs.getString("a_cs", "")!!,
            httpCacheMarker = prefs.getString("a_hc", "")!!,
        )
        val markersB = IsolationMarkerSet(
            identityLabel = "PROC_B",
            cookieMarker = prefs.getString("b_js", "")!!,
            httpOnlyCookieMarker = prefs.getString("b_ho", "")!!,
            secureCookieMarker = prefs.getString("b_sec", "")!!,
            localStorageMarker = prefs.getString("b_ls", "")!!,
            sessionStorageMarker = prefs.getString("b_ss", "")!!,
            indexedDbMarker = prefs.getString("b_idb", "")!!,
            cacheStorageMarker = prefs.getString("b_cs", "")!!,
            httpCacheMarker = prefs.getString("b_hc", "")!!,
        )

        val (manager, host) = buildManager()
        val report = manager.initializeAndReconcile(forceRefreshCapability = true)

        // Verify PROC_A was physically deleted from BOTH Room and Chromium ProfileStore on cold start!
        assertNull("PROC_A Room row must be deleted after cold-start reconciliation", db.sessionProfileDao().findByAccountId("PROC_A"))
        val remainingNames = withContext(Dispatchers.Main) { ProfileStore.getInstance().allProfileNames }
        assertFalse("PROC_A handle MUST be physically removed from ProfileStore after process restart!", handleA in remainingNames)
        assertTrue("PROC_B handle MUST still exist in ProfileStore after process restart!", handleB in remainingNames)

        // Verify PROC_B's isolated storage survived REAL OS process death with ZERO PROC_A leakage!
        val policy = WebSessionPolicy(
            allowedHttpsHosts = setOf("127.0.0.1"),
            allowLoopbackHttpsForTest = true,
            allowLoopbackHttpForTest = false,
        )
        httpsServer.nextCacheableBody = "SERVER-POST-DEATH-MISS"
        assertTrue(manager.switchToAccount("PROC_B", "${httpsServer.baseUrl}/probe", policy) is WebSessionSwitchResult.Activated)
        val snapB = awaitProbe(host, "PROC_B", handleB)
        val violations = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = snapB,
            expectedOwnMarkers = markersB,
            foreignMarkers = markersA,
            foreignProfileHandle = handleA,
            requireHttpsStorage = false,
        )
        assertTrue("Post-process-death isolation violations in PROC_B: $violations (snap=$snapB)", violations.isEmpty())
        assertTrue(
            "PROC_B Secure cookie must survive real OS process death",
            snapB.serverSeenCookieHeader.contains(markersB.secureCookieMarker),
        )
        assertTrue(
            "PROC_B HTTP cache must survive real OS process death",
            snapB.httpCacheValue == markersB.httpCacheMarker,
        )
        assertTrue(
            "PROC_B Service Worker must survive real OS process death without foreign scope",
            snapB.serviceWorkerRegistered &&
                snapB.serviceWorkerScopeMarker?.contains(markersB.localStorageMarker) == true,
        )

        val procLine =
            "STAGE2_PASS retriedDeletes=${report.retriedDeletionsSucceeded} " +
                "purgedOrphans=${report.purgedOrphanHandles.size} " +
                "procADeletedFromDisk=true procBIntactAfterRealProcessDeath=true " +
                "httpCacheB=${snapB.httpCacheValue == markersB.httpCacheMarker} " +
                "cacheStorageAfterSigkill=${snapB.cacheStorageValue == markersB.cacheStorageMarker} " +
                "swB=${snapB.serviceWorkerRegistered}"
        Log.i("OrbitM4ProcDeath", procLine)
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply { putString("orbit_m4_procdeath", procLine) },
        )

        // Clean up PROC_B and test prefs after verification
        manager.removeAccountProfile("PROC_B")
        manager.suspendActiveSession(clearHistory = true)
        prefs.edit().clear().commit()
    }

    private fun buildSeedUrl(markers: IsolationMarkerSet): String =
        "${httpsServer.baseUrl}/seed?js=${markers.cookieMarker}&ho=${markers.httpOnlyCookieMarker}" +
            "&sec=${markers.secureCookieMarker}&ls=${markers.localStorageMarker}" +
            "&ss=${markers.sessionStorageMarker}&idb=${markers.indexedDbMarker}" +
            "&cs=${markers.cacheStorageMarker}&hc=${markers.httpCacheMarker}"

    private suspend fun awaitSeed(host: IsolatedWebViewHost) {
        var ok = false
        repeat(60) {
            delay(150L)
            if (evalJs(host, "window.__ORBIT_SEED_DONE__ || ''") == "OK") {
                ok = true
                return@repeat
            }
        }
        assertTrue("Stage 1 seed timed out", ok)
        delay(250L)
    }

    private suspend fun awaitProbe(host: IsolatedWebViewHost, accountId: String, handle: String): StorageProbeSnapshot {
        var raw = ""
        repeat(60) {
            delay(150L)
            val res = evalJs(host, "window.__ORBIT_PROBE_RESULT__ || ''")
            if (res.contains("|")) {
                raw = res
                return@repeat
            }
        }
        assertTrue("Stage 2 probe timed out", raw.contains("|"))
        val parts = raw.split("|")
        return StorageProbeSnapshot(
            accountId = accountId,
            profileHandle = handle,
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

    private suspend fun evalJs(host: IsolatedWebViewHost, script: String): String =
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

    private companion object {
        const val PERSISTENT_TEST_DB_NAME = "orbitdesk_m4_procdeath_verify.db"
        const val STAGE_PREFS = "orbitdesk_m4_procdeath_stage_prefs"
        const val FIXED_HTTPS_PORT = 18443
    }
}
