package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MotionPhotosOff
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.common.OrbitVersionMetadata
import com.orbitdesk.core.database.OrbitDatabase
import com.orbitdesk.core.security.PinVerifyResult
import com.orbitdesk.platform.biometrics.BiometricAuthResult
import com.orbitdesk.platform.biometrics.BiometricAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.NetworkStatusCard
import com.orbitdesk.core.design.components.PermissionExplanationSheet
import com.orbitdesk.core.design.components.ProxyProfileCard
import com.orbitdesk.core.design.components.SecureUnlockSheet
import com.orbitdesk.core.design.components.SettingsRow
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.components.VpnStatusCard
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.core.rustbridge.RustBridgeState

/**
 * Primary More Hub Tab connecting Network Center, Privacy Vault, Backup, Diagnostics, and Settings.
 */
@Composable
fun MoreHubScreen(
    contentPadding: PaddingValues,
    versionMetadata: OrbitVersionMetadata,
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
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        Text(text = "More", style = typography.displayHero, color = colors.textPrimary)
        Text(
            text = "Network, Security, Local Backup, Diagnostics & Settings",
            style = typography.secondary,
            color = colors.textSecondary,
        )

        SettingsRow(
            title = "AI Collaboration Workspace",
            subtitle = "Workspaces, RBAC roles, channels & shared AI sessions",
            icon = Icons.Outlined.Groups,
            onClick = { onNavigate(OrbitRoute.COLLABORATION) },
        )
        SettingsRow(
            title = "Secure Files",
            subtitle = "Private workspace files, expiring links & upload recovery",
            icon = Icons.Outlined.FolderShared,
            onClick = { onNavigate(OrbitRoute.FILES) },
        )
        SettingsRow(
            title = "Voice & Video Meetings",
            subtitle = "LiveKit SFU WebRTC, host controls, lobby & meeting chat",
            icon = Icons.Outlined.Videocam,
            onClick = { onNavigate(OrbitRoute.MEETINGS) },
        )
        SettingsRow(
            title = "Cloud Backend Setup",
            subtitle = "Supabase URL/anon key & LiveKit SFU WSS (Keystore encrypted)",
            icon = Icons.Outlined.CloudSync,
            onClick = { onNavigate(OrbitRoute.CLOUD_CONFIG) },
        )
        SettingsRow(
            title = "Network Center",
            subtitle = "Per-account HTTP/SOCKS5 proxy & Android VpnService",
            icon = Icons.Outlined.Lan,
            onClick = { onNavigate(OrbitRoute.NETWORK) },
        )
        SettingsRow(
            title = "Privacy Center",
            subtitle = "Keystore vault, salted PIN & BiometricPrompt",
            icon = Icons.Outlined.Lock,
            onClick = { onNavigate(OrbitRoute.PRIVACY) },
        )
        SettingsRow(
            title = "Backup & Restore",
            subtitle = "Encrypted local export/import (secrets excluded by default)",
            icon = Icons.Outlined.Backup,
            onClick = { onNavigate(OrbitRoute.BACKUP) },
        )
        SettingsRow(
            title = "Diagnostics",
            subtitle = "Live Rust UniFFI bridge check & redacted logs",
            icon = Icons.Outlined.BugReport,
            onClick = { onNavigate(OrbitRoute.DIAGNOSTICS) },
        )
        SettingsRow(
            title = "Settings & About",
            subtitle = "Appearance, reduced motion, OrbitDesk v${versionMetadata.versionName}",
            icon = Icons.Outlined.Settings,
            onClick = { onNavigate(OrbitRoute.SETTINGS) },
        )
    }
}

/**
 * Screen 13: Network Overview (segmented Proxy / VPN view).
 */
