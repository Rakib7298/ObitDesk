package com.orbitdesk.app

import android.app.Application
import com.orbitdesk.app.data.CloudBackendConfigRepository
import com.orbitdesk.app.data.OrbitSettingsRepository
import com.orbitdesk.core.common.OrbitVersionMetadata
import com.orbitdesk.core.database.OrbitDatabase
import com.orbitdesk.core.rustbridge.RustBridgeClient
import com.orbitdesk.core.rustbridge.UniFfiRustBridgeClient
import com.orbitdesk.core.security.OrbitKeystoreCipher
import com.orbitdesk.core.security.OrbitPinLockManager
import com.orbitdesk.core.security.OrbitSecretVault
import com.orbitdesk.core.security.SharedPrefsPinStateStore
import com.orbitdesk.feature.collaboration.engine.CollaborationWorkspaceManager
import com.orbitdesk.feature.collaboration.remote.SupabaseCollaborationBackendPort
import com.orbitdesk.feature.execution.engine.ParallelAiExecutionEngine
import com.orbitdesk.feature.execution.files.AiFileAnalysisCoordinator
import com.orbitdesk.feature.files.engine.SecureFileSharingManager
import com.orbitdesk.feature.files.remote.SupabaseFileStorageBackendPort
import com.orbitdesk.feature.files.worker.FileUploadRecoveryWorker
import com.orbitdesk.feature.meetings.assistant.AiMeetingAssistantEngine
import com.orbitdesk.feature.meetings.audio.AndroidMeetingAudioFocusController
import com.orbitdesk.feature.meetings.engine.MeetingManager
import com.orbitdesk.feature.meetings.webrtc.LiveKitSfuRtcEngine
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.adapter.OkHttpAiHttpTransport
import com.orbitdesk.feature.providers.registry.ProviderRegistry
import com.orbitdesk.feature.providers.vault.KeystoreAccountCredentialStore
import com.orbitdesk.platform.biometrics.OrbitBiometricAuthenticator
import com.orbitdesk.platform.webview.capability.AndroidWebKitFeatureProbe
import com.orbitdesk.platform.webview.capability.AndroidWebViewCapabilityDetector
import com.orbitdesk.platform.webview.diagnostics.WebSessionAuditLogger
import com.orbitdesk.platform.webview.lifecycle.WebSessionLifecycleReconciler
import com.orbitdesk.platform.webview.profile.AndroidProfileStoreGateway
import com.orbitdesk.platform.webview.profile.WebProfileManager
import com.orbitdesk.platform.webview.session.IsolatedWebViewHost
import com.orbitdesk.platform.webview.session.WebSessionManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class OrbitDeskApplication : Application() {

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var versionMetadata: OrbitVersionMetadata
        private set

    lateinit var rustBridge: RustBridgeClient
        private set

    lateinit var database: OrbitDatabase
        private set

    lateinit var secretVault: OrbitSecretVault
        private set

    lateinit var pinLockManager: OrbitPinLockManager
        private set

    lateinit var biometricAuthenticator: OrbitBiometricAuthenticator
        private set

    lateinit var settingsRepository: OrbitSettingsRepository
        private set

    lateinit var cloudBackendConfigRepository: CloudBackendConfigRepository
        private set

    lateinit var supabaseCollaborationPort: SupabaseCollaborationBackendPort
        private set

    lateinit var isolatedWebViewHost: IsolatedWebViewHost
        private set

    lateinit var webSessionManager: WebSessionManager
        private set

    lateinit var providerRegistry: ProviderRegistry
        private set

    lateinit var multiAccountManager: MultiAccountManager
        private set

    lateinit var parallelExecutionEngine: ParallelAiExecutionEngine
        private set

    lateinit var aiFileAnalysisCoordinator: AiFileAnalysisCoordinator
        private set

    lateinit var collaborationManager: CollaborationWorkspaceManager
        private set

    lateinit var fileSharingManager: SecureFileSharingManager
        private set

    lateinit var meetingManager: MeetingManager
        private set

    lateinit var aiMeetingAssistant: AiMeetingAssistantEngine
        private set

    override fun onCreate() {
        super.onCreate()
        versionMetadata = OrbitVersionMetadata(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            uniffiContractVersion = BuildConfig.UNIFFI_CONTRACT_VERSION,
        )
        rustBridge = UniFfiRustBridgeClient(
            expectedContractVersion = versionMetadata.uniffiContractVersion,
        )
        database = OrbitDatabase.create(this)
        secretVault = OrbitSecretVault(
            vaultDir = File(filesDir, "orbit_vault"),
            cipher = OrbitKeystoreCipher(),
            secretMetadataDao = database.secretMetadataDao(),
        )
        pinLockManager = OrbitPinLockManager(
            store = SharedPrefsPinStateStore(this),
            rustBridge = rustBridge,
        )
        biometricAuthenticator = OrbitBiometricAuthenticator(this)
        settingsRepository = OrbitSettingsRepository(database.appSettingDao())
        cloudBackendConfigRepository = CloudBackendConfigRepository(
            appSettingDao = database.appSettingDao(),
            secretVault = secretVault,
            secretMetadataDao = database.secretMetadataDao(),
            auditEventDao = database.auditEventDao(),
        )
        supabaseCollaborationPort = SupabaseCollaborationBackendPort.createDefault(
            configProvider = cloudBackendConfigRepository,
        )

        val webAuditLogger = WebSessionAuditLogger(
            rustBridge = rustBridge,
            auditEventDao = database.auditEventDao(),
        )
        val webCapabilityDetector = AndroidWebViewCapabilityDetector(
            probe = AndroidWebKitFeatureProbe(this),
        )
        val profileStoreGateway = AndroidProfileStoreGateway()
        val profileManager = WebProfileManager(
            sessionProfileDao = database.sessionProfileDao(),
            storeGateway = profileStoreGateway,
            auditLogger = webAuditLogger,
            accountExists = { accountId -> database.accountDao().findById(accountId) != null },
        )
        val reconciler = WebSessionLifecycleReconciler(
            sessionProfileDao = database.sessionProfileDao(),
            storeGateway = profileStoreGateway,
            auditLogger = webAuditLogger,
        )
        isolatedWebViewHost = IsolatedWebViewHost(this)
        webSessionManager = WebSessionManager(
            capabilityDetector = webCapabilityDetector,
            profileManager = profileManager,
            reconciler = reconciler,
            hostPort = isolatedWebViewHost,
            sessionProfileDao = database.sessionProfileDao(),
            auditLogger = webAuditLogger,
            callbackScope = appScope,
        )

        val aiTransport = OkHttpAiHttpTransport.createDefault()
        providerRegistry = ProviderRegistry.createDefault(
            providerDao = database.providerDao(),
            transport = aiTransport,
        )
        val accountCredentialStore = KeystoreAccountCredentialStore(
            secretVault = secretVault,
            secretMetadataDao = database.secretMetadataDao(),
        )
        multiAccountManager = MultiAccountManager(
            accountDao = database.accountDao(),
            registry = providerRegistry,
            credentialStore = accountCredentialStore,
            auditEventDao = database.auditEventDao(),
            rustBridge = rustBridge,
            webCapabilityProvider = { webSessionManager.currentCapability() },
            removeWebSessionProfile = { accountId -> webSessionManager.removeAccountProfile(accountId) },
        )
        parallelExecutionEngine = ParallelAiExecutionEngine(
            accountManager = multiAccountManager,
            providerRegistry = providerRegistry,
            taskDao = database.taskDao(),
            noteDao = database.noteDao(),
            rustBridge = rustBridge,
            engineScope = appScope,
        )
        aiFileAnalysisCoordinator = AiFileAnalysisCoordinator(
            accountManager = multiAccountManager,
            auditEventDao = database.auditEventDao(),
        )
        collaborationManager = CollaborationWorkspaceManager(
            dao = database.collaborationDao(),
            fileSharingDao = database.fileSharingDao(),
            auditEventDao = database.auditEventDao(),
            backendPort = supabaseCollaborationPort,
        )
        fileSharingManager = SecureFileSharingManager(
            fileDao = database.fileSharingDao(),
            collaborationDao = database.collaborationDao(),
            privateStorageRoot = File(filesDir, FileUploadRecoveryWorker.PRIVATE_FILES_DIR),
            auditEventDao = database.auditEventDao(),
            backendPort = SupabaseFileStorageBackendPort.createDefault(configProvider = cloudBackendConfigRepository),
        )
        meetingManager = MeetingManager(
            meetingDao = database.meetingDao(),
            collaborationDao = database.collaborationDao(),
            rtcEngine = LiveKitSfuRtcEngine.createDefault(configProvider = cloudBackendConfigRepository),
            audioController = AndroidMeetingAudioFocusController(this),
            auditEventDao = database.auditEventDao(),
        )
        aiMeetingAssistant = AiMeetingAssistantEngine(
            meetingDao = database.meetingDao(),
            auditEventDao = database.auditEventDao(),
        )

        appScope.launch {
            cloudBackendConfigRepository.loadFromStorage()
            webSessionManager.initializeAndReconcile(forceRefreshCapability = true)
            val webCap = webSessionManager.currentCapability()
            providerRegistry.syncCatalogToDatabase(webCap)
            multiAccountManager.reconcileAfterProcessRestart()
            collaborationManager.flushOfflineOutbox()
            fileSharingManager.resumeInterruptedUploads()
            FileUploadRecoveryWorker.schedule(this@OrbitDeskApplication)
        }
    }

    override fun onTerminate() {
        if (::database.isInitialized) {
            database.close()
        }
        if (::rustBridge.isInitialized) {
            rustBridge.close()
        }
        super.onTerminate()
    }
}
