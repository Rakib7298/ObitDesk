package com.orbitdesk.core.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing

data class OrbitNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

/**
 * Compact bottom navigation bar styled in translucent crystal glass.
 */
@Composable
fun AdaptiveBottomBar(
    items: List<OrbitNavItem>,
    selectedRoute: String,
    onSelect: (OrbitNavItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOrbitColors.current
    NavigationBar(
        modifier = modifier,
        containerColor = colors.navBarSurface,
        tonalElevation = 0.dp,
    ) {
        items.forEach { item ->
            val selected = selectedRoute == item.route
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(item) },
                icon = {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                    )
                },
                label = { Text(item.label) },
            )
        }
    }
}

/**
 * Adaptive top-level shell: uses [AdaptiveBottomBar] on compact phones (< 600dp) and
 * [NavigationRail] on foldables, tablets, and landscape layouts (>= 600dp).
 */
@Composable
fun OrbitAdaptiveScaffold(
    items: List<OrbitNavItem>,
    selectedRoute: String,
    showNavigationChrome: Boolean,
    onSelect: (OrbitNavItem) -> Unit,
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues, Boolean) -> Unit,
) {
    val colors = LocalOrbitColors.current

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isExpandedWidth = maxWidth >= 600.dp

        if (isExpandedWidth && showNavigationChrome) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.backdropBrush),
            ) {
                NavigationRail(
                    containerColor = colors.navBarSurface,
                    modifier = Modifier.fillMaxHeight(),
                ) {
                    Spacer(modifier = Modifier.height(OrbitSpacing.md))
                    items.forEach { item ->
                        NavigationRailItem(
                            selected = selectedRoute == item.route,
                            onClick = { onSelect(item) },
                            icon = { Icon(item.icon, contentDescription = item.label) },
                            label = { Text(item.label) },
                        )
                    }
                }
                Scaffold(
                    modifier = Modifier.weight(1f),
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    topBar = topBar,
                    floatingActionButton = floatingActionButton,
                ) { padding ->
                    content(padding, true)
                }
            }
        } else {
            Scaffold(
                containerColor = colors.canvasDeep,
                topBar = topBar,
                floatingActionButton = floatingActionButton,
                bottomBar = {
                    if (showNavigationChrome) {
                        AdaptiveBottomBar(
                            items = items,
                            selectedRoute = selectedRoute,
                            onSelect = onSelect,
                        )
                    }
                },
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.backdropBrush),
                ) {
                    content(padding, false)
                }
            }
        }
    }
}

/**
 * Transparent permission explanation bottom sheet shown before requesting VPN, notifications,
 * biometrics, or SAF access.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionExplanationSheet(
    title: String,
    rationale: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    icon: ImageVector = Icons.Outlined.VerifiedUser,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.glassSurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OrbitSpacing.lg, vertical = OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(colors.accentCobalt.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.accentCobalt,
                    modifier = Modifier.size(30.dp),
                )
            }
            Text(
                text = title,
                style = typography.screenTitle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = rationale,
                style = typography.body,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(OrbitSpacing.xs))
            Button(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(confirmLabel)
            }
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Not Now")
            }
            Spacer(modifier = Modifier.height(OrbitSpacing.md))
        }
    }
}

/**
 * Privacy Center unlock modal sheet supporting biometric trigger and PIN dot indicators.
 * Real Keystore / BiometricPrompt verification wires in during M3.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecureUnlockSheet(
    enteredDigits: Int,
    maxDigits: Int = 4,
    errorText: String? = null,
    onDigitPress: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometricClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.glassSurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OrbitSpacing.lg, vertical = OrbitSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(colors.accentCobalt.copy(alpha = 0.18f))
                    .border(1.dp, colors.accentCobalt.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Fingerprint,
                    contentDescription = "Biometric unlock",
                    tint = colors.highlightCyan,
                    modifier = Modifier.size(34.dp),
                )
            }
            Text(
                text = "Unlock Your Vault",
                style = typography.screenTitle,
                color = colors.textPrimary,
            )
            Text(
                text = "Use biometrics or enter your salted PIN",
                style = typography.secondary,
                color = colors.textSecondary,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                modifier = Modifier.semantics {
                    contentDescription = "$enteredDigits of $maxDigits PIN digits entered"
                },
            ) {
                repeat(maxDigits) { index ->
                    val filled = index < enteredDigits
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(if (filled) colors.accentCobalt else colors.glassSurfaceSecondary)
                            .border(1.dp, colors.glassBorderStrong, CircleShape),
                    )
                }
            }
            if (errorText != null) {
                Text(text = errorText, style = typography.label, color = colors.statusCoral)
            }
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("BIO", "0", "DEL"),
            )
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
                ) {
                    row.forEach { key ->
                        OutlinedButton(
                            onClick = {
                                when (key) {
                                    "BIO" -> onBiometricClick()
                                    "DEL" -> onBackspace()
                                    else -> onDigitPress(key)
                                }
                            },
                            shape = RoundedCornerShape(OrbitRadius.control),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            when (key) {
                                "BIO" -> Icon(Icons.Outlined.Lock, contentDescription = "Biometric prompt")
                                "DEL" -> Text("⌫")
                                else -> Text(key, style = typography.sectionTitle)
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(OrbitSpacing.md))
        }
    }
}
