package com.orbitdesk.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.app.ui.OrbitSurfacePreviewMode
import com.orbitdesk.app.ui.screens.AccountDetailScreen
import com.orbitdesk.app.ui.screens.AccountListScreen
import com.orbitdesk.app.ui.screens.AddAccountWizardScreen
import com.orbitdesk.app.ui.screens.BackupScreen
import com.orbitdesk.app.ui.screens.BroadcastScreen
import com.orbitdesk.app.ui.screens.BroadcastTargetSelectionScreen
import com.orbitdesk.app.ui.screens.CloudConfigScreen
import com.orbitdesk.app.ui.screens.CollaborationHubScreen
import com.orbitdesk.app.ui.screens.CompareScreen
import com.orbitdesk.app.ui.screens.DiagnosticsScreen
import com.orbitdesk.app.ui.screens.FilesHubScreen
import com.orbitdesk.app.ui.screens.HomeScreen
import com.orbitdesk.app.ui.screens.LibraryHubScreen
import com.orbitdesk.app.ui.screens.MeetingsHubScreen
import com.orbitdesk.app.ui.screens.MoreHubScreen
import com.orbitdesk.app.ui.screens.NetworkOverviewScreen
import com.orbitdesk.app.ui.screens.NoteEditorScreen
import com.orbitdesk.app.ui.screens.NotesScreen
import com.orbitdesk.app.ui.screens.OnboardingScreen
import com.orbitdesk.app.ui.screens.PrivacyVaultScreen
import com.orbitdesk.app.ui.screens.PromptEditorScreen
import com.orbitdesk.app.ui.screens.PromptLibraryScreen
import com.orbitdesk.app.ui.screens.ProviderCatalogScreen
import com.orbitdesk.app.ui.screens.ProxyManagerScreen
import com.orbitdesk.app.ui.screens.SettingsScreen
import com.orbitdesk.app.ui.screens.SplashScreen
import com.orbitdesk.app.ui.screens.VpnControlCenterScreen
import com.orbitdesk.app.ui.screens.WorkspaceScreen
import com.orbitdesk.core.common.OrbitVersionMetadata
import com.orbitdesk.core.design.components.OrbitAdaptiveScaffold
import com.orbitdesk.core.rustbridge.RustBridgeClient

