package com.orbitdesk.core.design.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.LocalReducedMotion
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing

enum class StatusTone {
    Success,
    Warning,
    Error,
    Info,
    Neutral,
}

/**
 * Translucent crystal-glass container with specular hairline border.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = OrbitRadius.card,
    elevated: Boolean = false,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(OrbitSpacing.md),
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalOrbitColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val bgBrush = if (elevated) {
        colors.heroGlassBrush
    } else {
        Brush.verticalGradient(listOf(colors.glassSurface, colors.glassSurfaceSecondary))
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
            .border(BorderStroke(1.dp, borderColor ?: colors.glassBorder), shape)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Interactive or static glass card built on [GlassSurface].
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = OrbitRadius.card,
    elevated: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    contentDescriptionText: String? = null,
    contentPadding: PaddingValues = PaddingValues(OrbitSpacing.md),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalOrbitColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val clickableModifier = if (onClick != null) {
        Modifier
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    val semanticsModifier = if (contentDescriptionText != null) {
        Modifier.semantics { contentDescription = contentDescriptionText }
    } else {
        Modifier
    }

    GlassSurface(
        modifier = modifier
            .then(semanticsModifier)
            .then(clickableModifier),
        cornerRadius = cornerRadius,
        elevated = elevated,
        borderColor = if (enabled) colors.glassBorder else colors.glassBorder.copy(alpha = 0.45f),
        contentPadding = contentPadding,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
            content = content,
        )
    }
}

/**
 * Bento dashboard tile with icon badge, metric/title, subtitle, and optional status pill.
 */
@Composable
fun BentoTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    badgeText: String? = null,
    badgeTone: StatusTone = StatusTone.Info,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val tint = accentColor ?: colors.accentCobalt

    GlassCard(
        modifier = modifier.defaultMinSize(minHeight = 112.dp),
        cornerRadius = OrbitRadius.card,
        enabled = enabled,
        onClick = onClick,
        contentDescriptionText = "$title. $subtitle",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(tint.copy(alpha = 0.18f))
                    .border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(OrbitRadius.control)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (badgeText != null) {
                StatusPill(label = badgeText, tone = badgeTone)
            }
        }
        Spacer(modifier = Modifier.height(OrbitSpacing.xxs))
        Text(
            text = title,
            style = typography.sectionTitle,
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
}

/**
 * Compact semantic status pill (Active, Connected, Disconnected, Official API, etc.).
 */
@Composable
fun StatusPill(
    label: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    showDot: Boolean = true,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val toneColor = when (tone) {
        StatusTone.Success -> colors.statusMint
        StatusTone.Warning -> colors.statusAmber
        StatusTone.Error -> colors.statusCoral
        StatusTone.Info -> colors.highlightCyan
        StatusTone.Neutral -> colors.textSecondary
    }

    Surface(
        modifier = modifier.semantics { contentDescription = "Status: $label" },
        shape = RoundedCornerShape(OrbitRadius.pill),
        color = toneColor.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, toneColor.copy(alpha = 0.42f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(toneColor),
                )
            }
            Text(
                text = label,
                style = typography.label,
                color = toneColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Compact square Quick Action tile matching the OrbitDesk Home reference strip.
 */
@Composable
fun QuickAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val tint = accentColor ?: colors.accentCobalt

    GlassCard(
        modifier = modifier.defaultMinSize(minWidth = 72.dp, minHeight = 84.dp),
        cornerRadius = OrbitRadius.medium,
        enabled = enabled,
        onClick = onClick,
        contentDescriptionText = label,
        contentPadding = PaddingValues(vertical = OrbitSpacing.sm, horizontal = OrbitSpacing.xs),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(OrbitRadius.control))
                    .background(tint.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = label,
                style = typography.label,
                color = if (enabled) colors.textPrimary else colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Original OrbitDesk orbital ringed-sphere emblem.
 * Respects [LocalReducedMotion] and pauses automatically when lifecycle leaves RESUMED.
 */
@Composable
fun OrbitOrbitalSphere(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
) {
    val colors = LocalOrbitColors.current
    val reducedMotion = LocalReducedMotion.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember { mutableStateOf(true) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val orbitAngle = if (!reducedMotion && isResumed) {
        val transition = rememberInfiniteTransition(label = "orbital_ring")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "orbit_angle",
        )
        animated
    } else {
        28f
    }

    Canvas(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "OrbitDesk orbital emblem" },
    ) {
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = this.size.minDimension * 0.30f

        // Soft outer atmospheric halo
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    colors.accentViolet.copy(alpha = 0.38f),
                    colors.accentCobalt.copy(alpha = 0.16f),
                    Color.Transparent,
                ),
                center = center,
                radius = this.size.minDimension * 0.50f,
            ),
            radius = this.size.minDimension * 0.50f,
            center = center,
        )

        // Glowing planetary sphere
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    colors.highlightCyan,
                    colors.accentCobalt,
                    colors.accentViolet,
                    Color(0xFF0E1638),
                ),
                center = Offset(center.x - radius * 0.25f, center.y - radius * 0.25f),
                radius = radius * 1.45f,
            ),
            radius = radius,
            center = center,
        )

        // Orbital ring
        rotate(degrees = -22f, pivot = center) {
            drawOval(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        colors.highlightCyan,
                        colors.accentCobalt,
                        colors.accentViolet,
                        colors.highlightCyan,
                    ),
                    center = center,
                ),
                topLeft = Offset(center.x - radius * 1.55f, center.y - radius * 0.52f),
                size = Size(radius * 3.1f, radius * 1.04f),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // Orbiting satellite node
        val rad = Math.toRadians(orbitAngle.toDouble())
        val satX = center.x + (radius * 1.48f * kotlin.math.cos(rad)).toFloat()
        val satY = center.y + (radius * 0.58f * kotlin.math.sin(rad)).toFloat()
        drawCircle(
            color = colors.highlightCyan,
            radius = 4.dp.toPx(),
            center = Offset(satX, satY),
        )
    }
}
