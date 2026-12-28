package com.orbitdesk.core.security

import android.content.Context
import android.content.SharedPreferences
import com.orbitdesk.core.rustbridge.RustBridgeClient

sealed interface PinVerifyResult {
    data object Verified : PinVerifyResult
    data class InvalidPin(val failedAttempts: Int, val lockoutDurationMs: Long) : PinVerifyResult
    data class LockedOut(val retryAfterMs: Long) : PinVerifyResult
    data class Error(val detail: String) : PinVerifyResult
}

interface PinStateStore {
    var verifierHash: String?
    var failedAttempts: Int
    var lockedUntilMs: Long
    var biometricEnabled: Boolean
}

class SharedPrefsPinStateStore(context: Context) : PinStateStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var verifierHash: String?
        get() = prefs.getString(KEY_VERIFIER_HASH, null)
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_VERIFIER_HASH) else putString(KEY_VERIFIER_HASH, value)
            }.apply()
        }

    override var failedAttempts: Int
        get() = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)
        set(value) {
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).apply()
        }

    override var lockedUntilMs: Long
        get() = prefs.getLong(KEY_LOCKED_UNTIL_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LOCKED_UNTIL_MS, value).apply()
        }

    override var biometricEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "orbitdesk_pin_verifier_v1"
        private const val KEY_VERIFIER_HASH = "salted_phc_verifier"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKED_UNTIL_MS = "locked_until_ms"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    }
}

/**
 * Salted Argon2id PIN manager backed by the Rust `orbit-vault-crypto` UniFFI bridge.
 * Never persists raw PINs; enforces deterministic exponential lockout on failed attempts.
 */
class OrbitPinLockManager(
    private val store: PinStateStore,
    private val rustBridge: RustBridgeClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    fun isPinConfigured(): Boolean = !store.verifierHash.isNullOrBlank()

    fun isBiometricUnlockEnabled(): Boolean = store.biometricEnabled

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        store.biometricEnabled = enabled
    }

    fun currentRetryAfterMs(): Long {
        val status = rustBridge.evaluatePinLockout(
            failedAttempts = store.failedAttempts,
            nowEpochMs = clockMs(),
            lockedUntilMs = store.lockedUntilMs,
        )
        return if (status.isLocked) status.retryAfterMs else 0L
    }

    fun configurePin(newPin: String): Result<Unit> {
        val hashResult = rustBridge.hashPinSalted(newPin)
        return hashResult.map { phcHash ->
            store.verifierHash = phcHash
            store.failedAttempts = 0
            store.lockedUntilMs = 0L
        }
    }

    fun verifyPin(candidatePin: String): PinVerifyResult {
        val storedHash = store.verifierHash
            ?: return PinVerifyResult.Error("No PIN is currently configured")
        val now = clockMs()
        val lockoutStatus = rustBridge.evaluatePinLockout(
            failedAttempts = store.failedAttempts,
            nowEpochMs = now,
            lockedUntilMs = store.lockedUntilMs,
        )
        if (lockoutStatus.isLocked) {
            return PinVerifyResult.LockedOut(lockoutStatus.retryAfterMs)
        }

        val verified = rustBridge.verifyPinSalted(candidatePin, storedHash).getOrElse { err ->
            return PinVerifyResult.Error(err.message ?: "PIN verification failed")
        }

        return if (verified) {
            store.failedAttempts = 0
            store.lockedUntilMs = 0L
            PinVerifyResult.Verified
        } else {
            val nextFailures = store.failedAttempts + 1
            store.failedAttempts = nextFailures
            val duration = lockoutStatus.nextLockoutDurationMs
            if (duration > 0L) {
                store.lockedUntilMs = now + duration
            }
            PinVerifyResult.InvalidPin(failedAttempts = nextFailures, lockoutDurationMs = duration)
        }
    }

    fun disablePin(currentPin: String): PinVerifyResult {
        val result = verifyPin(currentPin)
        if (result is PinVerifyResult.Verified) {
            store.verifierHash = null
            store.failedAttempts = 0
            store.lockedUntilMs = 0L
            store.biometricEnabled = false
        }
        return result
    }
}
