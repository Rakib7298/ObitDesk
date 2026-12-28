package com.orbitdesk.core.design.previews

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.orbitdesk.core.design.components.AccountCard
import com.orbitdesk.core.design.components.BentoTile
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.LoadingSkeleton
import com.orbitdesk.core.design.components.OrbitOrbitalSphere
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.components.VpnStatusCard
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.OrbitDeskTheme
import com.orbitdesk.core.design.theme.OrbitSpacing

@Preview(name = "Carbon Dark — Compact", showBackground = true, widthDp = 360)
@Composable
private fun OrbitDesignSystemDarkPreview() {
    OrbitDeskTheme(darkTheme = true, reducedMotion = true) {
        DesignPreviewShowcase()
    }
}

@Preview(name = "Creamy Blue Light — Compact", showBackground = true, widthDp = 360)
@Composable
private fun OrbitDesignSystemLightPreview() {
    OrbitDeskTheme(darkTheme = false, reducedMotion = true) {
        DesignPreviewShowcase()
    }
}

@Preview(name = "Carbon Dark — Tablet", showBackground = true, widthDp = 840)
@Composable
private fun OrbitDesignSystemTabletPreview() {
    OrbitDeskTheme(darkTheme = true, reducedMotion = true) {
        DesignPreviewShowcase()
    }
}

@Composable
private fun DesignPreviewShowcase() {
    val colors = LocalOrbitColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backdropBrush)
            .padding(OrbitSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        OrbitOrbitalSphere(size = 84.dp)
        BentoTile(
            title = "Broadcast",
            subtitle = "Send one prompt to multiple AI accounts",
            icon = Icons.Outlined.AutoAwesome,
            badgeText = "Ready",
            badgeTone = StatusTone.Success,
            onClick = {},
        )
        AccountCard(
            providerKey = "chatgpt",
            providerLabel = "ChatGPT",
            alias = "workspace@example.com",
            category = "Work",
            statusLabel = "Not Connected",
            statusTone = StatusTone.Neutral,
            onClick = {},
        )
        VpnStatusCard(
            isConnected = false,
            statusText = "VPN Disconnected",
            detailText = "Full-device VpnService tunnel activates in M9 after user consent.",
            uptimeText = "00:00:00",
            primaryActionLabel = "Connect VPN",
            onPrimaryAction = {},
            actionEnabled = false,
        )
        LoadingSkeleton(lines = 2)
        EmptyState(
            title = "No Notes Yet",
            description = "Save AI answers or create a local Markdown note.",
        )
        ErrorState(
            title = "Connection Error",
            message = "Unable to reach provider endpoint.",
            onRetry = {},
        )
    }
}
