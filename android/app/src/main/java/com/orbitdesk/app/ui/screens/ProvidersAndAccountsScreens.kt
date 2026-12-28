package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.design.components.AccountCard
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.ProviderIcon
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.feature.providers.account.CreateAccountRequest
import com.orbitdesk.feature.providers.model.AccountLifecycleState
import com.orbitdesk.feature.providers.model.AiAccount
import com.orbitdesk.feature.providers.model.ProviderCapabilityState
import com.orbitdesk.feature.providers.registry.RegisteredProviderView
import com.orbitdesk.platform.webview.capability.WebCapabilityStatus
import com.orbitdesk.platform.webview.capability.WebSessionCapability
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Screen 4: Live Provider Directory backed by M5 `ProviderRegistry` + live M4 WebView capability matrix.
 */
@Composable
fun ProviderCatalogScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onBack: () -> Unit,
    onSelectProvider: (String) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val webDiag by securityRuntime.webSessionDiagnostics.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf("All") }

    val webCapability = remember(webDiag.capabilityStatus, webDiag.webViewProviderVersion) {
        WebSessionCapability(
            status = webDiag.capabilityStatus,
            providerPackage = webDiag.webViewProviderPackage,
            providerVersionName = webDiag.webViewProviderVersion,
            providerMajorVersion = null,
            multiProfileFeatureSupported = webDiag.capabilityStatus == WebCapabilityStatus.SUPPORTED,
            deleteBrowsingDataSupported = false,
            httpCacheManagerSupported = false,
            serviceWorkerSupported = false,
            checkedAtMs = 0L,
            explanation = webDiag.capabilityExplanation,
        )
    }

    val providers: List<RegisteredProviderView> = remember(securityRuntime.providerRegistry, webCapability) {
        securityRuntime.providerRegistry?.buildCapabilityMatrix(webCapability).orEmpty()
    }

    val filters = listOf("All", "Official API", "Meta & Llama", "Muse Ecosystem", "Configurable")
    val filtered = providers.filter { item ->
        val matchesCategory = selectedFilter == "All" || item.descriptor.category == selectedFilter
        val matchesQuery = query.isBlank() ||
            item.descriptor.displayName.contains(query, ignoreCase = true) ||
            item.descriptor.providerKey.contains(query, ignoreCase = true) ||
            item.liveCapabilities.explanation.contains(query, ignoreCase = true)
        matchesCategory && matchesQuery
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "AI Provider Directory", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search Meta AI, Muse AI, OpenAI, Gemini, Claude...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                filters.take(4).forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter) },
                    )
                }
            }

            if (filtered.isEmpty()) {
                EmptyState(
                    title = "No Matching Providers",
                    description = "Try resetting your filter or connect a custom official OpenAI-compatible HTTPS API.",
                    actionLabel = "Reset Filter",
                    onAction = {
                        query = ""
                        selectedFilter = "All"
                    },
                )
            } else {
                filtered.forEach { item ->
                    val state = item.liveCapabilities.capabilityState
                    val tone = when (state) {
                        ProviderCapabilityState.AVAILABLE,
                        ProviderCapabilityState.OFFICIAL_API_ONLY,
                        -> StatusTone.Success
                        ProviderCapabilityState.WEB_SESSION_SUPPORTED,
                        ProviderCapabilityState.EXPERIMENTAL,
                        ProviderCapabilityState.AUTHENTICATION_REQUIRED,
                        -> StatusTone.Warning
                        ProviderCapabilityState.UNSUPPORTED,
                        ProviderCapabilityState.TEMPORARILY_UNAVAILABLE,
                        -> StatusTone.Error
                    }
                    GlassCard(
                        onClick = { onSelectProvider(item.descriptor.providerKey) },
                        contentDescriptionText = "${item.descriptor.displayName}. ${state.wireName}",
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProviderIcon(providerKey = iconKeyForProvider(item.descriptor.providerKey), size = 44.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.descriptor.displayName,
                                    style = typography.sectionTitle,
                                    color = colors.textPrimary,
                                )
                                StatusPill(label = state.wireName, tone = tone)
                            }
                        }
                        Text(
                            text = item.liveCapabilities.explanation,
                            style = typography.secondary,
                            color = colors.textSecondary,
                        )
                        Text(
                            text = buildString {
                                append("Streaming=${item.liveCapabilities.supportsStreaming}")
                                append(" · Parallel=${item.liveCapabilities.supportsParallelAutoDispatch}")
                                append(" · Vision=${item.liveCapabilities.supportsImageInput}")
                                append(" · Files=${item.liveCapabilities.supportsFileUpload}")
                            },
                            style = typography.numericDiagnostic,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(OrbitSpacing.md))
        }
    }
}

