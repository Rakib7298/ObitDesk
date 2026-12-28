package com.orbitdesk.app.ui

import com.orbitdesk.core.common.CloudBackendRuntimeConfig
import com.orbitdesk.core.common.CloudConnectionProbeResult
import com.orbitdesk.core.security.OrbitPinLockManager
import com.orbitdesk.feature.collaboration.engine.CollaborationWorkspaceManager
import com.orbitdesk.feature.execution.engine.ParallelAiExecutionEngine
import com.orbitdesk.feature.execution.files.AiFileAnalysisCoordinator
import com.orbitdesk.feature.files.engine.SecureFileSharingManager
import com.orbitdesk.feature.meetings.assistant.AiMeetingAssistantEngine
import com.orbitdesk.feature.meetings.engine.MeetingManager
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import com.orbitdesk.platform.biometrics.BiometricAuthResult
import com.orbitdesk.platform.biometrics.BiometricAvailability
import com.orbitdesk.platform.webview.diagnostics.WebSessionDiagnosticsSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Runtime security, session-isolation, and M5 multi-provider/account hooks passed into Compose
 * screens so live Keystore / BiometricPrompt / Multi-Profile WebView / MultiAccountManager and
 * deterministic Compose UI tests share one contract.
 */
class OrbitSecurityRuntime(
    val pinLockManager: OrbitPinLockManager?,
    val biometricAvailability: () -> BiometricAvailability = { BiometricAvailability.Unavailable },
    val launchBiometricPrompt: ((BiometricAuthResult) -> Unit) -> Unit = { cb ->
        cb(BiometricAuthResult.Cancelled)
    },
    val runVaultSelfTest: suspend () -> Result<String> = {
        Result.failure(IllegalStateException("Vault runtime unavailable in preview/test"))
    },
    val webSessionDiagnostics: StateFlow<WebSessionDiagnosticsSnapshot> =
        MutableStateFlow(WebSessionDiagnosticsSnapshot()),
    val revalidateWebSessions: suspend () -> Result<String> = {
        Result.failure(IllegalStateException("WebSessionManager unavailable in preview/test"))
    },
    val secretMetadataCount: Flow<Int> = flowOf(0),
    val auditEventCount: Flow<Int> = flowOf(0),
    val providerRegistry: ProviderRegistry? = null,
    val multiAccountManager: MultiAccountManager? = null,
    val parallelExecutionEngine: ParallelAiExecutionEngine? = null,
    val aiFileAnalysisCoordinator: AiFileAnalysisCoordinator? = null,
    val collaborationManager: CollaborationWorkspaceManager? = null,
    val fileSharingManager: SecureFileSharingManager? = null,
    val meetingManager: MeetingManager? = null,
    val aiMeetingAssistant: AiMeetingAssistantEngine? = null,
    val cloudBackendConfig: StateFlow<CloudBackendRuntimeConfig> =
        MutableStateFlow(CloudBackendRuntimeConfig()),
    val saveCloudBackendConfig: suspend (CloudBackendRuntimeConfig) -> Result<CloudBackendRuntimeConfig> = {
        Result.failure(IllegalStateException("Cloud config repository unavailable"))
    },
    val testCloudBackendConnection: suspend () -> CloudConnectionProbeResult = {
        CloudConnectionProbeResult(false, null, 0L, "Cloud probe unavailable in preview/test")
    },
    val clearCloudBackendConfig: suspend () -> Result<Unit> = { Result.success(Unit) },
)
