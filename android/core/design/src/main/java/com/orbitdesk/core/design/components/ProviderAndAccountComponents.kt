package com.orbitdesk.core.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing

/**
 * Original geometric vector badge for each AI provider family (zero copied third-party brand assets).
 */
@Composable
fun ProviderIcon(
    providerKey: String,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    val (tint, icon) = rememberProviderVisual(providerKey)
    val shape = RoundedCornerShape(OrbitRadius.control)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tint.copy(alpha = 0.18f))
            .border(1.dp, tint.copy(alpha = 0.45f), shape)
            .semantics { contentDescription = "$providerKey provider icon" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size * 0.54f),
        )
    }
}

private fun rememberProviderVisual(providerKey: String): Pair<Color, ImageVector> =
    when (providerKey.lowercase()) {
        "muse" -> Color(0xFF22D38B) to Icons.Outlined.Hub
        "chatgpt", "openai" -> Color(0xFF10B981) to Icons.Outlined.SmartToy
        "gemini" -> Color(0xFF3B82F6) to Icons.Outlined.AutoAwesome
        "claude" -> Color(0xFFEA8C55) to Icons.Outlined.Psychology
        "deepseek" -> Color(0xFF5B8DEF) to Icons.Outlined.Explore
        "grok" -> Color(0xFF94A3B8) to Icons.Outlined.Bolt
        "manus" -> Color(0xFF14B8A6) to Icons.Outlined.Terminal
        "perplexity" -> Color(0xFF38E8FF) to Icons.Outlined.Public
        else -> Color(0xFF7C5CFF) to Icons.Outlined.Language
    }

/**
 * Multi-account card showing provider badge, alias/email, category tag, and truthful status pill.
 */
@Composable
fun AccountCard(
    providerKey: String,
    providerLabel: String,
    alias: String,
    category: String,
    statusLabel: String,
    statusTone: StatusTone,
    modifier: Modifier = Modifier,
    proxyBadge: String? = null,
    onClick: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.card,
        onClick = onClick,
        contentDescriptionText = "$providerLabel account $alias, category $category, status $statusLabel",
        contentPadding = PaddingValues(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderIcon(providerKey = providerKey, size = 44.dp)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = providerLabel,
                    style = typography.sectionTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = alias,
                    style = typography.secondary,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = category,
                        style = typography.label,
                        color = colors.highlightCyan,
                    )
                    if (proxyBadge != null) {
                        Text(
                            text = "· $proxyBadge",
                            style = typography.numericDiagnostic,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            StatusPill(label = statusLabel, tone = statusTone)
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = colors.textMuted,
            )
        }
    }
}

/**
 * Target selection / live progress row for Broadcast workflows.
 */
@Composable
fun BroadcastTargetRow(
    providerKey: String,
    targetName: String,
    subtitle: String,
    selected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    statusLabel: String? = null,
    statusTone: StatusTone = StatusTone.Neutral,
    enabled: Boolean = true,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.medium,
        enabled = enabled,
        onClick = onToggle,
        contentDescriptionText = "$targetName, ${if (selected) "selected" else "not selected"}",
        contentPadding = PaddingValues(horizontal = OrbitSpacing.sm, vertical = OrbitSpacing.xs),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = if (enabled) {
                    { onToggle() }
                } else {
                    null
                },
                colors = CheckboxDefaults.colors(
                    checkedColor = colors.accentCobalt,
                    uncheckedColor = colors.textMuted,
                ),
            )
            ProviderIcon(providerKey = providerKey, size = 34.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = targetName,
                    style = typography.body,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = typography.secondary,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (statusLabel != null) {
                StatusPill(label = statusLabel, tone = statusTone)
            }
        }
    }
}

/**
 * Reusable settings row supporting navigation chevron OR interactive switch toggle.
 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = OrbitRadius.medium,
        enabled = enabled,
        onClick = onClick ?: if (checked != null && onCheckedChange != null) {
            { onCheckedChange(!checked) }
        } else {
            null
        },
        contentDescriptionText = "$title. $subtitle",
        contentPadding = PaddingValues(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(colors.accentCobalt.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.accentCobalt,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = typography.body,
                    color = if (enabled) colors.textPrimary else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = typography.secondary,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (checked != null && onCheckedChange != null) {
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = enabled,
                )
            } else if (onClick != null) {
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = colors.textMuted,
                )
            }
        }
    }
}