/**
 * Screen 5: Live Add-Account Wizard persisting metadata to Room v3 and encrypting API keys into Android Keystore Vault.
 */
@Composable
fun AddAccountWizardScreen(
    contentPadding: PaddingValues,
    initialProviderKey: String,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onBack: () -> Unit,
    onCompleteWizard: (String?) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val manager = securityRuntime.multiAccountManager
    val adapter = remember(initialProviderKey, securityRuntime.providerRegistry) {
        securityRuntime.providerRegistry?.findByKey(initialProviderKey)
            ?: securityRuntime.providerRegistry?.allAdapters()?.firstOrNull()
    }
    val descriptor = adapter?.descriptor

    var alias by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var labelsText by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("Work") }
    var selectedModel by rememberSaveable(initialProviderKey) { mutableStateOf(descriptor?.defaultModelId.orEmpty()) }
    var customEndpoint by rememberSaveable(initialProviderKey) { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") } // In-memory only; never saved in rememberSaveable!
    var setPreferred by rememberSaveable { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val categories = listOf("Work", "Personal", "Research", "Creator")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Add ${descriptor?.displayName ?: "AI"} Account", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            if (descriptor != null) {
                GlassCard(elevated = true) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(providerKey = iconKeyForProvider(descriptor.providerKey), size = 44.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = descriptor.displayName, style = typography.screenTitle, color = colors.textPrimary)
                            Text(text = descriptor.documentationNote, style = typography.secondary, color = colors.textSecondary)
                        }
                    }
                }
            }

            OutlinedTextField(
                value = alias,
                onValueChange = { alias = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Account Alias (e.g. OpenAI — Work A)") },
                singleLine = true,
            )

            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Description (optional)") },
                singleLine = true,
            )

            OutlinedTextField(
                value = labelsText,
                onValueChange = { labelsText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Labels (comma-separated, e.g. research,fast)") },
                singleLine = true,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }

            OutlinedTextField(
                value = selectedModel,
                onValueChange = { selectedModel = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Default Model ID (optional)") },
                singleLine = true,
            )

            OutlinedTextField(
                value = customEndpoint,
                onValueChange = { customEndpoint = it },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(
                        if (descriptor?.defaultCapabilities?.requiresCustomEndpointForApi == true) {
                            "Official HTTPS Base URL (required for API mode)"
                        } else {
                            "Custom HTTPS Base URL (optional override)"
                        },
                    )
                },
                singleLine = true,
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Official API Key (encrypted via Android Keystore)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Set as Preferred Account", style = typography.sectionTitle, color = colors.textPrimary)
                Switch(checked = setPreferred, onCheckedChange = { setPreferred = it })
            }

            if (feedback != null) {
                Text(text = feedback.orEmpty(), style = typography.numericDiagnostic, color = colors.statusAmber)
            }

            Button(
                onClick = {
                    if (manager == null || descriptor == null) {
                        feedback = "Account manager unavailable in preview mode."
                        return@Button
                    }
                    isSaving = true
                    feedback = null
                    val keyCopy = apiKey
                    apiKey = "" // Clear UI state immediately
                    scope.launch {
                        val labels = labelsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        val created = manager.addAccount(
                            CreateAccountRequest(
                                providerKey = descriptor.providerKey,
                                alias = alias,
                                description = description,
                                category = selectedCategory,
                                labels = labels,
                                selectedModel = selectedModel.ifBlank { null },
                                customEndpointUrl = customEndpoint.ifBlank { null },
                                setAsPreferred = setPreferred,
                                apiKey = keyCopy.ifBlank { null },
                            ),
                        )
                        isSaving = false
                        created.fold(
                            onSuccess = { acc -> onCompleteWizard(acc.id) },
                            onFailure = { err -> feedback = "Failed: ${err.message}" },
                        )
                    }
                },
                enabled = alias.isNotBlank() && !isSaving,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isSaving) "Encrypting & Saving..." else "Save Isolated Account")
            }
        }
    }
}

/**
 * Screen 6a: Live Multi-Account Manager supporting unlimited isolated accounts per provider + non-secret export.
 */
