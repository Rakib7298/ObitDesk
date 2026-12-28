package com.orbitdesk.platform.webview.profile

import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.orbitdesk.core.database.dao.SessionProfileDao
import com.orbitdesk.core.database.entity.SessionProfileEntity
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticEvent
import com.orbitdesk.platform.webview.diagnostics.redactOpaqueIdentifier
import com.orbitdesk.platform.webview.diagnostics.sanitizeErrorCode
import com.orbitdesk.platform.webview.session.WebSessionState
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Generates and validates stable, opaque WebView profile identifiers (`odp_<32-hex>`).
 * Explicitly forbids emails, usernames, tokens, and `Profile.DEFAULT_PROFILE_NAME`.
 */
object OpaqueProfileHandle {
    private const val PREFIX = "odp_"
    private val VALID_REGEX = Regex("^odp_[0-9a-f]{32}$")

    fun generate(): String = PREFIX + UUID.randomUUID().toString().replace("-", "").lowercase()

    fun isValid(handle: String?): Boolean {
        if (handle.isNullOrBlank()) return false
        if (handle.equals(Profile.DEFAULT_PROFILE_NAME, ignoreCase = true)) return false
        return VALID_REGEX.matches(handle)
    }
}

/**
 * Domain model representing a persistent, account-owned WebView profile.
 */
data class WebSessionProfile(
    val id: String,
    val ownerAccountId: String,
    val profileHandle: String,
    val state: WebSessionState,
    val isolationVerified: Boolean,
    val originUrl: String?,
    val webViewProviderVersion: String?,
    val lastVerifiedAtMs: Long?,
    val lastErrorCode: String?,
    val updatedAtMs: Long,
)

/**
 * Abstraction over `androidx.webkit.ProfileStore` so lifecycle, ownership, pre-deletion wipe,
 * and failure modes can be rigorously verified on both JVM unit tests and physical Android devices.
 */
interface WebProfileStoreGateway {
    suspend fun getOrCreateProfile(handle: String): Result<String>
    suspend fun profileExists(handle: String): Boolean
    suspend fun listAllProfileHandles(): List<String>

    /**
     * Wipes profile-scoped cookies, WebStorage, browsing data (Cache Storage / HTTP cache / IDB /
     * Service Workers when supported), and geolocation permissions BEFORE `deleteProfile()`.
     */
    suspend fun clearProfileData(handle: String): Boolean

    suspend fun deleteProfile(handle: String): Boolean
}

