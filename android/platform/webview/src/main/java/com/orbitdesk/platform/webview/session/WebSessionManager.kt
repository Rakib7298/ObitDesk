package com.orbitdesk.platform.webview.session

import com.orbitdesk.core.database.dao.SessionProfileDao
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import com.orbitdesk.platform.webview.capability.WebViewCapabilityDetector
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticEvent
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticsSnapshot
import com.orbitdesk.platform.webview.diagnostics.WebSessionPerfMetrics
import com.orbitdesk.platform.webview.diagnostics.redactOpaqueIdentifier
import com.orbitdesk.platform.webview.diagnostics.sanitizeErrorCode
import com.orbitdesk.platform.webview.lifecycle.ReconciliationReport
import com.orbitdesk.platform.webview.lifecycle.WebSessionLifecycleReconciler
import com.orbitdesk.platform.webview.profile.OwnershipValidationResult
import com.orbitdesk.platform.webview.profile.WebProfileManager
import com.orbitdesk.platform.webview.profile.WebSessionProfile
import com.orbitdesk.platform.webview.security.NavigationDecision
import com.orbitdesk.platform.webview.security.WebNavigationGuard
import com.orbitdesk.platform.webview.security.WebSessionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serialized, fail-closed coordinator for OrbitDesk multi-account isolated WebView sessions.
 *
 * All state-mutating operations — including asynchronous WebView callbacks (`onRendererCrash`,
 * `onSslRejected`, `onPageLoaded`) — run serialized under [operationMutex] with generation guards
 * and an automatic cold-start reconciliation barrier.
 */