@Composable
fun AccountListScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onBack: () -> Unit,
    onAddAccount: () -> Unit,
    onOpenAccountDetail: (String) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val manager = securityRuntime.multiAccountManager
    val accounts by (manager?.observeAccounts() ?: flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val webDiag by securityRuntime.webSessionDiagnostics.collectAsStateWithLifecycle()

    var selectedCategory by rememberSaveable { mutableStateOf("All") }
    var exportPreview by remember { mutableStateOf<String?>(null) }
    val categories = listOf("All", "Work", "Personal", "Research", "Creator")

    val filtered = accounts.filter { acc ->
        selectedCategory == "All" || acc.category.equals(selectedCategory, ignoreCase = true)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(
            title = "AI Accounts (${accounts.size})",
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = {
                        scope.launch {
                            exportPreview = manager?.exportNonSecretConfigurationJson()
                                ?: "Account manager unavailable"
                        }
                    },
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = "Export non-secret config", tint = colors.textPrimary)
                }
                IconButton(onClick = onAddAccount) {
                    Icon(Icons.Outlined.Add, contentDescription = "Add account", tint = colors.textPrimary)
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                categories.take(4).forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }

            if (filtered.isEmpty()) {
                EmptyState(
                    title = "No AI Accounts Configured",
                    description = "Add unlimited isolated accounts per provider (OpenAI, Gemini, Claude, DeepSeek, Mistral, Qwen, Meta AI, Muse AI, or Custom Official API).",
                    actionLabel = "Add AI Account",
                    onAction = onAddAccount,
                )
            } else {
                filtered.forEach { acc ->
                    AccountCard(
                        providerKey = iconKeyForProvider(acc.providerKey),
                        providerLabel = buildString {
                            append(acc.providerKey.uppercase())
                            if (acc.isPreferred) append(" ★")
                            append(" · P${acc.priority}")
                        },
                        alias = acc.alias,
                        category = acc.category,
                        statusLabel = acc.lifecycleState.name,
                        statusTone = lifecycleTone(acc.lifecycleState),
                        proxyBadge = if (acc.hasStoredCredential) "Keystore Vault" else "Web / No Key",
                        onClick = { onOpenAccountDetail(acc.id) },
                    )
                }
            }

            if (exportPreview != null) {
                GlassCard {
                    Text(text = "Non-Secret Account Export (Zero Keys)", style = typography.sectionTitle, color = colors.textPrimary)
                    Text(
                        text = exportPreview.orEmpty().take(800),
                        style = typography.numericDiagnostic,
                        color = colors.textSecondary,
                    )
                }
            }

            GlassCard(elevated = true) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, tint = colors.highlightCyan)
                    Column {
                        Text(text = "Isolation & Session Health", style = typography.sectionTitle, color = colors.textPrimary)
                        Text(
                            text = "WebView MULTI_PROFILE: ${webDiag.capabilityStatus} · Managed Web Profiles: ${webDiag.managedProfileCount} · Secrets strictly in Android Keystore.",
                            style = typography.secondary,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(OrbitSpacing.md))
        }
    }
}

/**
 * Screen 6b: Live Account Details, Health Check, Model Discovery, Lifecycle Controls & Secure Removal.
 */