@Composable
fun NetworkOverviewScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenProxyManager: () -> Unit,
    onOpenVpnCenter: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var tab by rememberSaveable { mutableStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Network Center", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Proxy") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("VPN") })
            }

            NetworkStatusCard(
                title = "System Network State",
                subtitle = "Direct connection · 0 proxies assigned · VPN disconnected",
                statusLabel = "Direct",
                statusTone = StatusTone.Neutral,
            )

            if (tab == 0) {
                SettingsRow(
                    title = "Per-Account Proxy Profiles",
                    subtitle = "Configure HTTP/HTTPS/SOCKS5 proxies for Rust adapters",
                    icon = Icons.Outlined.Router,
                    onClick = onOpenProxyManager,
                )
            } else {
                SettingsRow(
                    title = "Full-Device VPN Control Center",
                    subtitle = "Android VpnService + pinned sing-box (GPL-3.0-or-later, M9)",
                    icon = Icons.Outlined.VpnKey,
                    onClick = onOpenVpnCenter,
                )
            }

            GlassCard {
                Text(text = "Truthful Network Contract", style = typography.sectionTitle, color = colors.textPrimary)
                Text(
                    text = "OrbitDesk never displays \"Protected\" while disconnected, and strictly isolates per-account proxies to supported adapters.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

/**
 * Screen 14: Proxy Profile Manager.
 */
@Composable
fun ProxyManagerScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    var localProxyEnabled by rememberSaveable { mutableStateOf(false) }
    var probeStatus by rememberSaveable { mutableStateOf("Not probed · M9 wires live latency check") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Proxy Profile Manager", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            ProxyProfileCard(
                name = "Loopback SOCKS5 (Template)",
                protocol = "SOCKS5",
                endpoint = "127.0.0.1:1080",
                enabled = localProxyEnabled,
                onToggle = { localProxyEnabled = it },
                latencyLabel = probeStatus,
                onTestClick = { probeStatus = "Deferred to M9 orbit-proxy-core live probe" },
            )
        }
    }
}

/**
 * Screen 15: VPN Control Center.
 */
@Composable
fun VpnControlCenterScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    var showConsentSheet by rememberSaveable { mutableStateOf(false) }
    var ipv6Enabled by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "VPN Control Center", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            VpnStatusCard(
                isConnected = false,
                statusText = "Disconnected",
                detailText = "Real Android VpnService + pinned sing-box tunnel activates in M9 with persistent notification and handover handling.",
                uptimeText = "00:00:00",
                primaryActionLabel = "Review VPN Permission",
                onPrimaryAction = { showConsentSheet = true },
            )
            SettingsRow(
                title = "IPv6 Tunnel Routing",
                subtitle = "Verified alongside IPv4 & DNS leak tests in M9",
                icon = Icons.Outlined.Shield,
                checked = ipv6Enabled,
                onCheckedChange = { ipv6Enabled = it },
            )
        }
    }

    if (showConsentSheet) {
        PermissionExplanationSheet(
            title = "Full-Device VPN Consent",
            rationale = "OrbitDesk uses Android VpnService with a pinned GPL-3.0 sing-box core only when you explicitly start the tunnel. A persistent system notification always reflects real tunnel state.",
            confirmLabel = "Understood (Activates in M9)",
            onConfirm = { showConsentSheet = false },
            onDismiss = { showConsentSheet = false },
            icon = Icons.Outlined.VpnKey,
        )
    }
}

/**
 * Screen 16: Privacy / PIN / Biometric Vault (wired to live Keystore AES-256-GCM, Rust Argon2id PIN,
 * exponential lockout, and AndroidX BiometricPrompt).
 */
