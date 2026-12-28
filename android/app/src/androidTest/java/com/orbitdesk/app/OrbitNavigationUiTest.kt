package com.orbitdesk.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.orbitdesk.app.navigation.OrbitNavHost
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.core.common.OrbitVersionMetadata
import com.orbitdesk.core.design.theme.OrbitDeskTheme
import com.orbitdesk.core.rustbridge.EnginePingResult
import com.orbitdesk.core.rustbridge.PinLockoutStatus
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.core.rustbridge.RustBridgeState
import org.junit.Rule
import org.junit.Test

private class TestRustBridgeClient : RustBridgeClient {
    override val state: RustBridgeState = RustBridgeState.Ready(
        engineVersion = "1.0.0",
        contractVersion = 1,
        targetArch = "aarch64",
        targetOs = "android",
    )

    override fun ping(nonce: String): Result<EnginePingResult> = Result.success(
        EnginePingResult(
            echoedNonce = nonce,
            sequence = 1L,
            engineVersion = "1.0.0",
            contractVersion = 1,
        ),
    )

    override fun redactDiagnosticText(rawText: String): String = "[REDACTED]"
    override fun hashPinSalted(pin: String): Result<String> = Result.success("\$argon2id\$test\$$pin")
    override fun verifyPinSalted(pin: String, phcHash: String): Result<Boolean> = Result.success(true)
    override fun evaluatePinLockout(
        failedAttempts: Int,
        nowEpochMs: Long,
        lockedUntilMs: Long,
    ): PinLockoutStatus = PinLockoutStatus(false, 0L, 0L)

    override fun close() = Unit
}

class OrbitNavigationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun homeNavigatesAcrossPrimaryTabsAndSecondaryScreens() {
        composeRule.setContent {
            OrbitDeskTheme(darkTheme = true, reducedMotion = true) {
                OrbitNavHost(
                    versionMetadata = OrbitVersionMetadata("1.0.0", 10000, 1),
                    rustBridge = TestRustBridgeClient(),
                    isDarkTheme = true,
                    reducedMotion = true,
                    onSetDarkTheme = {},
                    onSetReducedMotion = {},
                    startDestination = OrbitRoute.HOME,
                )
            }
        }

        composeRule.onNodeWithText("OrbitDesk Hub").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("OrbitDesk orbital emblem").assertIsDisplayed()

        composeRule.onNodeWithText("Providers").performClick()
        composeRule.onNodeWithText("Provider Catalog").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Navigate back").performClick()

        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Network Center").performClick()
        composeRule.onNodeWithText("System Network State").assertIsDisplayed()
    }
}
