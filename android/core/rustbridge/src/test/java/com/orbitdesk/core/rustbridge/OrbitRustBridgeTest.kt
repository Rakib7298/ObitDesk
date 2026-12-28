package com.orbitdesk.core.rustbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeRustBridgeClient(
    override val state: RustBridgeState,
) : RustBridgeClient {
    private var seq = 0L

    override fun ping(nonce: String): Result<EnginePingResult> {
        if (state !is RustBridgeState.Ready) {
            return Result.failure(IllegalStateException("Unavailable"))
        }
        val trimmed = nonce.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Blank nonce"))
        }
        seq += 1
        return Result.success(
            EnginePingResult(
                echoedNonce = trimmed,
                sequence = seq,
                engineVersion = state.engineVersion,
                contractVersion = state.contractVersion,
            ),
        )
    }

    override fun redactDiagnosticText(rawText: String): String =
        rawText.replace(Regex("sk-[A-Za-z0-9_-]{12,}"), "[REDACTED]")

    override fun hashPinSalted(pin: String): Result<String> = Result.success("fake-phc:$pin")

    override fun verifyPinSalted(pin: String, phcHash: String): Result<Boolean> =
        Result.success(phcHash == "fake-phc:$pin")

    override fun evaluatePinLockout(
        failedAttempts: Int,
        nowEpochMs: Long,
        lockedUntilMs: Long,
    ): PinLockoutStatus {
        val retry = (lockedUntilMs - nowEpochMs).coerceAtLeast(0L)
        return PinLockoutStatus(
            isLocked = retry > 0L,
            retryAfterMs = retry,
            nextLockoutDurationMs = if (failedAttempts + 1 >= 5) 30_000L else 0L,
        )
    }

    override fun close() = Unit
}

class OrbitRustBridgeTest {
    @Test
    fun readyBridgeIncrementsSequenceAndRedactsKeys() {
        val bridge = FakeRustBridgeClient(
            RustBridgeState.Ready(
                engineVersion = "1.0.0",
                contractVersion = 1,
                targetArch = "aarch64",
                targetOs = "android",
            ),
        )

        val first = bridge.ping("boot-check").getOrThrow()
        val second = bridge.ping("second-check").getOrThrow()
        assertEquals(1L, first.sequence)
        assertEquals(2L, second.sequence)
        assertEquals("boot-check", first.echoedNonce)

        val scrubbed = bridge.redactDiagnosticText("token sk-proj-1234567890abcdef")
        assertTrue(scrubbed.contains("[REDACTED]"))
    }

    @Test
    fun unavailableBridgeFailsPingCleanly() {
        val bridge = FakeRustBridgeClient(RustBridgeState.Unavailable("test-unavailable"))
        assertTrue(bridge.ping("boot-check").isFailure)
    }
}