@Composable
fun OrbitNavHost(
    versionMetadata: OrbitVersionMetadata,
    rustBridge: RustBridgeClient,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    isDarkTheme: Boolean,
    reducedMotion: Boolean,
    onboardingCompleted: Boolean = false,
    onSetDarkTheme: (Boolean) -> Unit,
    onSetReducedMotion: (Boolean) -> Unit,
    onCompleteOnboarding: () -> Unit = {},
    startDestination: String = OrbitRoute.SPLASH,
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: startDestination

    var homePreviewMode by rememberSaveable { mutableStateOf(OrbitSurfacePreviewMode.Normal) }
    var selectedProviderForWizard by rememberSaveable { mutableStateOf("openai") }
    var selectedAccountId by rememberSaveable { mutableStateOf("preview-shell") }
    var selectedBroadcastAccountIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }

    OrbitAdaptiveScaffold(
        items = OrbitRoute.primaryNavItems,
        selectedRoute = currentRoute,
        showNavigationChrome = OrbitRoute.showsPrimaryChrome(currentRoute),
        onSelect = { item ->
            navController.navigate(item.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        },
    ) { contentPadding, isExpandedWidth ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
        ) {
            // 1. Splash & secure initialization
            composable(OrbitRoute.SPLASH) {
                SplashScreen(
                    versionMetadata = versionMetadata,
                    rustBridge = rustBridge,
                    onContinue = {
                        val next = if (onboardingCompleted) OrbitRoute.HOME else OrbitRoute.ONBOARDING
                        navController.navigate(next) {
                            popUpTo(OrbitRoute.SPLASH) { inclusive = true }
                        }
                    },
                )
            }

            // 2. Onboarding & privacy choices
            composable(OrbitRoute.ONBOARDING) {
                OnboardingScreen(
                    isDarkTheme = isDarkTheme,
                    reducedMotion = reducedMotion,
                    onToggleTheme = onSetDarkTheme,
                    onToggleReducedMotion = onSetReducedMotion,
                    onOpenBackupRestore = { navController.navigate(OrbitRoute.BACKUP) },
                    onFinishOnboarding = {
                        onCompleteOnboarding()
                        navController.navigate(OrbitRoute.HOME) {
                            popUpTo(OrbitRoute.ONBOARDING) { inclusive = true }
                        }
                    },
                )
            }

            // 3. Home bento dashboard
            composable(OrbitRoute.HOME) {
                HomeScreen(
                    contentPadding = contentPadding,
                    isExpandedWidth = isExpandedWidth,
                    versionMetadata = versionMetadata,
                    rustBridge = rustBridge,
                    previewMode = homePreviewMode,
                    onPreviewModeChange = { homePreviewMode = it },
                    onNavigate = { route -> navController.navigate(route) },
                )
            }

            // 4. Provider catalog (LIVE M5 ProviderRegistry + capability matrix)
            composable(OrbitRoute.PROVIDERS) {
                ProviderCatalogScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                    onSelectProvider = { providerKey ->
                        selectedProviderForWizard = providerKey
                        navController.navigate(OrbitRoute.ADD_ACCOUNT)
                    },
                )
            }

            // 5. Add-account wizard (LIVE Keystore Vault + Room v3 MultiAccountManager)
            composable(OrbitRoute.ADD_ACCOUNT) {
                AddAccountWizardScreen(
                    contentPadding = contentPadding,
                    initialProviderKey = selectedProviderForWizard,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                    onCompleteWizard = { createdId ->
                        if (createdId != null) {
                            selectedAccountId = createdId
                        }
                        navController.navigate(OrbitRoute.ACCOUNTS)
                    },
                )
            }

            // 6. Account list & detail (LIVE unlimited multi-account management)
            composable(OrbitRoute.ACCOUNTS) {
                AccountListScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                    onAddAccount = { navController.navigate(OrbitRoute.PROVIDERS) },
                    onOpenAccountDetail = { accountId ->
                        selectedAccountId = accountId
                        navController.navigate(OrbitRoute.ACCOUNT_DETAIL)
                    },
                )
            }
            composable(OrbitRoute.ACCOUNT_DETAIL) {
                AccountDetailScreen(
                    contentPadding = contentPadding,
                    accountId = selectedAccountId,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                    onOpenProxyManager = { navController.navigate(OrbitRoute.PROXY_MANAGER) },
                    onOpenWorkspace = { navController.navigate(OrbitRoute.WORKSPACE) },
                )
            }

            // 7. Isolated provider workspace / chat
            composable(OrbitRoute.WORKSPACE) {
                WorkspaceScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onNavigate = { route -> navController.navigate(route) },
                )
            }

            // 8. Broadcast target selection (LIVE multi-account selection)
            composable(OrbitRoute.BROADCAST_TARGETS) {
                BroadcastTargetSelectionScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    initialSelectedIds = selectedBroadcastAccountIds,
                    onBack = { navController.popBackStack() },
                    onConfirmTargets = { chosenIds ->
                        selectedBroadcastAccountIds = chosenIds
                        navController.popBackStack()
                    },
                )
            }

            // 9. Broadcast composer & live parallel execution monitor
            composable(OrbitRoute.BROADCAST) {
                BroadcastScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    selectedAccountIds = selectedBroadcastAccountIds,
                    onBack = { navController.popBackStack() },
                    onSelectTargets = { navController.navigate(OrbitRoute.BROADCAST_TARGETS) },
                    onOpenCompare = { navController.navigate(OrbitRoute.COMPARE) },
                    onOpenTemplates = { navController.navigate(OrbitRoute.PROMPTS) },
                )
            }

            // 10. Compare setup & results (LIVE side-by-side + consolidated synthesis)
            composable(OrbitRoute.COMPARE) {
                CompareScreen(
                    contentPadding = contentPadding,
                    isExpandedWidth = isExpandedWidth,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                    onSaveToNotes = { navController.navigate(OrbitRoute.NOTES) },
                )
            }

            // M5.4: AI Collaboration Workspace
            composable(OrbitRoute.COLLABORATION) {
                CollaborationHubScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }

            // M5.5: Secure Private File Sharing
            composable(OrbitRoute.FILES) {
                FilesHubScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }

            // M5.6: Voice & Video Meetings (WebRTC / LiveKit SFU)
            composable(OrbitRoute.MEETINGS) {
                MeetingsHubScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }

            // 11 & 12. Library hub, Notes & Editor, Prompt Templates & Editor
            composable(OrbitRoute.LIBRARY) {
                LibraryHubScreen(
                    contentPadding = contentPadding,
                    onNavigate = { route -> navController.navigate(route) },
                )
            }
            composable(OrbitRoute.NOTES) {
                NotesScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                    onOpenEditor = { navController.navigate(OrbitRoute.NOTE_EDITOR) },
                )
            }
            composable(OrbitRoute.NOTE_EDITOR) {
                NoteEditorScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(OrbitRoute.PROMPTS) {
                PromptLibraryScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                    onOpenEditor = { navController.navigate(OrbitRoute.PROMPT_EDITOR) },
                )
            }
            composable(OrbitRoute.PROMPT_EDITOR) {
                PromptEditorScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                )
            }

            // 13–15. Network Center
            composable(OrbitRoute.NETWORK) {
                NetworkOverviewScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                    onOpenProxyManager = { navController.navigate(OrbitRoute.PROXY_MANAGER) },
                    onOpenVpnCenter = { navController.navigate(OrbitRoute.VPN_CENTER) },
                )
            }
            composable(OrbitRoute.PROXY_MANAGER) {
                ProxyManagerScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(OrbitRoute.VPN_CENTER) {
                VpnControlCenterScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                )
            }

            // 16. Privacy / PIN / Biometric vault (LIVE in M3!)
            composable(OrbitRoute.PRIVACY) {
                PrivacyVaultScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }

            // 17. Backup / export / import
            composable(OrbitRoute.BACKUP) {
                BackupScreen(
                    contentPadding = contentPadding,
                    onBack = { navController.popBackStack() },
                )
            }

            // 18. Diagnostics (LIVE Rust UniFFI + Room v1 + Vault counts!)
            composable(OrbitRoute.DIAGNOSTICS) {
                DiagnosticsScreen(
                    contentPadding = contentPadding,
                    versionMetadata = versionMetadata,
                    rustBridge = rustBridge,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }

            // 19. More hub & Settings / About
            composable(OrbitRoute.MORE) {
                MoreHubScreen(
                    contentPadding = contentPadding,
                    versionMetadata = versionMetadata,
                    onNavigate = { route -> navController.navigate(route) },
                )
            }
            composable(OrbitRoute.SETTINGS) {
                SettingsScreen(
                    contentPadding = contentPadding,
                    versionMetadata = versionMetadata,
                    isDarkTheme = isDarkTheme,
                    reducedMotion = reducedMotion,
                    onToggleTheme = onSetDarkTheme,
                    onToggleReducedMotion = onSetReducedMotion,
                    onOpenOnboarding = { navController.navigate(OrbitRoute.ONBOARDING) },
                    onBack = { navController.popBackStack() },
                )
            }

            composable(OrbitRoute.CLOUD_CONFIG) {
                CloudConfigScreen(
                    contentPadding = contentPadding,
                    securityRuntime = securityRuntime,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