@Composable
fun AccountDetailScreen(
    contentPadding: PaddingValues,
    accountId: String,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onBack: () -> Unit,
    onOpenProxyManager: () -> Unit,
    onOpenWorkspace: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val manager = securityRuntime.multiAccountManager

    var account by remember { mutableStateOf<AiAccount?>(null) }
    var renameInput by rememberSaveable(accountId) { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var discoveredModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(accountId, manager) {
        account = manager?.getAccount(accountId)
        renameInput = account?.alias.orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = account?.alias ?: "Account Detail", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            val acc = account
            if (acc == null) {
                EmptyState(
                    title = "Account Not Found",
                    description = "This account may have been removed or is not yet configured.",
                    actionLabel = "Back",
                    onAction = onBack,
                )
            } else {
                GlassCard(elevated = true) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(providerKey = iconKeyForProvider(acc.providerKey), size = 48.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = acc.alias, style = typography.screenTitle, color = colors.textPrimary)
                            StatusPill(label = acc.lifecycleState.name, tone = lifecycleTone(acc.lifecycleState))
                        }
                    }
                    Text(
                        text = buildString {
                            append("Provider: ${acc.providerKey} · Model: ${acc.selectedModel ?: "default"}\n")
                            append("Priority: ${acc.priority} · Preferred: ${acc.isPreferred} · Enabled: ${acc.isEnabled}\n")
                            append("Keystore Secret: ${if (acc.hasStoredCredential) "Encrypted Ref Present" else "None"}")
                            if (!acc.lastErrorCode.isNullOrBlank()) append("\nLast Error: ${acc.lastErrorCode}")
                        },
                        style = typography.numericDiagnostic,
                        color = colors.textSecondary,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                    Button(
                        onClick = {
                            if (manager == null) return@Button
                            isBusy = true
                            scope.launch {
                                val res = manager.checkAccountHealth(acc.id)
                                account = manager.getAccount(acc.id)
                                statusMessage = res.fold(
                                    onSuccess = { r -> "Health=${r.healthy} (${r.lifecycleState}, ${r.latencyMs}ms): ${r.summary}" },
                                    onFailure = { e -> "Health check error: ${e.message}" },
                                )
                                isBusy = false
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                        Text(" Validate")
                    }
                    OutlinedButton(
                        onClick = {
                            if (manager == null) return@OutlinedButton
                            scope.launch {
                                val res = if (acc.isPaused) manager.resumeAccount(acc.id) else manager.pauseAccount(acc.id)
                                account = res.getOrNull() ?: manager.getAccount(acc.id)
                                statusMessage = if (acc.isPaused) "Account resumed." else "Account paused."
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(if (acc.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, contentDescription = null)
                        Text(if (acc.isPaused) " Resume" else " Pause")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                    OutlinedButton(
                        onClick = {
                            if (manager == null) return@OutlinedButton
                            scope.launch {
                                account = manager.setPreferredAccount(acc.id).getOrNull() ?: account
                                statusMessage = "Marked as preferred account for ${acc.providerKey}."
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Star, contentDescription = null)
                        Text(" Preferred")
                    }
                    OutlinedButton(
                        onClick = {
                            if (manager == null) return@OutlinedButton
                            scope.launch {
                                val modelsRes = manager.discoverAccountModels(acc.id)
                                modelsRes.fold(
                                    onSuccess = { list ->
                                        discoveredModels = list.map { it.id }.take(10)
                                        statusMessage = "Discovered ${list.size} model(s)."
                                    },
                                    onFailure = { err -> statusMessage = "Models: ${err.message}" },
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Discover Models")
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Rename Alias") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            if (manager == null || renameInput.isBlank()) return@Button
                            scope.launch {
                                account = manager.renameAccount(acc.id, renameInput).getOrNull() ?: account
                                statusMessage = "Account renamed."
                            }
                        },
                    ) {
                        Text("Save")
                    }
                }

                if (statusMessage != null) {
                    Text(text = statusMessage.orEmpty(), style = typography.numericDiagnostic, color = colors.highlightCyan)
                }

                if (discoveredModels.isNotEmpty()) {
                    GlassCard {
                        Text(text = "Discovered Models", style = typography.sectionTitle, color = colors.textPrimary)
                        Text(
                            text = discoveredModels.joinToString("\n"),
                            style = typography.numericDiagnostic,
                            color = colors.textSecondary,
                        )
                    }
                }

                Button(onClick = onOpenWorkspace, modifier = Modifier.fillMaxWidth()) {
                    Text("Open Isolated Workspace")
                }
                OutlinedButton(onClick = onOpenProxyManager, modifier = Modifier.fillMaxWidth()) {
                    Text("Configure Per-Account Proxy")
                }
                OutlinedButton(
                    onClick = {
                        if (manager == null) return@OutlinedButton
                        scope.launch {
                            manager.removeAccount(acc.id)
                            onBack()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null)
                    Text(" Remove Account & Wipe Credentials")
                }
            }
        }
    }
}

private fun iconKeyForProvider(providerKey: String): String = when (providerKey.lowercase()) {
    "openai" -> "chatgpt"
    "muse_ai" -> "muse"
    else -> providerKey.lowercase()
}

private fun lifecycleTone(state: AccountLifecycleState): StatusTone = when (state) {
    AccountLifecycleState.CONNECTED -> StatusTone.Success
    AccountLifecycleState.AUTHENTICATING,
    AccountLifecycleState.BUSY,
    AccountLifecycleState.PAUSED,
    AccountLifecycleState.RATE_LIMITED,
    -> StatusTone.Warning
    AccountLifecycleState.AUTH_EXPIRED,
    AccountLifecycleState.ERROR,
    AccountLifecycleState.UNSUPPORTED,
    AccountLifecycleState.REMOVING,
    -> StatusTone.Error
    AccountLifecycleState.DISCONNECTED -> StatusTone.Neutral
}