class WebSessionManager(
    private val capabilityDetector: WebViewCapabilityDetector,
    private val profileManager: WebProfileManager,
    private val reconciler: WebSessionLifecycleReconciler,
    private val hostPort: WebSessionHostPort,
    private val sessionProfileDao: SessionProfileDao,
    private val auditLogger: WebSessionAuditLogger,
    private val callbackScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val operationMutex = Mutex()

    @Volatile
    private var activeSession: ActiveWebSession? = null
    private var sessionGeneration: Long = 0L
    private var startupReconciled: Boolean = false
    private var lastErrorCode: String? = null
    private var lastIsolationVerifiedAtMs: Long? = null
    private var orphanCount: Int = 0
    private var perfMetrics = WebSessionPerfMetrics()

    private val _diagnostics = MutableStateFlow(WebSessionDiagnosticsSnapshot())
    val diagnostics: StateFlow<WebSessionDiagnosticsSnapshot> = _diagnostics.asStateFlow()

    suspend fun initializeAndReconcile(forceRefreshCapability: Boolean = false): ReconciliationReport =
        operationMutex.withLock {
            val capability = capabilityDetector.detect(forceRefresh = forceRefreshCapability)
            reconcileLocked(capability)
        }

    suspend fun currentCapability(forceRefresh: Boolean = false): WebSessionCapability =
        capabilityDetector.detect(forceRefresh = forceRefresh)

    fun activeSessionOrNull(): ActiveWebSession? = activeSession

    /**
     * Create or resolve an isolated profile bound exclusively to [accountId].
     * Fails closed if `MULTI_PROFILE` is unsupported.
     */
    suspend fun ensureProfileForAccount(
        accountId: String,
        originUrl: String?,
    ): Result<WebSessionProfile> = operationMutex.withLock {
        val capability = capabilityDetector.detect()
        ensureStartupReconciledLocked(capability)
        if (!capability.webSessionsAllowed) {
            lastErrorCode = sanitizeErrorCode("ERR_CAPABILITY_${capability.status.name}")
            auditLogger.record(
                WebSessionDiagnosticEvent.CAPABILITY_UNAVAILABLE,
                "Blocked profile creation for ${redactOpaqueIdentifier(accountId)}: ${capability.status}",
            )
            refreshSnapshotLocked(capability)
            return@withLock Result.failure(IllegalStateException(lastErrorCode ?: "ERR_CAPABILITY_UNAVAILABLE"))
        }

        val startMs = clockMs()
        val result = profileManager.getOrCreateForAccount(
            accountId = accountId,
            originUrl = originUrl,
            providerVersion = capability.providerVersionName,
        )
        val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
        if (result.isSuccess) {
            perfMetrics = perfMetrics.copy(lastProfileCreateMs = elapsed)
        } else {
            lastErrorCode = sanitizeErrorCode(result.exceptionOrNull()?.message) ?: "ERR_PROFILE_CREATE"
        }
        refreshSnapshotLocked(capability)
        result
    }

    /**
     * Explicit recovery for a profile in `ERROR`, `INITIALIZING`, or `REAUTH_REQUIRED` state (RT-005).
     */
    suspend fun recoverAccountProfile(accountId: String): Result<WebSessionProfile> =
        operationMutex.withLock {
            val capability = capabilityDetector.detect()
            ensureStartupReconciledLocked(capability)
            if (!capability.webSessionsAllowed) {
                val code = sanitizeErrorCode("ERR_CAPABILITY_${capability.status.name}") ?: "ERR_CAPABILITY_UNAVAILABLE"
                lastErrorCode = code
                refreshSnapshotLocked(capability)
                return@withLock Result.failure(IllegalStateException(code))
            }
            if (activeSession?.accountId == accountId) {
                hostPort.suspendActiveView(clearHistory = true)
                hostPort.detachAndDestroyActiveView()
                activeSession = null
                sessionGeneration++
            }
            val result = profileManager.recoverForAccount(
                accountId = accountId,
                providerVersion = capability.providerVersionName,
            )
            if (result.isFailure) {
                lastErrorCode = sanitizeErrorCode(result.exceptionOrNull()?.message) ?: "ERR_PROFILE_RECOVERY_FAILED"
            } else {
                lastErrorCode = null
            }
            refreshSnapshotLocked(capability)
            result
        }

    /**
     * Strict 10-step serialized account switching protocol:
     * 1. Validate capability (`SUPPORTED`) & destination URL against [policy].
     * 2. Validate destination account profile ownership & attachable state.
     * 3. Suspend current active WebView session.
     * 4. Detach & destroy previous WebView.
     * 5. Clear old profile-bound references.
     * 6. Resolve destination profile.
     * 7. Attach destination profile BEFORE loading any URL.
     * 8. Verify attached profile matches destination handle.
     * 9. Load destination URL.
     * 10. Persist `ACTIVE` state and emit redacted audit event.
     */
    suspend fun switchToAccount(
        accountId: String,
        destinationUrl: String,
        policy: WebSessionPolicy,
        expectedProfileHandle: String? = null,
    ): WebSessionSwitchResult = operationMutex.withLock {
        val switchStartMs = clockMs()
        val capability = capabilityDetector.detect()
        ensureStartupReconciledLocked(capability)

        // Step 1: Fail-closed capability & URL validation
        if (!capability.webSessionsAllowed) {
            val code = sanitizeErrorCode("ERR_CAPABILITY_${capability.status.name}") ?: "ERR_CAPABILITY_UNAVAILABLE"
            lastErrorCode = code
            auditLogger.record(
                WebSessionDiagnosticEvent.CAPABILITY_UNAVAILABLE,
                "Switch denied for ${redactOpaqueIdentifier(accountId)}: ${capability.explanation}",
            )
            refreshSnapshotLocked(capability)
            return@withLock WebSessionSwitchResult.Denied(code, capability.explanation)
        }

        val navDecision = WebNavigationGuard.evaluate(destinationUrl, policy)
        if (navDecision is NavigationDecision.Deny) {
            val code = "ERR_NAVIGATION_DENIED"
            lastErrorCode = code
            auditLogger.record(
                WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
                "Navigation blocked for ${redactOpaqueIdentifier(accountId)}: ${navDecision.reason}",
            )
            refreshSnapshotLocked(capability)
            return@withLock WebSessionSwitchResult.Denied(code, navDecision.reason)
        }

        auditLogger.record(
            WebSessionDiagnosticEvent.SESSION_SWITCH_STARTED,
            "Switching session to ${redactOpaqueIdentifier(accountId)}",
        )

        // Step 2: Validate destination profile ownership & attachable state
        val ownership = profileManager.validateOwnership(accountId, expectedProfileHandle)
        if (ownership is OwnershipValidationResult.Denied) {
            lastErrorCode = sanitizeErrorCode(ownership.errorCode) ?: "ERR_OWNERSHIP_DENIED"
            auditLogger.record(
                WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
                "Ownership rejected for ${redactOpaqueIdentifier(accountId)}: ${ownership.errorCode}",
            )
            refreshSnapshotLocked(capability)
            return@withLock WebSessionSwitchResult.Denied(ownership.errorCode, ownership.reason)
        }
        val destinationProfile = (ownership as OwnershipValidationResult.Valid).profile

        // Steps 3, 4 & 5: Suspend, detach, destroy old WebView & release profile-bound refs
        val previous = activeSession
        if (previous != null) {
            hostPort.suspendActiveView(clearHistory = policy.clearHistoryOnSuspend)
            hostPort.detachAndDestroyActiveView()
            profileManager.updateState(previous.accountId, WebSessionState.SUSPENDED)
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_SUSPENDED,
                "Suspended profile ${redactOpaqueIdentifier(previous.profileHandle)} for ${redactOpaqueIdentifier(previous.accountId)}",
            )
            activeSession = null
        } else {
            hostPort.detachAndDestroyActiveView()
        }

        val targetGeneration = ++sessionGeneration

        // Steps 6, 7, 8 & 9: Attach destination profile, verify binding, and load URL ONLY after verification
        val attachResult = hostPort.attachProfileAndLoad(
            profileHandle = destinationProfile.profileHandle,
            url = destinationUrl,
            policy = policy,
            onRendererCrash = { crashedHandle, didCrash ->
                callbackScope.launch {
                    onRendererTerminated(
                        accountId = accountId,
                        crashedHandle = crashedHandle,
                        didCrash = didCrash,
                        expectedGeneration = targetGeneration,
                    )
                }
            },
            onSslRejected = { sslErrorCode ->
                callbackScope.launch {
                    onSslErrorRejected(
                        accountId = accountId,
                        sslErrorCode = sslErrorCode,
                        expectedGeneration = targetGeneration,
                    )
                }
            },
            onPageLoaded = { loadMs ->
                callbackScope.launch {
                    onPageLoadCompleted(
                        loadDurationMs = loadMs,
                        expectedGeneration = targetGeneration,
                    )
                }
            },
        )

        if (attachResult.isFailure) {
            val code = sanitizeErrorCode(attachResult.exceptionOrNull()?.message) ?: "ERR_ATTACH_FAILED"
            lastErrorCode = code
            profileManager.updateState(accountId, WebSessionState.ERROR, code)
            auditLogger.record(
                WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
                "Failed attaching profile ${redactOpaqueIdentifier(destinationProfile.profileHandle)}: $code",
            )
            refreshSnapshotLocked(capability)
            return@withLock WebSessionSwitchResult.Denied(code, "Failed to bind isolated WebView profile")
        }

        val boundHandle = attachResult.getOrNull()
        if (boundHandle != destinationProfile.profileHandle || hostPort.activeProfileHandle != destinationProfile.profileHandle) {
            hostPort.detachAndDestroyActiveView()
            val code = "ERR_POST_ATTACH_VERIFICATION_FAILED"
            lastErrorCode = code
            profileManager.updateState(accountId, WebSessionState.ERROR, code)
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED,
                "Post-attach handle verification failed for ${redactOpaqueIdentifier(accountId)}",
            )
            refreshSnapshotLocked(capability)
            return@withLock WebSessionSwitchResult.Denied(code, "Attached profile did not match account owner")
        }

        // Step 10: Persist ACTIVE state & publish metrics
        val now = clockMs()
        val elapsedMs = (now - switchStartMs).coerceAtLeast(0L)
        profileManager.updateState(accountId, WebSessionState.ACTIVE, null)
        val activated = ActiveWebSession(
            accountId = accountId,
            profileHandle = destinationProfile.profileHandle,
            currentUrl = destinationUrl,
            state = WebSessionState.ACTIVE,
            activatedAtMs = now,
        )
        activeSession = activated
        lastErrorCode = null
        perfMetrics = perfMetrics.copy(lastSwitchMs = elapsedMs)

        auditLogger.record(
            WebSessionDiagnosticEvent.PROFILE_ACTIVATED,
            "Activated profile ${redactOpaqueIdentifier(destinationProfile.profileHandle)} for ${redactOpaqueIdentifier(accountId)}",
        )
        auditLogger.record(
            WebSessionDiagnosticEvent.SESSION_SWITCH_COMPLETED,
            "Switch completed for ${redactOpaqueIdentifier(accountId)} in ${elapsedMs}ms",
        )
        refreshSnapshotLocked(capability)
        WebSessionSwitchResult.Activated(activated, elapsedMs)
    }

    /**
     * Safely suspends and detaches active WebView on Activity stop/backgrounding/recreation.
     */
    suspend fun suspendActiveSession(clearHistory: Boolean = true) = operationMutex.withLock {
        val current = activeSession
        sessionGeneration++
        hostPort.suspendActiveView(clearHistory = clearHistory)
        hostPort.detachAndDestroyActiveView()
        if (current != null) {
            profileManager.updateState(current.accountId, WebSessionState.SUSPENDED)
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_SUSPENDED,
                "Suspended active session for ${redactOpaqueIdentifier(current.accountId)}",
            )
            activeSession = null
        }
        refreshSnapshotLocked(capabilityDetector.detect())
    }

    /**
     * Safe account logout / deletion — tears down WebView first if account is actively browsing,
     * scrubs all profile storage, then deletes `ProfileStore` profile and Room metadata.
     */
    suspend fun removeAccountProfile(accountId: String): Result<Unit> = operationMutex.withLock {
        val capability = capabilityDetector.detect()
        ensureStartupReconciledLocked(capability)
        val current = activeSession
        if (current?.accountId == accountId) {
            sessionGeneration++
            hostPort.suspendActiveView(clearHistory = true)
            hostPort.detachAndDestroyActiveView()
            activeSession = null
        }
        val result = profileManager.deleteProfileForAccount(accountId)
        if (result.isFailure) {
            lastErrorCode = sanitizeErrorCode(result.exceptionOrNull()?.message) ?: "ERR_PROFILE_DELETE_FAILED"
        }
        refreshSnapshotLocked(capability)
        result
    }

    /**
     * Coordinated account removal ensuring WebView profile wipe & deletion always precede
     * deleting the parent `accounts` row (preventing uncoordinated `ON DELETE CASCADE` orphaning).
     */
    suspend fun removeAccountSafely(
        accountId: String,
        deleteAccountRecord: suspend (String) -> Unit,
    ): Result<Unit> {
        val profileDeletion = removeAccountProfile(accountId)
        if (profileDeletion.isFailure) {
            return profileDeletion
        }
        return runCatching { deleteAccountRecord(accountId) }
    }

    /**
     * Records a completed isolation self-check result into Room + diagnostics.
     */
    suspend fun recordIsolationVerificationResult(
        accountIds: List<String>,
        passed: Boolean,
        summary: String,
    ) = operationMutex.withLock {
        val now = clockMs()
        if (passed) {
            lastIsolationVerifiedAtMs = now
            accountIds.forEach { id -> profileManager.markIsolationVerified(id, now) }
            lastErrorCode = null
        } else {
            lastErrorCode = "ERR_ISOLATION_VERIFICATION_FAILED"
            auditLogger.record(
                WebSessionDiagnosticEvent.ISOLATION_TEST_FAILED,
                summary,
            )
        }
        refreshSnapshotLocked(capabilityDetector.detect())
    }

    /**
     * Handles WebView renderer termination safely under [operationMutex] without crashing the app.
     */
    suspend fun onRendererTerminated(
        accountId: String,
        crashedHandle: String,
        didCrash: Boolean,
        expectedGeneration: Long? = null,
    ) = operationMutex.withLock {
        if (expectedGeneration != null && expectedGeneration != sessionGeneration) {
            return@withLock
        }
        if (activeSession?.profileHandle == crashedHandle) {
            activeSession = null
        }
        hostPort.detachAndDestroyActiveView()
        val code = if (didCrash) "ERR_RENDERER_CRASHED" else "ERR_RENDERER_KILLED_OOM"
        lastErrorCode = code
        profileManager.updateState(accountId, WebSessionState.ERROR, code)
        auditLogger.record(
            WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
            "WebView renderer terminated ($code) for ${redactOpaqueIdentifier(accountId)}",
        )
        refreshSnapshotLocked(capabilityDetector.detect())
    }

    private suspend fun onSslErrorRejected(
        accountId: String,
        sslErrorCode: Int,
        expectedGeneration: Long,
    ) = operationMutex.withLock {
        if (expectedGeneration != sessionGeneration) return@withLock
        val code = sanitizeErrorCode("ERR_SSL_REJECTED_$sslErrorCode") ?: "ERR_SSL_REJECTED"
        lastErrorCode = code
        auditLogger.record(
            WebSessionDiagnosticEvent.SESSION_SWITCH_FAILED,
            "Blocked untrusted TLS certificate ($code) for ${redactOpaqueIdentifier(accountId)}",
            severity = "error",
        )
        refreshSnapshotLocked(capabilityDetector.detect())
    }

    private suspend fun onPageLoadCompleted(
        loadDurationMs: Long,
        expectedGeneration: Long,
    ) = operationMutex.withLock {
        if (expectedGeneration != sessionGeneration) return@withLock
        perfMetrics = perfMetrics.copy(lastPageLoadMs = loadDurationMs.coerceAtLeast(0L))
        refreshSnapshotLocked(capabilityDetector.detect())
    }

    private suspend fun ensureStartupReconciledLocked(capability: WebSessionCapability) {
        if (!startupReconciled) {
            reconcileLocked(capability)
        }
    }

    private suspend fun reconcileLocked(capability: WebSessionCapability): ReconciliationReport {
        val report = reconciler.reconcile(
            capability = capability,
            liveActiveProfileHandle = activeSession?.profileHandle,
        )
        startupReconciled = true
        orphanCount = report.orphanedStoreHandles.size
        if (report.missingStoreProfilesFlagged > 0 || report.recoveredInterruptedInitCount > 0) {
            lastErrorCode = "ERR_RECONCILIATION_RECOVERY"
        }
        refreshSnapshotLocked(capability)
        return report
    }

    private suspend fun refreshSnapshotLocked(capability: WebSessionCapability) {
        val profiles = sessionProfileDao.findAll()
        val persistedVerifiedAt = profiles.mapNotNull { it.lastVerifiedAtMs }.maxOrNull()
        val effectiveVerifiedAt = listOfNotNull(lastIsolationVerifiedAtMs, persistedVerifiedAt).maxOrNull()
        lastIsolationVerifiedAtMs = effectiveVerifiedAt

        val health = when {
            !capability.webSessionsAllowed -> WebSessionHealth.UNAVAILABLE
            orphanCount > 0 || profiles.any { it.profileState == WebSessionState.ERROR.name } ->
                WebSessionHealth.RECOVERY_REQUIRED
            lastErrorCode != null -> WebSessionHealth.DEGRADED
            else -> WebSessionHealth.HEALTHY
        }

        _diagnostics.value = WebSessionDiagnosticsSnapshot(
            capabilityStatus = capability.status,
            capabilityExplanation = capability.explanation,
            webViewProviderPackage = capability.providerPackage,
            webViewProviderVersion = capability.providerVersionName,
            redactedActiveAccountId = redactOpaqueIdentifier(activeSession?.accountId),
            redactedActiveProfileHandle = redactOpaqueIdentifier(activeSession?.profileHandle),
            sessionHealth = health,
            lastIsolationVerifiedAtMs = effectiveVerifiedAt,
            lastErrorCode = sanitizeErrorCode(lastErrorCode),
            managedProfileCount = profiles.size,
            orphanProfileCount = orphanCount,
            perfMetrics = perfMetrics,
            recentEvents = auditLogger.recentEntries.value,
        )
    }
}
