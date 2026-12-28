package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.app.ui.OrbitSurfacePreviewMode
import com.orbitdesk.core.common.OrbitVersionMetadata
import com.orbitdesk.core.design.components.BentoTile
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.LoadingSkeleton
import com.orbitdesk.core.design.components.OrbitOrbitalSphere
import com.orbitdesk.core.design.components.QuickAction
import com.orbitdesk.core.design.components.SettingsRow
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.core.rustbridge.RustBridgeState
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrbitSubScreenTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    CenterAlignedTopAppBar(
        title = { Text(text = title, style = typography.screenTitle, color = colors.textPrimary) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Navigate back",
                    tint = colors.textPrimary,
                )
            }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
            containerColor = Color.Transparent,
        ),
    )
}

/**
 * Screen 1: Splash & secure initialization.
 */
@Composable
fun SplashScreen(
    versionMetadata: OrbitVersionMetadata,
    rustBridge: RustBridgeClient,
    onContinue: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    LaunchedEffect(Unit) {
        delay(650L)
        onContinue()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backdropBrush)
            .padding(OrbitSpacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            OrbitOrbitalSphere(size = 140.dp)
            Text(
                text = "OrbitDesk",
                style = typography.displayHero,
                color = colors.textPrimary,
            )
            Text(
                text = "Multi-Account AI Workspace · Local-First",
                style = typography.secondary,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            val (badge, tone) = when (rustBridge.state) {
                is RustBridgeState.Ready -> "Rust Core v${versionMetadata.versionName} Verified" to StatusTone.Success
                is RustBridgeState.ContractMismatch -> "Bridge Contract Mismatch" to StatusTone.Error
                is RustBridgeState.Unavailable -> "Rust Core Fallback Mode" to StatusTone.Warning
            }
            StatusPill(label = badge, tone = tone)
        }
    }
}

/**
 * Screen 2: Onboarding & privacy choices.
 */
@Composable
fun OnboardingScreen(
    isDarkTheme: Boolean,
    reducedMotion: Boolean,
    onToggleTheme: (Boolean) -> Unit,
    onToggleReducedMotion: (Boolean) -> Unit,
    onOpenBackupRestore: () -> Unit,
    onFinishOnboarding: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.backdropBrush)
            .verticalScroll(rememberScrollState())
            .padding(OrbitSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
    ) {
        Spacer(modifier = Modifier.height(OrbitSpacing.md))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            OrbitOrbitalSphere(size = 116.dp)
        }
        Text(
            text = "Welcome to OrbitDesk",
            style = typography.displayHero,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Private, local-first multi-account AI hub. Zero cloud sync in v1, Android Keystore vaulting, and transparent network controls.",
            style = typography.body,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        GlassCard(elevated = true) {
            Text(text = "Privacy & Security Commitments", style = typography.sectionTitle, color = colors.textPrimary)
            Text(
                text = "• Secrets stay inside Android Keystore-backed encrypted vault (M3)\n• No raw tokens or cookies in logs or Room tables\n• Full-device VPN & WebView isolation activate only after verification",
                style = typography.secondary,
                color = colors.textSecondary,
            )
        }

        SettingsRow(
            title = "Carbon Dark Theme",
            subtitle = if (isDarkTheme) "Carbon Dark active" else "Creamy Blue Light active",
            icon = Icons.Outlined.Shield,
            checked = isDarkTheme,
            onCheckedChange = onToggleTheme,
        )
        SettingsRow(
            title = "Reduced Motion",
            subtitle = "Use crisp static orbital hero to save battery",
            icon = Icons.Outlined.VerifiedUser,
            checked = reducedMotion,
            onCheckedChange = onToggleReducedMotion,
        )

        Button(
            onClick = onFinishOnboarding,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Enter OrbitDesk Workspace")
        }
        OutlinedButton(
            onClick = onOpenBackupRestore,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Restore Encrypted Local Backup")
        }
    }
}

/**
 * Screen 3: Home / Prime Hub Bento Dashboard (aligned with supplied OrbitDesk UI visual board).
 */
