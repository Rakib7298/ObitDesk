package com.orbitdesk.platform.webview

import android.content.pm.PackageInfo
import androidx.webkit.Profile
import androidx.webkit.WebViewFeature
import com.orbitdesk.core.database.dao.SessionProfileDao
import com.orbitdesk.core.database.entity.SessionProfileEntity
import com.orbitdesk.platform.webview.capability.AndroidWebViewCapabilityDetector
import com.orbitdesk.platform.webview.capability.WebCapabilityStatus
import com.orbitdesk.platform.webview.capability.WebKitFeatureProbe
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticEvent
import com.orbitdesk.platform.webview.diagnostics.redactOpaqueIdentifier
import com.orbitdesk.platform.webview.diagnostics.sanitizeErrorCode
import com.orbitdesk.platform.webview.lifecycle.WebSessionLifecycleReconciler
import com.orbitdesk.platform.webview.profile.OpaqueProfileHandle
import com.orbitdesk.platform.webview.profile.WebProfileManager
import com.orbitdesk.platform.webview.profile.WebProfileStoreGateway
import com.orbitdesk.platform.webview.security.NavigationDecision
import com.orbitdesk.platform.webview.security.StrictWebViewConfigurator
import com.orbitdesk.platform.webview.security.WebNavigationGuard
import com.orbitdesk.platform.webview.security.WebSessionPolicy
import com.orbitdesk.platform.webview.session.WebSessionHealth
import com.orbitdesk.platform.webview.session.WebSessionHostPort
import com.orbitdesk.platform.webview.session.WebSessionManager
import com.orbitdesk.platform.webview.session.WebSessionState
import com.orbitdesk.platform.webview.session.WebSessionSwitchResult
import com.orbitdesk.platform.webview.testing.IsolationMarkerSet
import com.orbitdesk.platform.webview.testing.IsolationSecurityAssertions
import com.orbitdesk.platform.webview.testing.StorageProbeSnapshot
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemorySessionProfileDao : SessionProfileDao {
    private val rowsByAccount = LinkedHashMap<String, SessionProfileEntity>()
    private val flow = MutableStateFlow<List<SessionProfileEntity>>(emptyList())

    override suspend fun findByAccountId(accountId: String): SessionProfileEntity? = rowsByAccount[accountId]

    override suspend fun findByProfileHandle(profileHandle: String): SessionProfileEntity? =
        rowsByAccount.values.firstOrNull { it.profileHandle == profileHandle }

    override suspend fun findAll(): List<SessionProfileEntity> = rowsByAccount.values.toList()

    override fun observeAll(): Flow<List<SessionProfileEntity>> = flow

    override suspend fun upsert(profile: SessionProfileEntity) {
        rowsByAccount[profile.accountId] = profile
        flow.value = rowsByAccount.values.toList()
    }

    override suspend fun updateProfileState(
        accountId: String,
        profileState: String,
        lastErrorCode: String?,
        updatedAtMs: Long,
    ) {
        val existing = rowsByAccount[accountId] ?: return
        rowsByAccount[accountId] = existing.copy(
            profileState = profileState,
            lastErrorCode = lastErrorCode,
            updatedAtMs = updatedAtMs,
        )
        flow.value = rowsByAccount.values.toList()
    }

    override suspend fun invalidateVerificationForProviderChange(
        accountId: String,
        providerVersion: String,
        updatedAtMs: Long,
    ) {
        val existing = rowsByAccount[accountId] ?: return
        rowsByAccount[accountId] = existing.copy(
            webviewProviderVersion = providerVersion,
            isolationVerified = false,
            lastVerifiedAtMs = null,
            updatedAtMs = updatedAtMs,
        )
        flow.value = rowsByAccount.values.toList()
    }

    override suspend fun deleteByAccountId(accountId: String) {
        rowsByAccount.remove(accountId)
        flow.value = rowsByAccount.values.toList()
    }
}

