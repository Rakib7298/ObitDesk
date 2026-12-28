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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.design.components.BroadcastTargetRow
import com.orbitdesk.core.design.components.CompareColumn
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.PromptComposer
import com.orbitdesk.core.design.components.ResponseCard
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.feature.execution.model.AccountExecutionTaskState
import com.orbitdesk.feature.execution.model.AccountTaskStatus
import com.orbitdesk.feature.execution.model.ExecutionRunStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Screen 7: Isolated Provider Workspace / Single-Account Streaming Chat.
 */
@Composable
fun WorkspaceScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onNavigate: (String) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val accounts by (securityRuntime.multiAccountManager?.observeAccounts() ?: flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeExec by (securityRuntime.parallelExecutionEngine?.activeExecution ?: MutableStateFlow(null))
        .collectAsStateWithLifecycle()

    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeAccount = accounts.firstOrNull { it.id == selectedAccountId } ?: accounts.firstOrNull()
    var draftPrompt by rememberSaveable { mutableStateOf("") }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "Workspace", style = typography.displayHero, color = colors.textPrimary)
                Text(
                    text = activeAccount?.let { "${it.alias} · ${it.providerKey.uppercase()}" }
                        ?: "Isolated per-account AI workspace",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
            StatusPill(
                label = activeAccount?.lifecycleState?.name ?: "No Account",
                tone = if (activeAccount != null) StatusTone.Info else StatusTone.Neutral,
            )
        }

        if (accounts.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                accounts.take(3).forEach { acc ->
                    FilterChip(
                        selected = activeAccount?.id == acc.id,
                        onClick = { selectedAccountId = acc.id },
                        label = { Text(acc.alias.take(14)) },
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
            OutlinedButton(onClick = { onNavigate(OrbitRoute.BROADCAST) }, modifier = Modifier.weight(1f)) {
                Text("Broadcast")
            }
            OutlinedButton(onClick = { onNavigate(OrbitRoute.COMPARE) }, modifier = Modifier.weight(1f)) {
                Text("Compare")
            }
            OutlinedButton(onClick = { onNavigate(OrbitRoute.ACCOUNTS) }, modifier = Modifier.weight(1f)) {
                Text("Accounts")
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            if (activeAccount == null) {
                EmptyState(
                    title = "Connect an Account to Start Chatting",
                    description = "OrbitDesk never fabricates AI replies. Add a verified official API account or M4-isolated web account to begin.",
                    actionLabel = "Browse Providers",
                    onAction = { onNavigate(OrbitRoute.PROVIDERS) },
                )
            } else {
                val relevantTask = activeExec?.tasks?.firstOrNull { it.accountId == activeAccount.id }
                if (relevantTask != null) {
                    ResponseCard(
                        authorLabel = relevantTask.accountAlias,
                        modelLabel = "${relevantTask.providerKey} · ${relevantTask.modelId} · ${relevantTask.durationMs}ms",
                        bodyText = relevantTask.streamedText.ifBlank {
                            relevantTask.errorMessage ?: "Executing (${relevantTask.status})..."
                        },
                        statusLabel = relevantTask.status.name,
                        statusTone = taskTone(relevantTask.status),
                    )
                }
                if (statusNotice != null) {
                    Text(text = statusNotice.orEmpty(), style = typography.numericDiagnostic, color = colors.highlightCyan)
                }
            }
        }

        PromptComposer(
            value = draftPrompt,
            onValueChange = { draftPrompt = it },
            onSubmit = {
                val target = activeAccount
                val engine = securityRuntime.parallelExecutionEngine
                if (target == null || engine == null) {
                    statusNotice = "Select or add a configured AI account first."
                    return@PromptComposer
                }
                val promptToSend = draftPrompt.trim()
                draftPrompt = ""
                scope.launch {
                    val res = engine.dispatchParallel(promptToSend, listOf(target.id))
                    statusNotice = res.fold(
                        onSuccess = { "Dispatched to ${target.alias} (${it.idempotencyKey.take(12)})" },
                        onFailure = { "Dispatch blocked: ${it.message}" },
                    )
                }
            },
            placeholder = if (activeAccount != null) "Ask ${activeAccount.alias}..." else "Add an account first...",
            attachmentsSupported = false,
        )
    }
}

/**
 * Screen 8: Live Broadcast Target Selection backed by Room v3 `MultiAccountManager`.
 */
@Composable
fun BroadcastTargetSelectionScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    initialSelectedIds: List<String> = emptyList(),
    onBack: () -> Unit,
    onConfirmTargets: (List<String>) -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val accounts by (securityRuntime.multiAccountManager?.observeAccounts() ?: flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var selected by remember(initialSelectedIds, accounts) {
        mutableStateOf(
            if (initialSelectedIds.isNotEmpty()) {
                initialSelectedIds.toSet()
            } else {
                accounts.filter { it.isEnabled && !it.isPaused }.map { it.id }.toSet()
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Select Target Accounts", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Text(
                text = "Bounded parallel execution dispatches independently per account with per-provider limits, retry backoff, and partial failure isolation.",
                style = typography.secondary,
                color = colors.textSecondary,
            )

            if (accounts.isEmpty()) {
                EmptyState(
                    title = "No Accounts Available",
                    description = "Add at least one AI account in Provider Directory before selecting broadcast targets.",
                    actionLabel = "Back",
                    onAction = onBack,
                )
            } else {
                accounts.forEach { acc ->
                    val isChecked = acc.id in selected
                    BroadcastTargetRow(
                        providerKey = if (acc.providerKey == "openai") "chatgpt" else acc.providerKey,
                        targetName = acc.alias,
                        subtitle = "${acc.providerKey.uppercase()} · ${acc.selectedModel ?: "default"} · P${acc.priority}",
                        selected = isChecked,
                        onToggle = {
                            selected = if (isChecked) selected - acc.id else selected + acc.id
                        },
                        statusLabel = acc.lifecycleState.name,
                        statusTone = if (acc.isEnabled && !acc.isPaused) StatusTone.Success else StatusTone.Warning,
                    )
                }
                Spacer(modifier = Modifier.height(OrbitSpacing.xs))
                Button(
                    onClick = { onConfirmTargets(selected.toList()) },
                    enabled = selected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Confirm ${selected.size} Account(s)")
                }
            }
        }
    }
}

/**
 * Screen 9: Live Multi-Account Parallel Execution Composer & Monitor Dashboard.
 */
@Composable
fun BroadcastScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    selectedAccountIds: List<String> = emptyList(),
    onBack: () -> Unit,
    onSelectTargets: () -> Unit,
    onOpenCompare: () -> Unit = {},
    onOpenTemplates: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val accounts by (securityRuntime.multiAccountManager?.observeAccounts() ?: flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeExec by (securityRuntime.parallelExecutionEngine?.activeExecution ?: MutableStateFlow(null))
        .collectAsStateWithLifecycle()

    val effectiveTargets = remember(selectedAccountIds, accounts) {
        if (selectedAccountIds.isNotEmpty()) selectedAccountIds else accounts.filter { it.isEnabled && !it.isPaused }.map { it.id }
    }
    var prompt by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "Parallel AI Broadcast", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
        ) {
            Text(
                text = "Selected: ${effectiveTargets.size} account(s) · Bounded concurrency (max 4 global / 2 per provider) · Per-account queues & retries.",
                style = typography.secondary,
                color = colors.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                OutlinedButton(onClick = onSelectTargets, modifier = Modifier.weight(1f)) {
                    Text("Targets (${effectiveTargets.size})")
                }
                OutlinedButton(onClick = onOpenCompare, modifier = Modifier.weight(1f)) {
                    Text("Compare")
                }
                OutlinedButton(onClick = onOpenTemplates, modifier = Modifier.weight(1f)) {
                    Text("Templates")
                }
            }

            PromptComposer(
                value = prompt,
                onValueChange = { prompt = it },
                onSubmit = {
                    val engine = securityRuntime.parallelExecutionEngine
                    if (engine == null || effectiveTargets.isEmpty()) {
                        feedback = "Configure and select at least one AI account first."
                        return@PromptComposer
                    }
                    val text = prompt.trim()
                    prompt = ""
                    scope.launch {
                        val res = engine.dispatchParallel(text, effectiveTargets)
                        feedback = res.fold(
                            onSuccess = { "Run ${it.executionId.take(10)} dispatched across ${it.tasks.size} account(s)." },
                            onFailure = { "Dispatch blocked: ${it.message}" },
                        )
                    }
                },
                placeholder = "Submit one prompt across all selected accounts...",
                enabled = true,
            )

            if (feedback != null) {
                Text(text = feedback.orEmpty(), style = typography.numericDiagnostic, color = colors.highlightCyan)
            }

            val exec = activeExec
            if (exec != null) {
                val progress = if (exec.tasks.isEmpty()) 0f else exec.completedCount.toFloat() / exec.tasks.size.toFloat()
                GlassCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "Execution Monitor (${exec.status})", style = typography.sectionTitle, color = colors.textPrimary)
                        Text(
                            text = "${exec.completedCount} / ${exec.tasks.size}",
                            style = typography.numericDiagnostic,
                            color = colors.highlightCyan,
                        )
                    }
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    if (exec.status == ExecutionRunStatus.RUNNING) {
                        OutlinedButton(
                            onClick = {
                                scope.launch { securityRuntime.parallelExecutionEngine?.cancelExecution(exec.executionId) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Cancel Entire Run")
                        }
                    }
                }

                exec.tasks.forEach { task ->
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "${task.accountAlias} (${task.providerKey})", style = typography.sectionTitle, color = colors.textPrimary)
                                Text(
                                    text = "Queue #${task.queuePosition} · ${task.durationMs}ms · Retries: ${task.retryCount}" +
                                        (task.rateLimitRetryAfterMs?.let { " · Backoff ${it}ms" } ?: ""),
                                    style = typography.numericDiagnostic,
                                    color = colors.textSecondary,
                                )
                            }
                            StatusPill(label = task.status.name, tone = taskTone(task.status))
                        }
                        if (task.streamedText.isNotBlank()) {
                            Text(
                                text = task.streamedText.take(360),
                                style = typography.secondary,
                                color = colors.textPrimary,
                            )
                        } else if (!task.errorMessage.isNullOrBlank()) {
                            Text(
                                text = "${task.errorCode ?: "ERR"}: ${task.errorMessage}",
                                style = typography.secondary,
                                color = colors.statusAmber,
                            )
                        }
                        if (!task.isTerminal) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        securityRuntime.parallelExecutionEngine?.cancelAccountTask(exec.executionId, task.accountId)
                                    }
                                },
                            ) {
                                Text("Cancel Task")
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Screen 10: Live Multi-Column AI Response Comparison, Agreements/Disagreements & Consolidated Synthesis.
 */
@Composable
fun CompareScreen(
    contentPadding: PaddingValues,
    isExpandedWidth: Boolean,
    securityRuntime: OrbitSecurityRuntime = OrbitSecurityRuntime(pinLockManager = null),
    onBack: () -> Unit,
    onSaveToNotes: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val activeExec by (securityRuntime.parallelExecutionEngine?.activeExecution ?: MutableStateFlow(null))
        .collectAsStateWithLifecycle()

    var activeCompactTab by rememberSaveable { mutableStateOf(0) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        OrbitSubScreenTopBar(title = "AI Response Comparison", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(OrbitSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OrbitSpacing.md),
        ) {
            val exec = activeExec
            if (exec == null || exec.tasks.isEmpty()) {
                EmptyState(
                    title = "No Parallel Run to Compare Yet",
                    description = "Run a multi-account prompt in Parallel AI Broadcast to compare streaming responses side-by-side and generate a consolidated synthesis.",
                    actionLabel = "Back",
                    onAction = onBack,
                )
            } else {
                Text(
                    text = "Prompt: \"${exec.promptText.take(120)}\" · ${exec.succeededCount}/${exec.tasks.size} succeeded",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )

                val tasks = exec.tasks
                val safeIdx = activeCompactTab.coerceIn(0, tasks.lastIndex)

                if (!isExpandedWidth) {
                    Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
                        tasks.forEachIndexed { index, task ->
                            FilterChip(
                                selected = safeIdx == index,
                                onClick = { activeCompactTab = index },
                                label = {
                                    Text((if (task.isPinned) "★ " else "") + task.accountAlias.take(12))
                                },
                            )
                        }
                    }
                    CompareTaskCard(
                        task = tasks[safeIdx],
                        onCopy = {
                            clipboard.setText(AnnotatedString(tasks[safeIdx].streamedText))
                            actionFeedback = "Copied ${tasks[safeIdx].accountAlias} response."
                        },
                        onPin = {
                            scope.launch {
                                securityRuntime.parallelExecutionEngine?.togglePin(exec.executionId, tasks[safeIdx].accountId)
                            }
                        },
                        onSave = {
                            scope.launch {
                                val res = securityRuntime.parallelExecutionEngine?.saveResponseToNotes(
                                    exec.executionId,
                                    tasks[safeIdx].accountId,
                                )
                                actionFeedback = res?.fold(
                                    onSuccess = { "Saved to Notes ($it)." },
                                    onFailure = { "Save failed: ${it.message}" },
                                )
                            }
                        },
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
                    ) {
                        tasks.take(4).forEach { task ->
                            CompareTaskCard(
                                task = task,
                                modifier = Modifier.weight(1f),
                                onCopy = {
                                    clipboard.setText(AnnotatedString(task.streamedText))
                                    actionFeedback = "Copied ${task.accountAlias} response."
                                },
                                onPin = {
                                    scope.launch {
                                        securityRuntime.parallelExecutionEngine?.togglePin(exec.executionId, task.accountId)
                                    }
                                },
                                onSave = {
                                    scope.launch {
                                        val res = securityRuntime.parallelExecutionEngine?.saveResponseToNotes(
                                            exec.executionId,
                                            task.accountId,
                                        )
                                        actionFeedback = res?.fold(
                                            onSuccess = { "Saved to Notes ($it)." },
                                            onFailure = { "Save failed: ${it.message}" },
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                val comparison = exec.comparison
                if (comparison != null) {
                    GlassCard(elevated = true) {
                        Text(
                            text = "Agreements, Divergences & Consolidated Draft",
                            style = typography.sectionTitle,
                            color = colors.textPrimary,
                        )
                        if (comparison.consensusTerms.isNotEmpty()) {
                            Text(
                                text = "Shared Themes (Agreement): ${comparison.consensusTerms.joinToString(", ")}",
                                style = typography.numericDiagnostic,
                                color = colors.highlightCyan,
                            )
                        }
                        Text(
                            text = comparison.consolidatedMarkdown,
                            style = typography.secondary,
                            color = colors.textSecondary,
                        )
                    }
                }

                if (actionFeedback != null) {
                    Text(text = actionFeedback.orEmpty(), style = typography.numericDiagnostic, color = colors.highlightCyan)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(OrbitSpacing.sm)) {
                    Button(onClick = onSaveToNotes, modifier = Modifier.weight(1f)) {
                        Text("Open Notes")
                    }
                    OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                        Text("Back")
                    }
                }
            }
        }
    }
}

@Composable
private fun CompareTaskCard(
    task: AccountExecutionTaskState,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onPin: () -> Unit,
    onSave: () -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(OrbitSpacing.xs)) {
        CompareColumn(
            providerKey = if (task.providerKey == "openai") "chatgpt" else task.providerKey,
            accountLabel = (if (task.isPinned) "★ " else "") + task.accountAlias,
            modelLabel = "${task.modelId} · ${task.durationMs}ms",
            statusLabel = task.status.name,
            statusTone = taskTone(task.status),
            responseText = task.streamedText.ifBlank { task.errorMessage ?: "Pending..." },
            onCopy = onCopy,
            onSaveToNotes = onSave,
        )
        OutlinedButton(onClick = onPin, modifier = Modifier.fillMaxWidth()) {
            Text(if (task.isPinned) "Unpin Answer" else "Pin Answer")
        }
    }
}

private fun taskTone(status: AccountTaskStatus): StatusTone = when (status) {
    AccountTaskStatus.SUCCEEDED -> StatusTone.Success
    AccountTaskStatus.STREAMING,
    AccountTaskStatus.RUNNING,
    -> StatusTone.Info
    AccountTaskStatus.QUEUED,
    AccountTaskStatus.RETRYING,
    AccountTaskStatus.RATE_LIMITED,
    -> StatusTone.Warning
    AccountTaskStatus.FAILED,
    AccountTaskStatus.CANCELLED,
    AccountTaskStatus.UNSUPPORTED,
    -> StatusTone.Error
}