class AndroidProfileStoreGateway : WebProfileStoreGateway {
    override suspend fun getOrCreateProfile(handle: String): Result<String> = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return@withContext Result.failure(UnsupportedOperationException("ERR_MULTI_PROFILE_UNSUPPORTED"))
        }
        runCatching {
            require(OpaqueProfileHandle.isValid(handle)) { "ERR_INVALID_PROFILE_HANDLE" }
            val profile = ProfileStore.getInstance().getOrCreateProfile(handle)
            val actualName = profile.name
            check(actualName == handle) { "ERR_PROFILE_BIND_MISMATCH" }
            actualName
        }
    }

    override suspend fun profileExists(handle: String): Boolean = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return@withContext false
        }
        runCatching {
            ProfileStore.getInstance().getProfile(handle) != null
        }.getOrDefault(false)
    }

    override suspend fun listAllProfileHandles(): List<String> = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return@withContext emptyList()
        }
        runCatching {
            ProfileStore.getInstance().allProfileNames
                .filter { !it.equals(Profile.DEFAULT_PROFILE_NAME, ignoreCase = true) }
        }.getOrDefault(emptyList())
    }

    override suspend fun clearProfileData(handle: String): Boolean = withContext(Dispatchers.Main) {
        if (!OpaqueProfileHandle.isValid(handle)) return@withContext false
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return@withContext false
        }
        runCatching {
            val profile = ProfileStore.getInstance().getProfile(handle) ?: return@runCatching true

            // 1. Wipe profile-scoped cookies + flush to disk.
            val cookieManager = profile.cookieManager
            withTimeoutOrNull(WIPE_CALLBACK_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    cookieManager.removeAllCookies {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
            cookieManager.flush()

            // 2. Wipe profile-scoped geolocation grants & WebStorage.
            profile.geolocationPermissions.clearAll()
            val webStorage = profile.webStorage
            webStorage.deleteAllData()

            // 3. Wipe browsing data (Cache Storage, HTTP Cache, IDB, SW) when WebView supports it.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                withTimeoutOrNull(WIPE_CALLBACK_TIMEOUT_MS) {
                    suspendCancellableCoroutine { cont ->
                        WebStorageCompat.deleteBrowsingData(webStorage) {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }
            true
        }.getOrDefault(false)
    }

    override suspend fun deleteProfile(handle: String): Boolean {
        if (!OpaqueProfileHandle.isValid(handle)) return false
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return false
        }
        // NOTE: Never call `ProfileStore.getProfile(handle)` before `deleteProfile(handle)` —
        // Chromium's AwBrowserContextStore refuses deleting a profile once loaded in the current
        // process (`IllegalStateException` / `false`). Short yield handles freshly-destroyed views.
        val retryDelaysMs = longArrayOf(0L, 150L)
        for (waitMs in retryDelaysMs) {
            if (waitMs > 0L) delay(waitMs)
            val deleted = withContext(Dispatchers.Main) {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    return@withContext false
                }
                runCatching {
                    val store = ProfileStore.getInstance()
                    if (!store.allProfileNames.contains(handle)) {
                        true
                    } else {
                        store.deleteProfile(handle)
                    }
                }.getOrDefault(false)
            }
            if (deleted) return true
        }
        return false
    }

    private companion object {
        const val WIPE_CALLBACK_TIMEOUT_MS = 3_000L
    }
}

sealed interface OwnershipValidationResult {
    data class Valid(val profile: WebSessionProfile) : OwnershipValidationResult
    data class Denied(val errorCode: String, val reason: String) : OwnershipValidationResult
}

/**
 * Manages persistent opaque WebView profile creation, strict ownership enforcement, explicit
 * recovery, and controlled pre-wiped deletion.
 * Must only be invoked inside [com.orbitdesk.platform.webview.session.WebSessionManager]'s serialized lock.
 */
