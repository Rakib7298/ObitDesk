package com.orbitdesk.core.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing

/**
 * Truthful summary card for overall network state (never displays "Protected" while disconnected).
 */
@Composable
fun NetworkStatusCard(
    title: String,
    subtitle: String,
    statusLabel: String,
    statusTone: StatusTone,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        elevated = true,
        onClick = onClick,
        contentDescriptionText = "$title. Status: $statusLabel. $subtitle",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lan,
                    contentDescription = null,
                    tint = colors.highlightCyan,
                    modifier = Modifier.size(26.dp),
                )
                Column {
                    Text(text = title, style = typography.sectionTitle, color = colors.textPrimary)
                    Text(text = subtitle, style = typography.secondary, color = colors.textSecondary)
                }
            }
            StatusPill(label = statusLabel, tone = statusTone)
        }
    }
}

/**
 * Per-account proxy profile card (HTTP / HTTPS / SOCKS5).
 */
@Composable
fun ProxyProfileCard(
    name: String,
    protocol: String,
    endpoint: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    latencyLabel: String? = null,
    onTestClick: (() -> Unit)? = null,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        contentDescriptionText = "Proxy profile $name, $protocol $endpoint",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(colors.accentCobalt.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Router,
                    contentDescription = null,
                    tint = colors.accentCobalt,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = typography.sectionTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$protocol · $endpoint",
                    style = typography.numericDiagnostic,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (latencyLabel != null) {
                    Text(
                        text = latencyLabel,
                        style = typography.label,
                        color = colors.highlightCyan,
                    )
                }
            }
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
        if (onTestClick != null) {
            OutlinedButton(onClick = onTestClick) {
                Text("Probe Latency")
            }
        }
    }
}

/**
 * Dedicated full-device Android VpnService status card.
 * Enforces truthful status display: disconnected states never imply active protection.
 */
@Composable
fun VpnStatusCard(
    isConnected: Boolean,
    statusText: String,
    detailText: String,
    uptimeText: String,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionEnabled: Boolean = true,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val shieldTint = if (isConnected) colors.statusMint else colors.textMuted

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.hero,
        elevated = true,
        contentDescriptionText = "VPN status $statusText. $detailText",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(OrbitRadius.medium))
                        .background(shieldTint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isConnected) Icons.Outlined.Shield else Icons.Outlined.VpnKey,
                        contentDescription = null,
                        tint = shieldTint,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Column {
                    Text(text = statusText, style = typography.screenTitle, color = colors.textPrimary)
                    Text(text = uptimeText, style = typography.numericDiagnostic, color = colors.textSecondary)
                }
            }
            StatusPill(
                label = if (isConnected) "Tunnel Active" else "Disconnected",
                tone = if (isConnected) StatusTone.Success else StatusTone.Neutral,
            )
        }
        Spacer(modifier = Modifier.height(OrbitSpacing.xxs))
        Text(
            text = detailText,
            style = typography.secondary,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(OrbitSpacing.xs))
        Button(
            onClick = onPrimaryAction,
            enabled = actionEnabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(primaryActionLabel)
        }
    }
}

/**
 * Static/low-power safe loading skeleton placeholder.
 */
@Composable
fun LoadingSkeleton(
    modifier: Modifier = Modifier,
    lines: Int = 3,
) {
    val colors = LocalOrbitColors.current
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Loading content" },
        cornerRadius = OrbitRadius.card,
        contentPadding = PaddingValues(OrbitSpacing.md),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            repeat(lines) { idx ->
                val widthFraction = when (idx) {
                    0 -> 0.55f
                    lines - 1 -> 0.72f
                    else -> 1f
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth(widthFraction)
                        .height(if (idx == 0) 18.dp else 13.dp)
                        .clip(RoundedCornerShape(OrbitRadius.chip))
                        .background(colors.shimmerBase),
                )
            }
        }
    }
}

/**
 * Truthful empty state component with optional primary CTA.
 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.Inbox,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = OrbitSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.highlightCyan,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = title,
                style = typography.sectionTitle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = description,
                style = typography.secondary,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(OrbitSpacing.xs))
                Button(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}

/**
 * Truthful error state with retry callback.
 */
@Composable
fun ErrorState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    retryLabel: String = "Retry",
    onRetry: (() -> Unit)? = null,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = OrbitSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = colors.statusCoral,
                modifier = Modifier.size(34.dp),
            )
            Text(
                text = title,
                style = typography.sectionTitle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                style = typography.secondary,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            if (onRetry != null) {
                Spacer(modifier = Modifier.height(OrbitSpacing.xxs))
                OutlinedButton(onClick = onRetry) {
                    Text(retryLabel)
                }
            }
        }
    }
}
