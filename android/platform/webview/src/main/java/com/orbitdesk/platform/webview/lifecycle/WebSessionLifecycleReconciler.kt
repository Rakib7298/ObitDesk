package com.orbitdesk.platform.webview.lifecycle

import com.orbitdesk.core.database.dao.SessionProfileDao
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticEvent
import com.orbitdesk.platform.webview.diagnostics.redactOpaqueIdentifier
import com.orbitdesk.platform.webview.profile.OpaqueProfileHandle
import com.orbitdesk.platform.webview.profile.WebProfileStoreGateway
import com.orbitdesk.platform.webview.session.WebSessionState

data class ReconciliationReport(
    val recoveredInterruptedInitCount: Int,
    val retriedDeletionsSucceeded: Int,
    val retriedDeletionsPending: Int,
    val purgedOrphanHandles: Set<String>,
    val orphanedStoreHandles: Set<String>,
    val missingStoreProfilesFlagged: Int,
    val providerChanged: Boolean,
)

/**
 * Startup, process-death, force-stop, reboot, and WebView provider-update reconciler.
 * Guarantees Room metadata and AndroidX `ProfileStore` never silently diverge:
 * - Preserves a live active session during runtime revalidation (`liveActiveProfileHandle`).
 * - Invalidates stale `isolation_verified` flags & updates stored provider version on WebView upgrade.
 * - Scrubs & purges orphaned `odp_*` profiles on cold startup so deleted-account data never persists on disk,
 *   and quarantines any busy orphans without ever reassigning them.
 */