private class FakeFeatureProbe(
    var pkgName: String? = "com.google.android.webview",
    var versionName: String? = "132.0.6834.163",
    var multiProfileSupported: Boolean = true,
    var profileStoreThrowable: Throwable? = null,
) : WebKitFeatureProbe {
    var verifyCalledCount: Int = 0

    override fun currentWebViewPackage(): PackageInfo? {
        val name = pkgName ?: return null
        return PackageInfo().apply {
            packageName = name
            versionName = this@FakeFeatureProbe.versionName
        }
    }

    override fun isFeatureSupported(feature: String): Boolean = when (feature) {
        WebViewFeature.MULTI_PROFILE -> multiProfileSupported
        WebViewFeature.DELETE_BROWSING_DATA,
        WebViewFeature.HTTP_CACHE_MANAGER,
        WebViewFeature.SERVICE_WORKER_BASIC_USAGE,
        -> multiProfileSupported
        else -> false
    }

    override suspend fun verifyProfileStoreAccessible() {
        verifyCalledCount++
        profileStoreThrowable?.let { throw it }
    }
}

private class FakeProfileStoreGateway : WebProfileStoreGateway {
    val profiles = LinkedHashSet<String>()
    val clearedHandles = mutableListOf<String>()
    val busyDeleteHandles = mutableSetOf<String>()
    var failCreation: Boolean = false

    override suspend fun getOrCreateProfile(handle: String): Result<String> {
        if (failCreation) return Result.failure(IllegalStateException("Simulated ProfileStore failure"))
        profiles.add(handle)
        return Result.success(handle)
    }

    override suspend fun profileExists(handle: String): Boolean = handle in profiles

    override suspend fun listAllProfileHandles(): List<String> = profiles.toList()

    override suspend fun clearProfileData(handle: String): Boolean {
        clearedHandles += handle
        return true
    }

    override suspend fun deleteProfile(handle: String): Boolean {
        if (handle in busyDeleteHandles) return false
        profiles.remove(handle)
        return true
    }
}

private class RecordingSessionHostPort : WebSessionHostPort {
    override var activeProfileHandle: String? = null
        private set

    val operationLog = mutableListOf<String>()
    var forceWrongBoundHandle: String? = null
    var lastOnRendererCrash: ((String, Boolean) -> Unit)? = null
    var lastOnSslRejected: ((Int) -> Unit)? = null
    var lastOnPageLoaded: ((Long) -> Unit)? = null

    override suspend fun suspendActiveView(clearHistory: Boolean) {
        operationLog += "suspend:${activeProfileHandle.orEmpty()}:clear=$clearHistory"
    }

    override suspend fun detachAndDestroyActiveView() {
        operationLog += "destroy:${activeProfileHandle.orEmpty()}"
        activeProfileHandle = null
    }

    override suspend fun attachProfileAndLoad(
        profileHandle: String,
        url: String,
        policy: WebSessionPolicy,
        onRendererCrash: (profileHandle: String, didCrash: Boolean) -> Unit,
        onSslRejected: (errorCode: Int) -> Unit,
        onPageLoaded: (loadDurationMs: Long) -> Unit,
    ): Result<String> {
        check(activeProfileHandle == null) { "Previous WebView was not destroyed before attach!" }
        val actualBound = forceWrongBoundHandle ?: profileHandle
        operationLog += "attach:$actualBound"
        activeProfileHandle = actualBound
        operationLog += "load:$actualBound:$url"
        lastOnRendererCrash = onRendererCrash
        lastOnSslRejected = onSslRejected
        lastOnPageLoaded = onPageLoaded
        onPageLoaded(15L)
        return Result.success(actualBound)
    }
}

class WebSessionIsolationSecurityTest {

    private fun buildHarness(
        callbackScope: CoroutineScope,
        probe: FakeFeatureProbe = FakeFeatureProbe(),
        store: FakeProfileStoreGateway = FakeProfileStoreGateway(),
        dao: InMemorySessionProfileDao = InMemorySessionProfileDao(),
        host: RecordingSessionHostPort = RecordingSessionHostPort(),
        accountExists: suspend (String) -> Boolean = { true },
    ): Triple<WebSessionManager, WebSessionAuditLogger, FakeProfileStoreGateway> {
        val detector = AndroidWebViewCapabilityDetector(probe)
        val logger = WebSessionAuditLogger(rustBridge = null, auditEventDao = null)
        val profileManager = WebProfileManager(dao, store, logger, accountExists = accountExists)
        val reconciler = WebSessionLifecycleReconciler(dao, store, logger)
        val manager = WebSessionManager(
            capabilityDetector = detector,
            profileManager = profileManager,
            reconciler = reconciler,
            hostPort = host,
            sessionProfileDao = dao,
            auditLogger = logger,
            callbackScope = callbackScope,
        )
        return Triple(manager, logger, store)
    }

