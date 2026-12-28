package com.orbitdesk.core.design

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.VpnStatusCard
import com.orbitdesk.core.design.theme.OrbitDeskTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OrbitDesignComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun vpnStatusCardShowsTruthfulDisconnectedStateInLightTheme() {
        var clicked = false
        composeRule.setContent {
            OrbitDeskTheme(darkTheme = false, reducedMotion = true) {
                VpnStatusCard(
                    isConnected = false,
                    statusText = "VPN Offline",
                    detailText = "No active tunnel.",
                    uptimeText = "00:00:00",
                    primaryActionLabel = "Review Consent",
                    onPrimaryAction = { clicked = true },
                )
            }
        }

        composeRule.onNodeWithText("VPN Offline").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Disconnected").assertIsDisplayed()
        composeRule.onNodeWithText("Review Consent").performClick()
        assertTrue(clicked)
    }

    @Test
    fun emptyStateExposesActionButton() {
        var tapped = false
        composeRule.setContent {
            OrbitDeskTheme(darkTheme = true, reducedMotion = true) {
                EmptyState(
                    title = "No Notes",
                    description = "Create your first offline Markdown note.",
                    actionLabel = "Create Note",
                    onAction = { tapped = true },
                )
            }
        }

        composeRule.onNodeWithText("No Notes").assertIsDisplayed()
        composeRule.onNodeWithText("Create Note").performClick()
        assertTrue(tapped)
    }
}