class WebSessionLifecycleReconciler(
    private val sessionProfileDao: SessionProfileDao,
    private val storeGateway: WebProfileStoreGateway,
    private val auditLogger: WebSessionAuditLogger,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun reconcile(
        capability: WebSessionCapability,
        liveActiveProfileHandle: String? = null,
    ): ReconciliationReport {
        val persisted = sessionProfileDao.findAll()
        if (!capability.webSessionsAllowed) {
            auditLogger.record(
                WebSessionDiagnosticEvent.CAPABILITY_UNAVAILABLE,
                "WebView MULTI_PROFILE unavailable (${capability.status}); web sessions disabled",
            )
            return ReconciliationReport(
                recoveredInterruptedInitCount = 0,
                retriedDeletionsSucceeded = 0,
                retriedDeletionsPending = 0,
                purgedOrphanHandles = emptySet(),
                orphanedStoreHandles = emptySet(),
                missingStoreProfilesFlagged = 0,
                providerChanged = false,
            )
        }

        val storeHandles = storeGateway.listAllProfileHandles().toSet()
        val knownHandles = persisted.map { it.profileHandle }.toSet()

        // Any ProfileStore handle not tracked in Room is an orphan (NEVER reused).
        // On cold start (no live active session), scrub and purge valid `odp_*` orphans so
        // deleted/cascaded account data cannot persist indefinitely on disk (RT-004).
        val detectedOrphans = storeHandles - knownHandles
        val purgedOrphans = linkedSetOf<String>()
        val remainingOrphans = linkedSetOf<String>()
        for (orphan in detectedOrphans) {
            if (liveActiveProfileHandle == null && OpaqueProfileHandle.isValid(orphan)) {
                // Attempt cold-start deletion FIRST without loading `getProfile(orphan)` into Chromium memory!
                if (storeGateway.deleteProfile(orphan)) {
                    purgedOrphans += orphan
                    auditLogger.record(
                        WebSessionDiagnosticEvent.PROFILE_DELETED,
                        "Purged orphaned isolated profile ${redactOpaqueIdentifier(orphan)} during cold reconciliation",
                    )
                } else {
                    storeGateway.clearProfileData(orphan)
                    remainingOrphans += orphan
                }
            } else {
                remainingOrphans += orphan
            }
        }
        if (remainingOrphans.isNotEmpty()) {
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED,
                "Quarantined ${remainingOrphans.size} unpurged orphaned WebView profile(s); never reassigned",
                severity = "warn",
            )
        }

        var recoveredInit = 0
        var deletionsOk = 0
        var deletionsPending = 0
        var missingFlagged = 0
        var providerChanged = false
        val now = clockMs()

        for (row in persisted) {
            val currentProviderVer = capability.providerVersionName
            if (!row.webviewProviderVersion.isNullOrBlank() &&
                !currentProviderVer.isNullOrBlank() &&
                row.webviewProviderVersion != currentProviderVer
            ) {
                providerChanged = true
                sessionProfileDao.invalidateVerificationForProviderChange(
                    accountId = row.accountId,
                    providerVersion = currentProviderVer,
                    updatedAtMs = now,
                )
                auditLogger.record(
                    WebSessionDiagnosticEvent.PROFILE_SUSPENDED,
                    "WebView provider upgraded for ${redactOpaqueIdentifier(row.accountId)}; re-verification required",
                    severity = "warn",
                )
            }

            if (!OpaqueProfileHandle.isValid(row.profileHandle)) {
                sessionProfileDao.updateProfileState(
                    accountId = row.accountId,
                    profileState = WebSessionState.ERROR.name,
                    lastErrorCode = "ERR_CORRUPT_PROFILE_METADATA",
                    updatedAtMs = now,
                )
                missingFlagged++
                continue
            }

            when (row.profileState) {
                WebSessionState.DELETING.name -> {
                    // Delete FIRST on cold start without instantiating getProfile() in Chromium memory.
                    if (storeGateway.deleteProfile(row.profileHandle)) {
                        sessionProfileDao.deleteByAccountId(row.accountId)
                        deletionsOk++
                        auditLogger.record(
                            WebSessionDiagnosticEvent.PROFILE_DELETED,
                            "Completed pending deletion of ${redactOpaqueIdentifier(row.profileHandle)}",
                        )
                    } else {
                        storeGateway.clearProfileData(row.profileHandle)
                        deletionsPending++
                    }
                }

                WebSessionState.INITIALIZING.name -> {
                    // Process died mid-initialization; enter safe ERROR recovery state.
                    sessionProfileDao.updateProfileState(
                        accountId = row.accountId,
                        profileState = WebSessionState.ERROR.name,
                        lastErrorCode = "ERR_INTERRUPTED_INITIALIZATION",
                        updatedAtMs = now,
                    )
                    recoveredInit++
                    auditLogger.record(
                        WebSessionDiagnosticEvent.PROFILE_INITIALIZATION_FAILED,
                        "Recovered interrupted init for ${redactOpaqueIdentifier(row.accountId)}",
                    )
                }

                WebSessionState.ACTIVE.name -> {
                    if (row.profileHandle !in storeHandles) {
                        sessionProfileDao.updateProfileState(
                            accountId = row.accountId,
                            profileState = WebSessionState.ERROR.name,
                            lastErrorCode = "ERR_PROFILE_MISSING_FROM_STORE",
                            updatedAtMs = now,
                        )
                        missingFlagged++
                    } else if (liveActiveProfileHandle != null && row.profileHandle == liveActiveProfileHandle) {
                        // Currently attached in this live process -> preserve ACTIVE state (RT-006).
                    } else {
                        // Stale ACTIVE row from a previous dead process -> transition safely to SUSPENDED.
                        sessionProfileDao.updateProfileState(
                            accountId = row.accountId,
                            profileState = WebSessionState.SUSPENDED.name,
                            lastErrorCode = null,
                            updatedAtMs = now,
                        )
                    }
                }

                else -> {
                    if (row.profileHandle !in storeHandles && row.profileState != WebSessionState.DELETED.name) {
                        sessionProfileDao.updateProfileState(
                            accountId = row.accountId,
                            profileState = WebSessionState.ERROR.name,
                            lastErrorCode = "ERR_PROFILE_MISSING_FROM_STORE",
                            updatedAtMs = now,
                        )
                        missingFlagged++
                    }
                }
            }
        }

        return ReconciliationReport(
            recoveredInterruptedInitCount = recoveredInit,
            retriedDeletionsSucceeded = deletionsOk,
            retriedDeletionsPending = deletionsPending,
            purgedOrphanHandles = purgedOrphans,
            orphanedStoreHandles = remainingOrphans,
            missingStoreProfilesFlagged = missingFlagged,
            providerChanged = providerChanged,
        )
    }
}