    @Test
    fun capabilityDetectorReportsAllSixStatesTruthfullyAndRevalidatesOnProviderChange() = runTest {
        val probe = FakeFeatureProbe(pkgName = null, versionName = null, multiProfileSupported = false)
        val detector = AndroidWebViewCapabilityDetector(probe)
        assertEquals(WebCapabilityStatus.UNKNOWN, detector.detect().status)
        assertFalse(detector.detect().webSessionsAllowed)

        probe.pkgName = "com.google.android.webview"
        probe.versionName = "114.0.5735.196"
        probe.multiProfileSupported = false
        assertEquals(WebCapabilityStatus.PROVIDER_OUTDATED, detector.detect().status)

        probe.versionName = "131.0.6778.100"
        probe.multiProfileSupported = false
        assertEquals(WebCapabilityStatus.UNSUPPORTED, detector.detect().status)

        probe.multiProfileSupported = true
        probe.profileStoreThrowable = UnsupportedOperationException("missing")
        assertEquals(WebCapabilityStatus.API_MISSING, detector.detect(forceRefresh = true).status)

        probe.profileStoreThrowable = RuntimeException("init boom")
        assertEquals(WebCapabilityStatus.INITIALIZATION_FAILED, detector.detect(forceRefresh = true).status)

        probe.profileStoreThrowable = null
        probe.versionName = "132.0.6834.163"
        val supported = detector.detect()
        assertEquals(WebCapabilityStatus.SUPPORTED, supported.status)
        assertTrue(supported.webSessionsAllowed)
    }

    @Test
    fun unsupportedDeviceFailsClosedWithZeroProfileCreationOrFallback() = runTest {
        val probe = FakeFeatureProbe(multiProfileSupported = false, versionName = "116.0.0.0")
        val (manager, logger, store) = buildHarness(callbackScope = backgroundScope, probe = probe)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val created = manager.ensureProfileForAccount("acc-a", "https://muse.ai/")
        assertTrue(created.isFailure)
        assertTrue(store.profiles.isEmpty())

        val switched = manager.switchToAccount("acc-a", "https://muse.ai/", policy)
        assertTrue(switched is WebSessionSwitchResult.Denied)
        assertTrue(logger.recentEntries.value.any { it.event == WebSessionDiagnosticEvent.CAPABILITY_UNAVAILABLE })
        assertEquals(WebSessionHealth.UNAVAILABLE, manager.diagnostics.value.sessionHealth)
    }

    @Test
    fun opaqueProfileHandlesRejectPiiTokensAndDefaultProfileName() {
        val generated = OpaqueProfileHandle.generate()
        assertTrue(OpaqueProfileHandle.isValid(generated))
        assertFalse(OpaqueProfileHandle.isValid(Profile.DEFAULT_PROFILE_NAME))
        assertFalse(OpaqueProfileHandle.isValid("Default"))
        assertFalse(OpaqueProfileHandle.isValid("user@example.com"))
        assertFalse(OpaqueProfileHandle.isValid("sk-proj-1234567890"))
        assertFalse(OpaqueProfileHandle.isValid("odp_short"))
    }

    @Test
    fun tenStepSwitchDestroysPreviousViewBeforeAttachingDestinationAndSurvivesRandomizedSwitching() = runTest {
        val host = RecordingSessionHostPort()
        val (manager, _, _) = buildHarness(callbackScope = backgroundScope, host = host)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        val profileB = manager.ensureProfileForAccount("ACCOUNT_B", "https://muse.ai/").getOrThrow()
        assertNotEquals(profileA.profileHandle, profileB.profileHandle)

        val first = manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy)
        assertTrue(first is WebSessionSwitchResult.Activated)
        assertEquals(profileA.profileHandle, host.activeProfileHandle)