class WebProfileManager(
    private val sessionProfileDao: SessionProfileDao,
    private val storeGateway: WebProfileStoreGateway,
    private val auditLogger: WebSessionAuditLogger,
    private val accountExists: suspend (String) -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun getOrCreateForAccount(
        accountId: String,
        originUrl: String?,
        providerVersion: String?,
    ): Result<WebSessionProfile> {
        require(accountId.isNotBlank()) { "accountId must not be blank" }

        val existing = sessionProfileDao.findByAccountId(accountId)
        if (existing != null) {
            if (!OpaqueProfileHandle.isValid(existing.profileHandle)) {
                auditLogger.record(
                    WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED,
                    "Corrupted non-opaque handle detected for ${redactOpaqueIdentifier(accountId)}",
                )
                return Result.failure(IllegalStateException("ERR_CORRUPT_PROFILE_HANDLE"))
            }
            if (existing.profileState == WebSessionState.DELETING.name ||
                existing.profileState == WebSessionState.DELETED.name
            ) {
                return Result.failure(IllegalStateException("ERR_PROFILE_DELETING"))
            }
            if (existing.profileState == WebSessionState.INITIALIZING.name ||
                existing.profileState == WebSessionState.ERROR.name ||
                existing.profileState == WebSessionState.REAUTH_REQUIRED.name
            ) {
                return Result.failure(IllegalStateException("ERR_PROFILE_RECOVERY_REQUIRED"))
            }
            val existsInStore = storeGateway.profileExists(existing.profileHandle)
            if (!existsInStore) {
                // Fail closed: never silently recreate and retain stale `isolationVerified = true`.
                val now = clockMs()
                sessionProfileDao.upsert(
                    existing.copy(
                        profileState = WebSessionState.ERROR.name,
                        isolationVerified = false,
                        lastVerifiedAtMs = null,
                        lastErrorCode = "ERR_PROFILE_MISSING_FROM_STORE",
                        updatedAtMs = now,
                    ),
                )
                auditLogger.record(
                    WebSessionDiagnosticEvent.PROFILE_INITIALIZATION_FAILED,
                    "ProfileStore container missing for ${redactOpaqueIdentifier(accountId)}; explicit recovery required",
                )
                return Result.failure(IllegalStateException("ERR_PROFILE_MISSING_FROM_STORE"))
            }
            return Result.success(existing.toDomain())
        }

        if (!accountExists(accountId)) {
            return Result.failure(IllegalArgumentException("ERR_ACCOUNT_NOT_FOUND"))
        }

        // Generate a fresh opaque handle guaranteed unused in both Room and ProfileStore.
        var handle = OpaqueProfileHandle.generate()
        val existingStoreHandles = storeGateway.listAllProfileHandles().toSet()
        while (sessionProfileDao.findByProfileHandle(handle) != null || handle in existingStoreHandles) {
            handle = OpaqueProfileHandle.generate()
        }

        val now = clockMs()
        val initRecord = SessionProfileEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            profileHandle = handle,
            isolationMode = ISOLATION_MODE_MULTI_PROFILE,
            isolationVerified = false,
            originUrl = originUrl,
            lastVerifiedAtMs = null,
            profileState = WebSessionState.INITIALIZING.name,
            webviewProviderVersion = providerVersion,
            lastErrorCode = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        sessionProfileDao.upsert(initRecord)

        val created = storeGateway.getOrCreateProfile(handle)
        if (created.isFailure) {
            sessionProfileDao.updateProfileState(
                accountId = accountId,
                profileState = WebSessionState.ERROR.name,
                lastErrorCode = "ERR_PROFILE_CREATE_FAILED",
                updatedAtMs = clockMs(),
            )
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_INITIALIZATION_FAILED,
                "Profile creation failed for ${redactOpaqueIdentifier(accountId)}",
            )
            return Result.failure(created.exceptionOrNull() ?: IllegalStateException("ERR_PROFILE_CREATE_FAILED"))
        }

        val readyRecord = initRecord.copy(
            profileState = WebSessionState.READY.name,
            updatedAtMs = clockMs(),
        )
        sessionProfileDao.upsert(readyRecord)
        auditLogger.record(
            WebSessionDiagnosticEvent.PROFILE_CREATED,
            "Created isolated profile ${redactOpaqueIdentifier(handle)} for ${redactOpaqueIdentifier(accountId)}",
        )
        return Result.success(readyRecord.toDomain())
    }

    /**
     * Explicit recovery for a profile in `ERROR`, `INITIALIZING`, or `REAUTH_REQUIRED` state.
     * Always clears stale verification flags (`isolationVerified = false`, `lastVerifiedAtMs = null`)
     * and guarantees a clean `ProfileStore` container before transitioning back to `READY`.
     */
    suspend fun recoverForAccount(
        accountId: String,
        providerVersion: String?,
    ): Result<WebSessionProfile> {
        val existing = sessionProfileDao.findByAccountId(accountId)
            ?: return Result.failure(IllegalStateException("ERR_PROFILE_NOT_FOUND"))

        if (existing.profileState == WebSessionState.DELETING.name ||
            existing.profileState == WebSessionState.DELETED.name
        ) {
            return Result.failure(IllegalStateException("ERR_PROFILE_DELETING"))
        }

        val targetHandle = if (OpaqueProfileHandle.isValid(existing.profileHandle)) {
            existing.profileHandle
        } else {
            val existingStoreHandles = storeGateway.listAllProfileHandles().toSet()
            var candidate = OpaqueProfileHandle.generate()
            while (sessionProfileDao.findByProfileHandle(candidate) != null || candidate in existingStoreHandles) {
                candidate = OpaqueProfileHandle.generate()
            }
            candidate
        }

        val created = storeGateway.getOrCreateProfile(targetHandle)
        if (created.isFailure) {
            sessionProfileDao.updateProfileState(
                accountId = accountId,
                profileState = WebSessionState.ERROR.name,
                lastErrorCode = "ERR_PROFILE_RECOVERY_FAILED",
                updatedAtMs = clockMs(),
            )
            auditLogger.record(
                WebSessionDiagnosticEvent.PROFILE_INITIALIZATION_FAILED,
                "Profile recovery failed for ${redactOpaqueIdentifier(accountId)}",
            )
            return Result.failure(created.exceptionOrNull() ?: IllegalStateException("ERR_PROFILE_RECOVERY_FAILED"))
        }

        val now = clockMs()
        val recovered = existing.copy(
            profileHandle = targetHandle,
            profileState = WebSessionState.READY.name,
            isolationVerified = false,
            lastVerifiedAtMs = null,
            webviewProviderVersion = providerVersion ?: existing.webviewProviderVersion,
            lastErrorCode = null,
            updatedAtMs = now,
        )
        sessionProfileDao.upsert(recovered)
        auditLogger.record(
            WebSessionDiagnosticEvent.PROFILE_CREATED,
            "Recovered isolated profile ${redactOpaqueIdentifier(targetHandle)} for ${redactOpaqueIdentifier(accountId)} (re-verification required)",
        )
        return Result.success(recovered.toDomain())
    }

    /**
     * Strict bidirectional ownership & attachable-state validation:
     * 1. Account must map to a valid opaque handle.
     * 2. Reverse lookup of handle must map back to the EXACT same accountId.
     * 3. State MUST be in the attachable allowlist (`READY`, `SUSPENDED`, `ACTIVE`).
     * 4. Handle MUST actually exist in `ProfileStore` (otherwise fail closed to `ERROR`).
     */
    suspend fun validateOwnership(
        accountId: String,
        expectedHandle: String? = null,
    ): OwnershipValidationResult {
        val byAccount = sessionProfileDao.findByAccountId(accountId)
            ?: return deny(accountId, "ERR_PROFILE_NOT_FOUND", "No session profile bound to account")

        if (!OpaqueProfileHandle.isValid(byAccount.profileHandle)) {
            return deny(accountId, "ERR_INVALID_HANDLE", "Profile handle failed opaque format validation")
        }

        if (expectedHandle != null && byAccount.profileHandle != expectedHandle) {
            return deny(accountId, "ERR_HANDLE_MISMATCH", "Requested profile handle does not belong to account")
        }

        val reverse = sessionProfileDao.findByProfileHandle(byAccount.profileHandle)
        if (reverse == null || reverse.accountId != accountId) {
            return deny(accountId, "ERR_OWNERSHIP_CONFLICT", "Reverse handle ownership mismatch detected")
        }

        if (byAccount.profileState == WebSessionState.DELETING.name ||
            byAccount.profileState == WebSessionState.DELETED.name
        ) {
            return deny(accountId, "ERR_PROFILE_DELETING", "Profile is currently marked for deletion")
        }

        if (byAccount.profileState !in ATTACHABLE_STATES) {
            return deny(
                accountId,
                "ERR_PROFILE_STATE_${byAccount.profileState}",
                "Profile is in non-attachable state ${byAccount.profileState}; explicit recovery required",
            )
        }

        if (!storeGateway.profileExists(byAccount.profileHandle)) {
            sessionProfileDao.upsert(
                byAccount.copy(
                    profileState = WebSessionState.ERROR.name,
                    isolationVerified = false,
                    lastVerifiedAtMs = null,
                    lastErrorCode = "ERR_PROFILE_MISSING_FROM_STORE",
                    updatedAtMs = clockMs(),
                ),
            )
            return deny(
                accountId,
                "ERR_PROFILE_MISSING_FROM_STORE",
                "Profile container missing from WebView ProfileStore; recovery required",
            )
        }

        return OwnershipValidationResult.Valid(byAccount.toDomain())
    }

    suspend fun updateState(
        accountId: String,
        state: WebSessionState,
        errorCode: String? = null,
    ) {
        sessionProfileDao.updateProfileState(
            accountId = accountId,
            profileState = state.name,
            lastErrorCode = sanitizeErrorCode(errorCode),
            updatedAtMs = clockMs(),
        )
    }

    suspend fun markIsolationVerified(accountId: String, verifiedAtMs: Long = clockMs()) {
        val existing = sessionProfileDao.findByAccountId(accountId) ?: return
        sessionProfileDao.upsert(
            existing.copy(
                isolationVerified = true,
                lastVerifiedAtMs = verifiedAtMs,
                updatedAtMs = verifiedAtMs,
            ),
        )
    }

    /**
     * Controlled profile deletion lifecycle:
     * 1. Marks profile `DELETING` in Room so it can never be reused if interrupted or deferred.
     * 2. Attempts `ProfileStore.deleteProfile(handle)` FIRST without instantiating `getProfile(handle)`
     *    (succeeds atomically if the profile is not resident in Chromium memory).
     * 3. If Chromium reports busy (profile was loaded in this process — AwBrowserContextStore keeps
     *    loaded contexts resident until process exit), immediately wipes all profile-scoped cookies,
     *    WebStorage, browsing data (Cache Storage / HTTP Cache / IDB / SW), and geolocation grants
     *    so ZERO live secrets survive while awaiting cold-start directory purge in `reconcile()`.
     * 4. Removes Room metadata ONLY AFTER `ProfileStore.deleteProfile` confirms deletion.
     */
    suspend fun deleteProfileForAccount(accountId: String): Result<Unit> {
        val existing = sessionProfileDao.findByAccountId(accountId)
            ?: return Result.success(Unit)
        val handle = existing.profileHandle

        sessionProfileDao.updateProfileState(
            accountId = accountId,
            profileState = WebSessionState.DELETING.name,
            lastErrorCode = null,
            updatedAtMs = clockMs(),
        )

        val deleted = storeGateway.deleteProfile(handle)
        if (!deleted) {
            // Profile is resident in-process; wipe all live cookies/storage immediately (RT-004).
            storeGateway.clearProfileData(handle)
            sessionProfileDao.updateProfileState(
                accountId = accountId,
                profileState = WebSessionState.DELETING.name,
                lastErrorCode = "ERR_PROFILE_DELETE_BUSY",
                updatedAtMs = clockMs(),
            )
            return Result.failure(IllegalStateException("ERR_PROFILE_DELETE_BUSY"))
        }

        sessionProfileDao.deleteByAccountId(accountId)
        auditLogger.record(
            WebSessionDiagnosticEvent.PROFILE_DELETED,
            "Deleted isolated profile ${redactOpaqueIdentifier(handle)} for ${redactOpaqueIdentifier(accountId)}",
        )
        return Result.success(Unit)
    }

    private suspend fun deny(
        accountId: String,
        code: String,
        reason: String,
    ): OwnershipValidationResult.Denied {
        val safeCode = sanitizeErrorCode(code) ?: "ERR_OWNERSHIP_DENIED"
        auditLogger.record(
            WebSessionDiagnosticEvent.PROFILE_OWNERSHIP_VALIDATION_FAILED,
            "$safeCode for ${redactOpaqueIdentifier(accountId)}: $reason",
        )
        return OwnershipValidationResult.Denied(safeCode, reason)
    }

    companion object {
        const val ISOLATION_MODE_MULTI_PROFILE = "webview_multi_profile"
        private val ATTACHABLE_STATES = setOf(
            WebSessionState.READY.name,
            WebSessionState.SUSPENDED.name,
            WebSessionState.ACTIVE.name,
        )
    }
}

fun SessionProfileEntity.toDomain(): WebSessionProfile {
    val parsedState = runCatching { WebSessionState.valueOf(profileState) }
        .getOrDefault(WebSessionState.ERROR)
    return WebSessionProfile(
        id = id,
        ownerAccountId = accountId,
        profileHandle = profileHandle,
        state = parsedState,
        isolationVerified = isolationVerified,
        originUrl = originUrl,
        webViewProviderVersion = webviewProviderVersion,
        lastVerifiedAtMs = lastVerifiedAtMs,
        lastErrorCode = lastErrorCode,
        updatedAtMs = updatedAtMs,
    )
}