@Composable
fun HomeScreen(
    contentPadding: PaddingValues,
    isExpandedWidth: Boolean,
    versionMetadata: OrbitVersionMetadata,
    rustBridge: RustBridgeClient,
    previewMode: OrbitSurfacePreviewMode,
    onPreviewModeChange: (OrbitSurfacePreviewMode) -> Unit,
    onNavigate: (String) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
    ) {
        // Header row matching visual concept
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "OrbitDesk Hub",
                    style = typography.displayHero,
                    color = colors.textPrimary,
                )
                Text(
                    text = "Your AI workspace · v${versionMetadata.versionName} local-first",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
            IconButton(onClick = { onNavigate(OrbitRoute.DIAGNOSTICS) }) {
                Icon(
                    imageVector = Icons.Outlined.Notifications,
                    contentDescription = "Open Diagnostics",
                    tint = colors.textPrimary,
                )
            }
        }

        // State-variant selector so loading / empty / error contracts are inspectable & testable
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
        ) {
            OrbitSurfacePreviewMode.entries.forEach { mode ->
                FilterChip(
                    selected = previewMode == mode,
                    onClick = { onPreviewModeChange(mode) },
                    label = { Text(mode.label, style = typography.label) },
                )
            }
        }

        when (previewMode) {
            OrbitSurfacePreviewMode.Loading -> {
                LoadingSkeleton(lines = 3)
                LoadingSkeleton(lines = 4)
            }
            OrbitSurfacePreviewMode.Empty -> {
                EmptyState(
                    title = "No AI Accounts Connected Yet",
                    description = "Browse the Provider Catalog to inspect truthful API and web-session capabilities before adding your first account.",
                    actionLabel = "Open Provider Catalog",
                    onAction = { onNavigate(OrbitRoute.PROVIDERS) },
                )
            }
            OrbitSurfacePreviewMode.Error -> {
                ErrorState(
                    title = "Workspace Sync Unavailable",
                    message = "Sample recovery state: local storage or provider health check reported an error.",
                    onRetry = { onPreviewModeChange(OrbitSurfacePreviewMode.Normal) },
                )
            }
            OrbitSurfacePreviewMode.Normal -> {
                // Truthful Engine & Vault status card (never claims connected accounts when 0 exist)
                val (engineLabel, engineDetail, engineTone) = when (val st = rustBridge.state) {
                    is RustBridgeState.Ready -> Triple(
                        "Rust Engine Ready",
                        "Core v${st.engineVersion} · 0 accounts connected · VPN disconnected",
                        StatusTone.Success,
                    )
                    is RustBridgeState.ContractMismatch -> Triple(
                        "Bridge Mismatch",
                        "Expected v${st.expected}, got v${st.actual}",
                        StatusTone.Error,
                    )
                    is RustBridgeState.Unavailable -> Triple(
                        "Engine Offline",
                        st.reason,
                        StatusTone.Warning,
                    )
                }

                GlassCard(
                    elevated = true,
                    cornerRadius = OrbitRadius.hero,
                    onClick = { onNavigate(OrbitRoute.DIAGNOSTICS) },
                    contentDescriptionText = "$engineLabel. $engineDetail",
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StatusPill(label = engineLabel, tone = engineTone)
                            Text(
                                text = "Local-First Ready",
                                style = typography.screenTitle,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = engineDetail,
                                style = typography.secondary,
                                color = colors.textSecondary,
                            )
                        }
                        OrbitOrbitalSphere(size = 86.dp)
                    }
                }

                // Quick Actions 4-tile row matching visual reference
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "Quick Actions", style = typography.sectionTitle, color = colors.textPrimary)
                    Text(
                        text = "4 workflows",
                        style = typography.label,
                        color = colors.textMuted,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
                ) {
                    QuickAction(
                        label = "Chat Now",
                        icon = Icons.AutoMirrored.Outlined.Chat,
                        accentColor = colors.accentCobalt,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(OrbitRoute.WORKSPACE) },
                    )
                    QuickAction(
                        label = "Broadcast",
                        icon = Icons.Outlined.CellTower,
                        accentColor = colors.accentViolet,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(OrbitRoute.BROADCAST) },
                    )
                    QuickAction(
                        label = "Compare",
                        icon = Icons.Outlined.CompareArrows,
                        accentColor = colors.highlightCyan,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(OrbitRoute.COMPARE) },
                    )
                    QuickAction(
                        label = "Notes",
                        icon = Icons.Outlined.Description,
                        accentColor = colors.statusMint,
                        modifier = Modifier.weight(1f),
                        onClick = { onNavigate(OrbitRoute.NOTES) },
                    )
                }

                SettingsRow(
                    title = "AI Collaboration Workspace",
                    subtitle = "RBAC workspaces, channels, DMs & shared AI sessions",
                    icon = Icons.Outlined.Groups,
                    onClick = { onNavigate(OrbitRoute.COLLABORATION) },
                )
                SettingsRow(
                    title = "Secure File Sharing",
                    subtitle = "Private storage, MIME sniffing, expiring links & versions",
                    icon = Icons.Outlined.FolderShared,
                    onClick = { onNavigate(OrbitRoute.FILES) },
                )
                SettingsRow(
                    title = "Voice & Video Meetings",
                    subtitle = "LiveKit SFU WebRTC, waiting room, host controls & chat",
                    icon = Icons.Outlined.Videocam,
                    onClick = { onNavigate(OrbitRoute.MEETINGS) },
                )

                // Responsive Bento Grid (2x2 on phones, 4-across on tablets/landscape)
                Text(text = "Control Center", style = typography.sectionTitle, color = colors.textPrimary)
                if (isExpandedWidth) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                    ) {
                        BentoTile(
                            title = "Providers",
                            subtitle = "8 AI families · capability registry",
                            icon = Icons.Outlined.Apps,
                            badgeText = "8 Listed",
                            badgeTone = StatusTone.Info,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.PROVIDERS) },
                        )
                        BentoTile(
                            title = "Accounts",
                            subtitle = "Work, Personal, Research, Creator",
                            icon = Icons.Outlined.AccountCircle,
                            badgeText = "0 Active",
                            badgeTone = StatusTone.Neutral,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.ACCOUNTS) },
                        )
                        BentoTile(
                            title = "Network",
                            subtitle = "Per-account proxy & VpnService",
                            icon = Icons.Outlined.Lan,
                            badgeText = "VPN Off",
                            badgeTone = StatusTone.Neutral,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.NETWORK) },
                        )
                        BentoTile(
                            title = "Privacy",
                            subtitle = "Keystore vault, PIN & Biometrics",
                            icon = Icons.Outlined.Lock,
                            badgeText = "M3 Gate",
                            badgeTone = StatusTone.Warning,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.PRIVACY) },
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                    ) {
                        BentoTile(
                            title = "Providers",
                            subtitle = "8 AI families · capability registry",
                            icon = Icons.Outlined.Apps,
                            badgeText = "8 Listed",
                            badgeTone = StatusTone.Info,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.PROVIDERS) },
                        )
                        BentoTile(
                            title = "Accounts",
                            subtitle = "Work, Personal, Research, Creator",
                            icon = Icons.Outlined.AccountCircle,
                            badgeText = "0 Active",
                            badgeTone = StatusTone.Neutral,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.ACCOUNTS) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                    ) {
                        BentoTile(
                            title = "Network",
                            subtitle = "Per-account proxy & VpnService",
                            icon = Icons.Outlined.Lan,
                            badgeText = "VPN Off",
                            badgeTone = StatusTone.Neutral,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.NETWORK) },
                        )
                        BentoTile(
                            title = "Privacy",
                            subtitle = "Keystore vault, PIN & Biometrics",
                            icon = Icons.Outlined.Lock,
                            badgeText = "M3 Gate",
                            badgeTone = StatusTone.Warning,
                            modifier = Modifier.weight(1f),
                            onClick = { onNavigate(OrbitRoute.PRIVACY) },
                        )
                    }
                }
            }
        }
    }
}
