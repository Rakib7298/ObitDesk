package com.orbitdesk.core.security

import com.orbitdesk.core.rustbridge.EnginePingResult
import com.orbitdesk.core.rustbridge.PinLockoutStatus
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.core.rustbridge.RustBridgeState
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM AES-256-GCM test double matching [OrbitKeystoreCipher]'s authenticated envelope contract.
 */
private class JvmTestVaultCipher(
    private val invalidated: Boolean = false,
) : VaultCipher {
    override val keystoreAlias: String = "test_alias_v1"
    private val key = SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES")
    private val rng = SecureRandom()

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): Result<ByteArray> = runCatching {
        if (invalidated) throw KeystoreInvalidatedException("Simulated key invalidation")
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        byteArrayOf(1, iv.size.toByte()) + iv + ct
    }

    override fun decrypt(envelope: ByteArray, aad: ByteArray): Result<ByteArray> = runCatching {
        if (invalidated) throw KeystoreInvalidatedException("Simulated key invalidation")
        val ivLen = envelope[1].toInt()
        val iv = envelope.copyOfRange(2, 2 + ivLen)
        val ct = envelope.copyOfRange(2 + ivLen, envelope.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        cipher.doFinal(ct)
    }
}

private class InMemoryPinStateStore : PinStateStore {
    override var verifierHash: String? = null
    override var failedAttempts: Int = 0
    override var lockedUntilMs: Long = 0L
    override var biometricEnabled: Boolean = false
}

private class FakeCryptoRustBridge : RustBridgeClient {
    override val state: RustBridgeState = RustBridgeState.Ready("1.0.0", 1, "aarch64", "android")
    override fun ping(nonce: String): Result<EnginePingResult> = Result.failure(UnsupportedOperationException())
    override fun redactDiagnosticText(rawText: String): String = "[REDACTED]"
    override fun hashPinSalted(pin: String): Result<String> {
        if (pin.length !in 4..12 || !pin.all { it.isDigit() }) {
            return Result.failure(IllegalArgumentException("Invalid PIN format"))
        }
        return Result.success("\$argon2id\$test_salt\$$pin")
    }

    override fun verifyPinSalted(pin: String, phcHash: String): Result<Boolean> =
        Result.success(phcHash.endsWith("\$$pin"))

    override fun evaluatePinLockout(
        failedAttempts: Int,
        nowEpochMs: Long,
        lockedUntilMs: Long,
    ): PinLockoutStatus {
        val retryAfter = (lockedUntilMs - nowEpochMs).coerceAtLeast(0L)
        val nextDuration = when (failedAttempts + 1) {
            in 0..4 -> 0L
            in 5..6 -> 30_000L
            else -> 120_000L
        }
        return PinLockoutStatus(retryAfter > 0L, retryAfter, nextDuration)
    }

    override fun close() = Unit
}

class OrbitSecurityTest {

    @Test
    fun secretVaultEncryptsOnDiskNeverStoresPlaintextAndRejectsTampering() = runTest {
        val tempDir: File = Files.createTempDirectory("orbit_vault_test").toFile()
        try {
            val vault = OrbitSecretVault(vaultDir = tempDir, cipher = JvmTestVaultCipher())
            val secretBytes = "sk-proj-super-secret-token-9999".toByteArray(Charsets.UTF_8)

            val meta = vault.putSecret(
                ownerType = "account",
                ownerId = "acc-001",
                secretKind = "api_key",
                plaintext = secretBytes,
            ).getOrThrow()

            // Verify encrypted file exists and contains ZERO plaintext substring
            val diskFile = File(tempDir, "${meta.vaultKeyId}.enc")
            assertTrue(diskFile.exists())
            val rawDisk = diskFile.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(rawDisk.contains("sk-proj-super-secret"))
            assertEquals(1, vault.encryptedBlobCount())

            // Valid decrypt succeeds
            val recovered = vault.getSecret(meta).getOrThrow()
            assertArrayEquals(secretBytes, recovered)

            // Wrong owner AAD fails authentication
            val wrongOwnerMeta = meta.copy(ownerId = "acc-other")
            assertTrue(vault.getSecret(wrongOwnerMeta).isFailure)

            // Deleting removes blob cleanly
            vault.deleteSecret(meta.vaultKeyId).getOrThrow()
            assertEquals(0, vault.encryptedBlobCount())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun vaultSurfacesKeystoreInvalidationExplicitly() = runTest {
        val tempDir: File = Files.createTempDirectory("orbit_vault_inv").toFile()
        try {
            val vault = OrbitSecretVault(vaultDir = tempDir, cipher = JvmTestVaultCipher(invalidated = true))
            val result = vault.putSecret("account", "acc-1", "api_key", "secret".toByteArray())
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is KeystoreInvalidatedException)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun pinLockManagerEnforcesSaltedVerificationAndFiveStrikeLockout() {
        var fakeClock = 1_000_000L
        val store = InMemoryPinStateStore()
        val manager = OrbitPinLockManager(
            store = store,
            rustBridge = FakeCryptoRustBridge(),
            clockMs = { fakeClock },
        )

        assertFalse(manager.isPinConfigured())
        assertTrue(manager.configurePin("2580").isSuccess)
        assertTrue(manager.isPinConfigured())
        assertFalse("Raw PIN must not be stored directly", store.verifierHash == "2580")

        // 4 wrong attempts allowed without lockout
        repeat(4) { idx ->
            val res = manager.verifyPin("0000")
            assertTrue(res is PinVerifyResult.InvalidPin)
            assertEquals(idx + 1, (res as PinVerifyResult.InvalidPin).failedAttempts)
            assertEquals(0L, res.lockoutDurationMs)
        }

        // 5th wrong attempt triggers 30s lockout
        val fifth = manager.verifyPin("0000")
        assertTrue(fifth is PinVerifyResult.InvalidPin)
        assertEquals(30_000L, (fifth as PinVerifyResult.InvalidPin).lockoutDurationMs)

        // Immediately trying even the RIGHT PIN is rejected while locked out
        val blocked = manager.verifyPin("2580")
        assertTrue(blocked is PinVerifyResult.LockedOut)
        assertEquals(30_000L, (blocked as PinVerifyResult.LockedOut).retryAfterMs)

        // After 31 seconds, valid PIN succeeds and resets failure counter
        fakeClock += 31_000L
        assertEquals(PinVerifyResult.Verified, manager.verifyPin("2580"))
        assertEquals(0, store.failedAttempts)

        // Disabling PIN requires valid current PIN
        assertEquals(PinVerifyResult.Verified, manager.disablePin("2580"))
        assertFalse(manager.isPinConfigured())
    }
}