@Composable
fun PrivacyVaultScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val pinManager = securityRuntime.pinLockManager
    val biometricAvail = remember { securityRuntime.biometricAvailability() }
    val secretCount by securityRuntime.secretMetadataCount.collectAsStateWithLifecycle(initialValue = 0)

    var pinConfigured by remember { mutableStateOf(pinManager?.isPinConfigured() ?: false) }
    var biometricEnabled by remember { mutableStateOf(pinManager?.isBiometricUnlockEnabled() ?: false) }
    var sheetMode by rememberSaveable { mutableStateOf<String?>(null) } // "setup", "verify", "disable"
    var pinBuffer by rememberSaveable { mutableStateOf("") }
    var pinFeedback by rememberSaveable { mutableStateOf<String?>(null) }
    var vaultTestStatus by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Privacy Center", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GlassCard(elevated = true) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = "Vault security",
                        tint = colors.highlightCyan,
                        modifier = Modifier.size(56.dp),
                    )
                    Text(text = "Keystore Vault", style = typography.screenTitle, color = colors.textPrimary)
                    StatusPill(
                        label = if (pinConfigured) "PIN + Keystore Active" else "Keystore Active · PIN Off",
                        tone = if (pinConfigured) StatusTone.Success else StatusTone.Info,
                    )
                    Text(
                        text = "Android Keystore AES-256-GCM active · $secretCount vault references in Room · Salted Argon2id PIN with 5-strike lockout.",
                        style = typography.secondary,
                        color = colors.textSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
                    ) {
                        Button(
                            onClick = {
                                pinBuffer = ""
                                pinFeedback = null
                                sheetMode = if (pinConfigured) "verify" else "setup"
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (pinConfigured) "Verify PIN" else "Set Salted PIN")
                        }
                        if (pinConfigured) {
                            OutlinedButton(
                                onClick = {
                                    pinBuffer = ""
                                    pinFeedback = null
                                    sheetMode = "disable"
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Disable PIN")
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                vaultTestStatus = "Running Keystore AES-256-GCM round-trip..."
                                val res = securityRuntime.runVaultSelfTest()
                                vaultTestStatus = res.fold(
                                    onSuccess = { "OK: $it" },
                                    onFailure = { "FAILED: ${it.message}" },
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Run Keystore Vault Self-Test")
                    }
                    if (vaultTestStatus != null) {
                        Text(
                            text = vaultTestStatus ?: "",
                            style = typography.numericDiagnostic,
                            color = colors.highlightCyan,
                        )
                    }
                }
            }

            SettingsRow(
                title = "Biometric Unlock (Class 3 Strong)",
                subtitle = when (biometricAvail) {
                    BiometricAvailability.Available -> "Hardware strong biometrics available"
                    BiometricAvailability.NotEnrolled -> "No biometric enrolled in Android Settings"
                    BiometricAvailability.NoHardware -> "No compatible biometric hardware"
                    BiometricAvailability.Unavailable -> "Biometric authentication unavailable"
                },
                icon = Icons.Outlined.Fingerprint,
                checked = biometricEnabled,
                enabled = biometricAvail == BiometricAvailability.Available,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        securityRuntime.launchBiometricPrompt { res ->
                            when (res) {
                                BiometricAuthResult.Succeeded -> {
                                    biometricEnabled = true
                                    pinManager?.setBiometricUnlockEnabled(true)
                                    vaultTestStatus = "BiometricPrompt Class 3 verification succeeded."
                                }
                                BiometricAuthResult.Cancelled -> {
                                    vaultTestStatus = "Biometric prompt cancelled."
                                }
                                is BiometricAuthResult.Failed -> {
                                    vaultTestStatus = "Biometric failed (${res.errorCode}): ${res.message}"
                                }
                            }
                        }
                    } else {
                        biometricEnabled = false
                        pinManager?.setBiometricUnlockEnabled(false)
                    }
                },
            )
        }
    }

    if (sheetMode != null) {
        SecureUnlockSheet(
            enteredDigits = pinBuffer.length,
            errorText = pinFeedback,
            onDigitPress = { digit ->
                if (pinBuffer.length < 4) {
                    pinBuffer += digit
                    if (pinBuffer.length == 4) {
                        val entered = pinBuffer
                        pinBuffer = ""
                        val mode = sheetMode
                        scope.launch {
                            val outcomeMsg = withContext(Dispatchers.Default) {
                                if (pinManager == null) {
                                    "PIN manager unavailable in preview."
                                } else {
                                    when (mode) {
                                        "setup" -> pinManager.configurePin(entered).fold(
                                            onSuccess = {
                                                pinConfigured = true
                                                sheetMode = null
                                                "Salted Argon2id PIN configured."
                                            },
                                            onFailure = { it.message ?: "Failed to set PIN" },
                                        )
                                        "verify" -> when (val v = pinManager.verifyPin(entered)) {
                                            PinVerifyResult.Verified -> {
                                                sheetMode = null
                                                "PIN verified via Rust Argon2id."
                                            }
                                            is PinVerifyResult.InvalidPin ->
                                                "Incorrect PIN (attempts: ${v.failedAttempts}${if (v.lockoutDurationMs > 0) ", locked ${v.lockoutDurationMs / 1000}s" else ""})"
                                            is PinVerifyResult.LockedOut ->
                                                "Locked out. Retry in ${(v.retryAfterMs / 1000).coerceAtLeast(1)}s."
                                            is PinVerifyResult.Error -> v.detail
                                        }
                                        "disable" -> when (val v = pinManager.disablePin(entered)) {
                                            PinVerifyResult.Verified -> {
                                                pinConfigured = false
                                                biometricEnabled = false
                                                sheetMode = null
                                                "PIN lock disabled."
                                            }
                                            is PinVerifyResult.InvalidPin -> "Incorrect current PIN."
                                            is PinVerifyResult.LockedOut ->
                                                "Locked out. Retry in ${(v.retryAfterMs / 1000).coerceAtLeast(1)}s."
                                            is PinVerifyResult.Error -> v.detail
                                        }
                                        else -> null
                                    }
                                }
                            }
                            if (sheetMode == null) {
                                vaultTestStatus = outcomeMsg
                            } else {
                                pinFeedback = outcomeMsg
                            }
                        }
                    }
                }
            },
            onBackspace = { pinBuffer = pinBuffer.dropLast(1) },
            onBiometricClick = {
                securityRuntime.launchBiometricPrompt { res ->
                    when (res) {
                        BiometricAuthResult.Succeeded -> {
                            sheetMode = null
                            vaultTestStatus = "Unlocked via BiometricPrompt."
                        }
                        BiometricAuthResult.Cancelled -> pinFeedback = "Biometric cancelled."
                        is BiometricAuthResult.Failed -> pinFeedback = res.message
                    }
                }
            },
            onDismiss = { sheetMode = null },
        )
    }
}

