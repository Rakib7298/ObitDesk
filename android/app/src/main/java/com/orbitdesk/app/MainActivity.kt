package com.orbitdesk.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.data.OrbitAppPreferences
import com.orbitdesk.app.navigation.OrbitNavHost
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.design.theme.OrbitDeskTheme
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Extends [FragmentActivity] so AndroidX `BiometricPrompt` operates natively for vault unlock,
 * and binds Activity lifecycle transitions (`onStop`/`onDestroy`) to [WebSessionManager] and
 * [IsolatedWebViewHost] to prevent Activity leaks and ensure background session suspension.
 */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as OrbitDeskApplication

        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    app.appScope.launch {
                        app.webSessionManager.suspendActiveSession(clearHistory = false)
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    app.isolatedWebViewHost.unbindContainer()
                    if (isFinishing) {
                        app.appScope.launch {
                            app.webSessionManager.suspendActiveSession(clearHistory = true)
                        }
                    }
                }
            },
        )

        val securityRuntime = OrbitSecurityRuntime(
            pinLockManager = app.pinLockManager,
            biometricAvailability = { app.biometricAuthenticator.checkAvailability() },
            launchBiometricPrompt = { onResult ->
                app.biometricAuthenticator.authenticate(
                    activity = this,
                    onResult = onResult,
                )
            },
            runVaultSelfTest = {
                withContext(Dispatchers.IO) {
                    val sample = "orbitdesk-keystore-self-test".toByteArray(Charsets.UTF_8)
                    val stored = app.secretVault.putSecret(
                        ownerType = "diagnostic",
                        ownerId = "self-test",
                        secretKind = "canary",
                        plaintext = sample,
                    ).getOrElse { return@withContext Result.failure(it) }
                    val decrypted = app.secretVault.getSecret(stored)
                        .getOrElse { return@withContext Result.failure(it) }
                    app.secretVault.deleteSecret(stored.vaultKeyId)
                    val matched = sample.contentEquals(decrypted)
                    app.database.auditEventDao().insert(
                        AuditEventEntity(
                            id = UUID.randomUUID().toString(),
                            eventType = "vault_self_test",
                            severity = if (matched) "info" else "error",
                            redactedSummary = "Keystore AES-256-GCM self-test passed=$matched (zero plaintext stored)",
                            actorScope = "user",
                            createdAtMs = System.currentTimeMillis(),
                        ),
                    )
                    if (matched) {
                        Result.success("Keystore AES-256-GCM encrypt/decrypt/delete verified (alias=${stored.keystoreAlias})")
                    } else {
                        Result.failure(IllegalStateException("Round-trip byte mismatch"))
                    }
                }
            },
            webSessionDiagnostics = app.webSessionManager.diagnostics,
            revalidateWebSessions = {
                runCatching {
                    val report = app.webSessionManager.initializeAndReconcile(forceRefreshCapability = true)
                    val snap = app.webSessionManager.diagnostics.value
                    "WebView=${snap.capabilityStatus} (${snap.webViewProviderPackage ?: "none"} ${snap.webViewProviderVersion ?: ""}) · health=${snap.sessionHealth} · orphans=${report.orphanedStoreHandles.size} · purged=${report.purgedOrphanHandles.size}"
                }
            },
            secretMetadataCount = app.database.secretMetadataDao().observeCount(),
            auditEventCount = app.database.auditEventDao().observeCount(),
            providerRegistry = app.providerRegistry,
            multiAccountManager = app.multiAccountManager,
            parallelExecutionEngine = app.parallelExecutionEngine,
            aiFileAnalysisCoordinator = app.aiFileAnalysisCoordinator,
            collaborationManager = app.collaborationManager,
            fileSharingManager = app.fileSharingManager,
            meetingManager = app.meetingManager,
            aiMeetingAssistant = app.aiMeetingAssistant,
            cloudBackendConfig = app.cloudBackendConfigRepository.configFlow,
            saveCloudBackendConfig = { draft ->
                app.cloudBackendConfigRepository.saveConfiguration(
                    rawSupabaseUrl = draft.supabaseUrl,
                    rawAnonKey = draft.supabaseAnonKey,
                    rawUserJwt = draft.userAccessJwt,
                    rawLiveKitWsUrl = draft.liveKitWsUrl,
                )
            },
            testCloudBackendConnection = { app.supabaseCollaborationPort.testConnection() },
            clearCloudBackendConfig = { app.cloudBackendConfigRepository.clearConfiguration() },
        )

        setContent {
            val scope = rememberCoroutineScope()
            val prefs by app.settingsRepository.preferences
                .collectAsStateWithLifecycle(initialValue = OrbitAppPreferences())

            OrbitDeskTheme(
                darkTheme = prefs.darkTheme,
                reducedMotion = prefs.reducedMotion,
            ) {
                OrbitNavHost(
                    versionMetadata = app.versionMetadata,
                    rustBridge = app.rustBridge,
                    securityRuntime = securityRuntime,
                    isDarkTheme = prefs.darkTheme,
                    reducedMotion = prefs.reducedMotion,
                    onboardingCompleted = prefs.onboardingCompleted,
                    onSetDarkTheme = { enabled ->
                        scope.launch { app.settingsRepository.setDarkTheme(enabled) }
                    },
                    onSetReducedMotion = { enabled ->
                        scope.launch { app.settingsRepository.setReducedMotion(enabled) }
                    },
                    onCompleteOnboarding = {
                        scope.launch { app.settingsRepository.setOnboardingCompleted(true) }
                    },
                )
            }
        }
    }
}