        host.operationLog.clear()
        val second = manager.switchToAccount("ACCOUNT_B", "https://muse.ai/", policy)
        assertTrue(second is WebSessionSwitchResult.Activated)
        assertEquals(
            listOf(
                "suspend:${profileA.profileHandle}:clear=true",
                "destroy:${profileA.profileHandle}",
                "attach:${profileB.profileHandle}",
                "load:${profileB.profileHandle}:https://muse.ai/",
            ),
            host.operationLog,
        )

        val rng = Random(42)
        repeat(50) {
            val pickA = rng.nextBoolean()
            val targetId = if (pickA) "ACCOUNT_A" else "ACCOUNT_B"
            val expectedHandle = if (pickA) profileA.profileHandle else profileB.profileHandle
            val res = manager.switchToAccount(targetId, "https://muse.ai/", policy)
            assertTrue(res is WebSessionSwitchResult.Activated)
            assertEquals(expectedHandle, host.activeProfileHandle)
            assertEquals(targetId, manager.activeSessionOrNull()?.accountId)
        }
    }

    @Test
    fun simultaneousInitializationOnSameAccountProducesSingleOpaqueProfile() = runTest {
        val (manager, _, store) = buildHarness(callbackScope = backgroundScope)
        val results = (1..8).map {
            async { manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/") }
        }.awaitAll()

        val handles = results.map { it.getOrThrow().profileHandle }.toSet()
        assertEquals(1, handles.size)
        assertEquals(1, store.profiles.size)
    }

    @Test
    fun ownershipTamperingAndCrossAccountHandleAttachmentFailClosed() = runTest {
        val host = RecordingSessionHostPort()
        val (manager, logger, _) = buildHarness(callbackScope = backgroundScope, host = host)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        val profileB = manager.ensureProfileForAccount("ACCOUNT_B", "https://muse.ai/").getOrThrow()

        val crossAttempt = manager.switchToAccount(
            accountId = "ACCOUNT_A",
            destinationUrl = "https://muse.ai/",
            policy = policy,
            expectedProfileHandle = profileB.profileHandle,
        )
        assertTrue(crossAttempt is WebSessionSwitchResult.Denied)
        assertTrue(logger.recentEntries.value.any { it.event == WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED })

        host.forceWrongBoundHandle = profileB.profileHandle
        val bindMismatch = manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy)
        assertTrue(bindMismatch is WebSessionSwitchResult.Denied)
        assertNull(host.activeProfileHandle)
        // Profile A transitioned to ERROR -> explicit recovery required (RT-005).
        assertTrue(manager.ensureProfileForAccount("ACCOUNT_A", null).isFailure)
        val recoveredA = manager.recoverAccountProfile("ACCOUNT_A").getOrThrow()
        assertEquals(profileA.profileHandle, recoveredA.profileHandle)
        assertFalse(recoveredA.isolationVerified)
    }

    @Test
    fun deletingAccountDuringActiveBrowsingWipesStorageTearsDownViewAndPreservesOtherAccount() = runTest {
        val host = RecordingSessionHostPort()
        val (manager, _, store) = buildHarness(callbackScope = backgroundScope, host = host)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        val profileB = manager.ensureProfileForAccount("ACCOUNT_B", "https://muse.ai/").getOrThrow()

        assertTrue(manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy) is WebSessionSwitchResult.Activated)
        assertEquals(profileA.profileHandle, host.activeProfileHandle)

        assertTrue(manager.removeAccountProfile("ACCOUNT_A").isSuccess)
        assertNull(host.activeProfileHandle)
        assertNull(manager.activeSessionOrNull())
        assertFalse(store.profileExists(profileA.profileHandle))

        assertTrue(store.profileExists(profileB.profileHandle))
        assertTrue(manager.switchToAccount("ACCOUNT_B", "https://muse.ai/", policy) is WebSessionSwitchResult.Activated)
        assertEquals(profileB.profileHandle, host.activeProfileHandle)
    }

    // === RT-004 Regression: Busy delete still wipes cookies/storage before returning retryable error ===
    @Test
    fun busyDeleteStillWipesProfileCookiesAndStorageBeforeReturningRetryableError() = runTest {
        val store = FakeProfileStoreGateway()
        val dao = InMemorySessionProfileDao()
        val (manager, _, _) = buildHarness(callbackScope = backgroundScope, store = store, dao = dao)

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        store.busyDeleteHandles += profileA.profileHandle

        val res = manager.removeAccountProfile("ACCOUNT_A")
        assertTrue(res.isFailure)
        assertTrue("Storage MUST be wiped even when deleteProfile is busy", profileA.profileHandle in store.clearedHandles)
        assertEquals(WebSessionState.DELETING.name, dao.findByAccountId("ACCOUNT_A")?.profileState)
    }

    // === RT-004 + RT-006 Regression: Cold-start reconciler purges unbusy orphans, quarantines busy orphans, and invalidates verification on provider upgrade ===
    @Test
    fun reconcilerPurgesUnbusyOrphansQuarantinesBusyOrphansAndInvalidatesProviderUpgrade() = runTest {
        val dao = InMemorySessionProfileDao()
        val store = FakeProfileStoreGateway()
        val purgeableOrphan = OpaqueProfileHandle.generate()
        val busyOrphan = OpaqueProfileHandle.generate()
        val deletingHandle = OpaqueProfileHandle.generate()
        val initHandle = OpaqueProfileHandle.generate()
        val upgradedHandle = OpaqueProfileHandle.generate()
        store.profiles.addAll(listOf(purgeableOrphan, busyOrphan, deletingHandle, initHandle, upgradedHandle))
        store.busyDeleteHandles += busyOrphan

        dao.upsert(
            SessionProfileEntity(
                id = "sp-del",
                accountId = "acc-del",
                profileHandle = deletingHandle,
                isolationMode = "webview_multi_profile",
                isolationVerified = false,
                originUrl = null,
                lastVerifiedAtMs = null,
                profileState = WebSessionState.DELETING.name,
                webviewProviderVersion = "130.0.0.0",
                lastErrorCode = "ERR_PROFILE_DELETE_BUSY",
                createdAtMs = 1L,
                updatedAtMs = 1L,
            ),
        )
        dao.upsert(
            SessionProfileEntity(
                id = "sp-init",
                accountId = "acc-init",
                profileHandle = initHandle,
                isolationMode = "webview_multi_profile",
                isolationVerified = false,
                originUrl = null,
                lastVerifiedAtMs = null,
                profileState = WebSessionState.INITIALIZING.name,
                webviewProviderVersion = "130.0.0.0",
                lastErrorCode = null,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            ),
        )
        dao.upsert(
            SessionProfileEntity(
                id = "sp-upg",
                accountId = "acc-upg",
                profileHandle = upgradedHandle,
                isolationMode = "webview_multi_profile",
                isolationVerified = true,
                originUrl = "https://muse.ai/",
                lastVerifiedAtMs = 999L,
                profileState = WebSessionState.READY.name,
                webviewProviderVersion = "130.0.0.0",
                lastErrorCode = null,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            ),
        )

        val (manager, _, _) = buildHarness(callbackScope = backgroundScope, store = store, dao = dao)
        val report = manager.initializeAndReconcile()

        assertEquals(1, report.recoveredInterruptedInitCount)
        assertEquals(1, report.retriedDeletionsSucceeded)
        assertEquals(setOf(purgeableOrphan), report.purgedOrphanHandles)
        assertEquals(setOf(busyOrphan), report.orphanedStoreHandles)
        assertTrue("Busy orphan must have its storage wiped when deletion is deferred", busyOrphan in store.clearedHandles)
        assertFalse(store.profileExists(purgeableOrphan))
        assertTrue(report.providerChanged)

        // RT-006: provider upgrade MUST update stored version and reset stale isolationVerified!
        val upgradedRow = dao.findByAccountId("acc-upg")
        assertEquals("132.0.6834.163", upgradedRow?.webviewProviderVersion)
        assertEquals(false, upgradedRow?.isolationVerified)
        assertNull(upgradedRow?.lastVerifiedAtMs)

        // Busy quarantined orphan MUST NEVER be assigned to a new account
        val newProfile = manager.ensureProfileForAccount("acc-fresh", "https://muse.ai/").getOrThrow()
        assertNotEquals(busyOrphan, newProfile.profileHandle)
    }

    // === RT-006 Regression: Runtime reconcile preserves live active session ===
    @Test
    fun runtimeReconcilePreservesLiveActiveSessionWhileSuspendingStaleRows() = runTest {
        val dao = InMemorySessionProfileDao()
        val store = FakeProfileStoreGateway()
        val host = RecordingSessionHostPort()
        val (manager, _, _) = buildHarness(callbackScope = backgroundScope, store = store, dao = dao, host = host)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        assertTrue(manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy) is WebSessionSwitchResult.Activated)

        // Inject a stale ACTIVE row from a dead process for ACCOUNT_B
        val staleB = OpaqueProfileHandle.generate()
        store.profiles.add(staleB)
        dao.upsert(
            SessionProfileEntity(
                id = "sp-b",
                accountId = "ACCOUNT_B",
                profileHandle = staleB,
                isolationMode = "webview_multi_profile",
                isolationVerified = false,
                originUrl = null,
                lastVerifiedAtMs = null,
                profileState = WebSessionState.ACTIVE.name,
                webviewProviderVersion = "132.0.6834.163",
                lastErrorCode = null,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            ),
        )

        manager.initializeAndReconcile(forceRefreshCapability = true)
        assertEquals(WebSessionState.ACTIVE.name, dao.findByAccountId("ACCOUNT_A")?.profileState)
        assertEquals(WebSessionState.SUSPENDED.name, dao.findByAccountId("ACCOUNT_B")?.profileState)
    }

    // === RT-005 Regression: Deny switching into ERROR/INITIALIZING/missing-store until explicit recovery ===
    @Test
    fun switchToAccountDeniesInitializingErrorOrMissingStoreUntilExplicitRecovery() = runTest {
        val dao = InMemorySessionProfileDao()
        val store = FakeProfileStoreGateway()
        val (manager, _, _) = buildHarness(callbackScope = backgroundScope, store = store, dao = dao)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        manager.recordIsolationVerificationResult(listOf("ACCOUNT_A"), passed = true, summary = "ok")
        assertTrue(dao.findByAccountId("ACCOUNT_A")?.isolationVerified == true)

        // Simulate missing ProfileStore container on disk
        store.profiles.remove(profileA.profileHandle)
        val deniedSwitch = manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy)
        assertTrue(deniedSwitch is WebSessionSwitchResult.Denied)
        assertEquals(WebSessionState.ERROR.name, dao.findByAccountId("ACCOUNT_A")?.profileState)
        assertEquals(false, dao.findByAccountId("ACCOUNT_A")?.isolationVerified)

        // Subsequent switch into ERROR state MUST ALSO fail closed
        assertTrue(manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy) is WebSessionSwitchResult.Denied)

        // Explicit recovery resets isolationVerified=false and restores READY state
        val recovered = manager.recoverAccountProfile("ACCOUNT_A").getOrThrow()
        assertEquals(WebSessionState.READY, recovered.state)
        assertFalse(recovered.isolationVerified)
        assertTrue(manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy) is WebSessionSwitchResult.Activated)
    }

    // === RT-003 + RT-010 Regression: Host renderer crash & SSL rejection callbacks run serialized, persist Room/audit & refresh diagnostics ===
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun hostRendererCrashAndSslRejectionCallbacksTransitionRoomEmitAuditAndUpdateDiagnostics() = runTest {
        val dao = InMemorySessionProfileDao()
        val host = RecordingSessionHostPort()
        val (manager, logger, _) = buildHarness(callbackScope = this, dao = dao, host = host)
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))

        val profileA = manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        assertTrue(manager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy) is WebSessionSwitchResult.Activated)

        // Trigger SSL rejection via real host callback lambda (RT-010)
        host.lastOnSslRejected?.invoke(3)
        advanceUntilIdle()
        assertEquals(
            "diag=${manager.diagnostics.value}, events=${logger.recentEntries.value}",
            "ERR_SSL_REJECTED_3",
            manager.diagnostics.value.lastErrorCode,
        )
        assertTrue(logger.recentEntries.value.any { it.redactedSummary.contains("ERR_SSL_REJECTED_3") })

        // Trigger renderer crash via real host callback lambda (RT-003)
        host.lastOnRendererCrash?.invoke(profileA.profileHandle, true)
        advanceUntilIdle()
        assertNull(manager.activeSessionOrNull())
        assertNull(host.activeProfileHandle)
        assertEquals(WebSessionState.ERROR.name, dao.findByAccountId("ACCOUNT_A")?.profileState)
        assertEquals("ERR_RENDERER_CRASHED", manager.diagnostics.value.lastErrorCode)
        assertTrue(logger.recentEntries.value.any { it.event == WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED })
    }

    // === RT-007 + RT-008 Regression: Navigation/SSRF/UserInfo/Backslash/Release-Debug hardening ===
    @Test
    fun navigationGuardBlocksUntrustedOriginsUserInfoBackslashesLoopbackSsrfAndReleaseDebugging() {
        val policy = WebSessionPolicy.strictProduction(setOf("muse.ai"))
        assertTrue(WebNavigationGuard.evaluate("https://muse.ai/chat", policy) is NavigationDecision.Allow)
        assertTrue(WebNavigationGuard.evaluate("https://app.muse.ai/chat", policy) is NavigationDecision.Allow)
        assertTrue(WebNavigationGuard.evaluate("http://muse.ai/chat", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluate("file:///etc/hosts", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluate("javascript:alert(1)", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluate("https://evil.example.com/", policy) is NavigationDecision.Deny)
        // RT-007: userinfo & backslashes MUST be denied
        assertTrue(WebNavigationGuard.evaluate("https://user:pass@muse.ai/chat", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluate("https://muse.ai\\@evil.com/", policy) is NavigationDecision.Deny)
        // RT-007: subresource SSRF to loopback & private IPs MUST be denied in production
        assertTrue(WebNavigationGuard.evaluateSubresource("http://127.0.0.1:1080/api", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluateSubresource("https://127.0.0.1:8443/api", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluateSubresource("https://localhost/admin", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluateSubresource("https://192.168.1.1/", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluateSubresource("https://169.254.169.254/latest", policy) is NavigationDecision.Deny)
        assertTrue(WebNavigationGuard.evaluateSubresource("https://cdn.muse.ai/app.js", policy) is NavigationDecision.Allow)
        // RT-008: release builds MUST force debugging false even if caller passes allowDebugging=true
        val debugPolicy = policy.copy(allowDebugging = true)
        assertFalse(StrictWebViewConfigurator.resolveDebuggingEnabled(isAppDebuggable = false, policy = debugPolicy))
        assertTrue(StrictWebViewConfigurator.resolveDebuggingEnabled(isAppDebuggable = true, policy = debugPolicy))
    }

    // === RT-011 Regression: Redaction covers #fragment, API keys, proxy creds, raw handles even without Rust bridge ===
    @Test
    fun auditLoggerRedactsFragmentsApiKeysProxyCredsAndHandlesWithoutRustBridge() = runTest {
        val logger = WebSessionAuditLogger(rustBridge = null, auditEventDao = null)
        val rawHandle = OpaqueProfileHandle.generate()
        val entry = logger.record(
            WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
            "Failed https://muse.ai/cb?code=secret123#access_token=jwt_frag_999 " +
                "Cookie: sid=topsecret Authorization: Bearer abc.def.ghi " +
                "x-api-key: sk-proj-1234567890abcdef1234 socks5://alice:pw99@127.0.0.1:1080 handle=$rawHandle",
        )
        assertFalse(entry.redactedSummary.contains("secret123"))
        assertFalse(entry.redactedSummary.contains("jwt_frag_999"))
        assertFalse(entry.redactedSummary.contains("topsecret"))
        assertFalse(entry.redactedSummary.contains("abc.def.ghi"))
        assertFalse(entry.redactedSummary.contains("sk-proj-1234567890"))
        assertFalse(entry.redactedSummary.contains("pw99"))
        assertFalse(entry.redactedSummary.contains(rawHandle))
        assertEquals("[REDACTED_ID]", redactOpaqueIdentifier("hamza@work.com"))
        assertEquals("ERR_PROFILE_BIND_MISMATCH", sanitizeErrorCode("ERR_PROFILE_BIND_MISMATCH: expected $rawHandle"))
        assertEquals("ERR_SESSION_INTERNAL", sanitizeErrorCode("unexpected message with secret=123"))
    }

    // === RT-012 + RT-013 Regression: Startup reconciliation barrier, unknown account rejection & persisted verification timestamp ===
    @Test
    fun startupBarrierAutoReconcilesUnknownAccountRejectedAndVerificationTimestampHydrated() = runTest {
        val dao = InMemorySessionProfileDao()
        val store = FakeProfileStoreGateway()
        val orphan = OpaqueProfileHandle.generate()
        store.profiles.add(orphan)

        val validAccounts = setOf("ACCOUNT_A")
        val (manager, _, _) = buildHarness(
            callbackScope = backgroundScope,
            store = store,
            dao = dao,
            accountExists = { it in validAccounts },
        )

        // RT-013: Unknown account fails cleanly with ERR_ACCOUNT_NOT_FOUND
        val unknownRes = manager.ensureProfileForAccount("GHOST_ACCOUNT", "https://muse.ai/")
        assertTrue(unknownRes.isFailure)
        assertEquals("ERR_ACCOUNT_NOT_FOUND", unknownRes.exceptionOrNull()?.message)

        // RT-012: Startup barrier already ran during the first call above -> orphan was auto-purged!
        assertFalse(store.profileExists(orphan))

        // RT-013: Verification timestamp hydrates from Room after simulated process restart
        manager.ensureProfileForAccount("ACCOUNT_A", "https://muse.ai/").getOrThrow()
        manager.recordIsolationVerificationResult(listOf("ACCOUNT_A"), passed = true, summary = "verified")
        val savedTs = manager.diagnostics.value.lastIsolationVerifiedAtMs
        assertTrue((savedTs ?: 0L) > 0L)

        // Fresh WebSessionManager simulating process restart with same Room DAO
        val (restartedManager, _, _) = buildHarness(
            callbackScope = backgroundScope,
            store = store,
            dao = dao,
            accountExists = { it in validAccounts },
        )
        restartedManager.initializeAndReconcile()
        assertEquals(savedTs, restartedManager.diagnostics.value.lastIsolationVerifiedAtMs)
    }

    @Test
    fun crossAccountIsolationAssertionsDetectAnyForeignMarkerLeakage() {
        val markersA = IsolationMarkerSet.generateRandom("ACCOUNT_A")
        val markersB = IsolationMarkerSet.generateRandom("ACCOUNT_B")

        val cleanB = StorageProbeSnapshot(
            accountId = "ACCOUNT_B",
            profileHandle = "odp_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            documentCookie = "orbit_js=${markersB.cookieMarker}; orbit_sec=${markersB.secureCookieMarker}",
            serverSeenCookieHeader = "orbit_js=${markersB.cookieMarker}; orbit_httponly=${markersB.httpOnlyCookieMarker}; orbit_sec=${markersB.secureCookieMarker}",
            localStorageValue = markersB.localStorageMarker,
            sessionStorageValue = markersB.sessionStorageMarker,
            indexedDbValue = markersB.indexedDbMarker,
            cacheStorageValue = markersB.cacheStorageMarker,
            httpCacheValue = markersB.httpCacheMarker,
            serviceWorkerSupported = true,
            serviceWorkerRegistered = true,
            serviceWorkerScopeMarker = "ACCOUNT_B",
        )
        assertTrue(
            IsolationSecurityAssertions.assertNoCrossAccountLeakage(
                observerSnapshot = cleanB,
                expectedOwnMarkers = markersB,
                foreignMarkers = markersA,
                foreignProfileHandle = "odp_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                requireHttpsStorage = true,
            ).isEmpty(),
        )

        val leakedB = cleanB.copy(
            serverSeenCookieHeader = "${cleanB.serverSeenCookieHeader}; orbit_httponly=${markersA.httpOnlyCookieMarker}",
        )
        val violations = IsolationSecurityAssertions.assertNoCrossAccountLeakage(
            observerSnapshot = leakedB,
            expectedOwnMarkers = markersB,
            foreignMarkers = markersA,
            foreignProfileHandle = "odp_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            requireHttpsStorage = true,
        )
        assertTrue(violations.any { it.contains("HttpOnly") })
    }
}