/**
 * Screen 17: Backup / Export / Import.
 */
@Composable
fun BackupScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var excludeSecrets by rememberSaveable { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Backup & Restore", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            GlassCard(elevated = true) {
                Text(text = "Local Encrypted Backup", style = typography.sectionTitle, color = colors.textPrimary)
                Text(
                    text = "Local-first v1: zero cloud upload. Exports use Android Storage Access Framework (SAF) and transactional validation in M10.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
                Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text("Backup Now (Activates in M10)")
                }
            }
            SettingsRow(
                title = "Exclude Secrets by Default",
                subtitle = "API keys, cookies, and proxy passwords stay excluded unless explicitly opted in",
                icon = Icons.Outlined.Shield,
                checked = excludeSecrets,
                onCheckedChange = { excludeSecrets = it },
            )
            GlassCard {
                Text(text = "Import Data", style = typography.sectionTitle, color = colors.textPrimary)
                Text(
                    text = "Validates schema and foreign keys transactionally before replacing local records.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text("Import Backup (Activates in M10)")
                }
            }
        }
    }
}

/**
 * Screen 18: Diagnostics (live Rust UniFFI ping + secret redaction + Room v1/Vault/Audit stats).
 */
@Composable
fun DiagnosticsScreen(
    contentPadding: PaddingValues,
    versionMetadata: OrbitVersionMetadata,
    rustBridge: RustBridgeClient,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val secretCount by securityRuntime.secretMetadataCount.collectAsStateWithLifecycle(initialValue = 0)
    val auditCount by securityRuntime.auditEventCount.collectAsStateWithLifecycle(initialValue = 0)
    val webDiag by securityRuntime.webSessionDiagnostics.collectAsStateWithLifecycle()
    var logLines by remember {
        mutableStateOf(
            listOf(
                "App v${versionMetadata.versionName} (${versionMetadata.versionCode}), UniFFI contract v${versionMetadata.uniffiContractVersion}",
                "Room Schema v${OrbitDatabase.SCHEMA_VERSION} (${OrbitDatabase.APPROVED_TABLE_NAMES.size} tables, FK=ON, no destructive migrations)",
                "Bridge state: ${rustBridge.state}",
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Diagnostics", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            val (label, tone) = when (rustBridge.state) {
                is RustBridgeState.Ready -> "Rust FFI Ready" to StatusTone.Success
                is RustBridgeState.ContractMismatch -> "Contract Mismatch" to StatusTone.Error
                is RustBridgeState.Unavailable -> "Bridge Unavailable" to StatusTone.Warning
            }
            GlassCard(elevated = true) {
                StatusPill(label = label, tone = tone)
                Text(
                    text = "Vault Refs: $secretCount · Audit Events: $auditCount",
                    style = typography.numericDiagnostic,
                    color = colors.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                    Button(
                        onClick = {
                            val res = rustBridge.ping("diag-check")
                            val entry = res.fold(
                                onSuccess = { "PING #${it.sequence} OK · nonce=${it.echoedNonce} · v${it.engineVersion}" },
                                onFailure = { "PING ERROR: ${it.message}" },
                            )
                            logLines = logLines + entry
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Verify Bridge")
                    }
                    OutlinedButton(
                        onClick = {
                            val sample = "Authorization: Bearer secret_token_1234567890 proxy socks5://alice:pw@127.0.0.1:1080"
                            val scrubbed = rustBridge.redactDiagnosticText(sample)
                            logLines = logLines + "REDACT: $scrubbed"
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Test Redaction")
                    }
                }
            }

            GlassCard(elevated = true) {
                Text(
                    text = "WebView Multi-Profile Isolation (M4)",
                    style = typography.sectionTitle,
                    color = colors.textPrimary,
                )
                StatusPill(
                    label = "${webDiag.capabilityStatus} · ${webDiag.sessionHealth}",
                    tone = when (webDiag.capabilityStatus.name) {
                        "SUPPORTED" -> StatusTone.Success
                        "UNSUPPORTED", "PROVIDER_OUTDATED" -> StatusTone.Warning
                        else -> StatusTone.Error
                    },
                )
                Text(
                    text = buildString {
                        append("Provider: ${webDiag.webViewProviderPackage ?: "unknown"} ${webDiag.webViewProviderVersion ?: ""}\n")
                        append("Active Account: ${webDiag.redactedActiveAccountId} · Profile: ${webDiag.redactedActiveProfileHandle}\n")
                        append("Managed Profiles: ${webDiag.managedProfileCount} · Orphans: ${webDiag.orphanProfileCount}\n")
                        append("Last Verified: ${webDiag.lastIsolationVerifiedAtMs?.toString() ?: "not yet"} · Last Error: ${webDiag.lastErrorCode ?: "none"}\n")
                        append("Latency (ms): create=${webDiag.perfMetrics.lastProfileCreateMs ?: "-"} switch=${webDiag.perfMetrics.lastSwitchMs ?: "-"} load=${webDiag.perfMetrics.lastPageLoadMs ?: "-"}")
                    },
                    style = typography.numericDiagnostic,
                    color = colors.textSecondary,
                )
                Text(
                    text = webDiag.capabilityExplanation,
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val res = securityRuntime.revalidateWebSessions()
                            val msg = res.fold(
                                onSuccess = { "M4 RECONCILE: $it" },
                                onFailure = { "M4 RECONCILE ERROR: ${it.message}" },
                            )
                            logLines = logLines + msg
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Revalidate WebView Capability & Reconcile")
                }
            }

            GlassCard {
                Text(text = "Redacted Diagnostic Log", style = typography.sectionTitle, color = colors.textPrimary)
                logLines.forEach { line ->
                    Text(
                        text = line,
                        style = typography.numericDiagnostic,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * Screen 19: Settings & About (Dark/Light switch, Reduced Motion, Notifications, GPL-3.0 About).
 */
@Composable
fun SettingsScreen(
    contentPadding: PaddingValues,
    versionMetadata: OrbitVersionMetadata,
    isDarkTheme: Boolean,
    reducedMotion: Boolean,
    onToggleTheme: (Boolean) -> Unit,
    onToggleReducedMotion: (Boolean) -> Unit,
    onOpenOnboarding: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    var notificationsEnabled by rememberSaveable { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Settings", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Text(text = "Appearance", style = typography.sectionTitle, color = colors.textPrimary)
            SettingsRow(
                title = "Carbon Dark Mode",
                subtitle = if (isDarkTheme) "Carbon Dark active" else "Creamy Blue Light active",
                icon = Icons.Outlined.DarkMode,
                checked = isDarkTheme,
                onCheckedChange = onToggleTheme,
            )
            SettingsRow(
                title = "Reduced Motion",
                subtitle = "Switch orbital hero to static low-power render",
                icon = Icons.Outlined.MotionPhotosOff,
                checked = reducedMotion,
                onCheckedChange = onToggleReducedMotion,
            )

            Text(text = "Preferences", style = typography.sectionTitle, color = colors.textPrimary)
            SettingsRow(
                title = "Notifications",
                subtitle = "Task completion & VPN tunnel status alerts",
                icon = Icons.Outlined.Notifications,
                checked = notificationsEnabled,
                onCheckedChange = { notificationsEnabled = it },
            )
            SettingsRow(
                title = "Review Onboarding & Privacy",
                subtitle = "Re-open initial setup summary",
                icon = Icons.Outlined.Info,
                onClick = onOpenOnboarding,
            )

            GlassCard(elevated = true) {
                Text(text = "About OrbitDesk", style = typography.sectionTitle, color = colors.textPrimary)
                Text(
                    text = "Version ${versionMetadata.versionName} (${versionMetadata.versionCode})\nLicense: GNU GPL-3.0-or-later\nArchitecture: Native Kotlin Compose + Rust UniFFI (ARM64)\nCloud Sync: Disabled in v1 (Local-first)",
                    style = typography.numericDiagnostic,
                    color = colors.textSecondary,
                )
            }
        }
    }
}
