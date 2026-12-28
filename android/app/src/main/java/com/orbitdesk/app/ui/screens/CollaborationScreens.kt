package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.LoadingSkeleton
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.feature.collaboration.model.AiConversationPermissionScope
import com.orbitdesk.feature.collaboration.model.ChannelType
import com.orbitdesk.feature.collaboration.model.CollaborationBackendStatus
import com.orbitdesk.feature.collaboration.model.MessageSyncState
import com.orbitdesk.feature.collaboration.model.WorkspaceRole
import com.orbitdesk.feature.collaboration.model.WorkspaceType
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private enum class CollabTab(val label: String) {
    WORKSPACES("Workspaces"),
    CHANNELS("Channels & Chat"),
    MEMBERS("Members & RBAC"),
    SHARED_AI("Shared AI"),
}

private const val LOCAL_DEFAULT_USER_ID = "local_owner"
private const val LOCAL_DEFAULT_USER_NAME = "You (Local Owner)"

/**
 * M5.4 AI Collaboration Workspace screen backed live by [CollaborationWorkspaceManager].
 * Supports loading, empty, error, offline (local-only outbox), and permission-denied states.
 */
@Composable
fun CollaborationHubScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val manager = securityRuntime.collaborationManager
    val scope = rememberCoroutineScope()

    var activeTab by rememberSaveable { mutableStateOf(CollabTab.WORKSPACES) }
    var selectedWorkspaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedChannelId by rememberSaveable { mutableStateOf<String?>(null) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var errorBanner by rememberSaveable { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        OrbitSubScreenTopBar(title = "AI Collaboration", onBack = onBack)

        if (manager == null) {
            ErrorState(
                title = "Collaboration Engine Unavailable",
                message = "CollaborationWorkspaceManager is not initialized in this preview/runtime.",
                retryLabel = "Go Back",
                onRetry = onBack,
            )
            return@Column
        }

        val backendStatus = manager.backendStatus
        val workspaces by remember(manager) { manager.observeWorkspaces() }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        val privacy by manager.privacySettings.collectAsStateWithLifecycle()

        val activeWorkspace = workspaces.firstOrNull { it.id == selectedWorkspaceId }
            ?: workspaces.firstOrNull()
        val effectiveWorkspaceId = activeWorkspace?.id

        val members by remember(manager, effectiveWorkspaceId) {
            if (effectiveWorkspaceId != null) manager.observeMembers(effectiveWorkspaceId) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val channels by remember(manager, effectiveWorkspaceId) {
            if (effectiveWorkspaceId != null) manager.observeChannels(effectiveWorkspaceId) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val activeChannel = channels.firstOrNull { it.id == selectedChannelId }
            ?: channels.firstOrNull()
        val effectiveChannelId = activeChannel?.id

        val messages by remember(manager, effectiveChannelId) {
            if (effectiveChannelId != null) manager.observeMessages(effectiveChannelId) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val sharedAiSessions by remember(manager, effectiveWorkspaceId) {
            if (effectiveWorkspaceId != null) {
                manager.observeWorkspaceSharedAiConversations(effectiveWorkspaceId)
            } else {
                flowOf(emptyList())
            }
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        // Honest backend / offline sync indicator
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "Sync & Authorization", style = typography.sectionTitle, color = colors.textPrimary)
                    StatusPill(
                        label = backendStatus.label,
                        tone = when (backendStatus) {
                            CollaborationBackendStatus.CONNECTED -> StatusTone.Success
                            CollaborationBackendStatus.LOCAL_ONLY_BACKEND_NOT_CONFIGURED,
                            CollaborationBackendStatus.OFFLINE,
                            -> StatusTone.Warning
                            CollaborationBackendStatus.AUTH_REQUIRED,
                            CollaborationBackendStatus.ERROR,
                            -> StatusTone.Error
                        },
                    )
                }
                Text(
                    text = if (backendStatus == CollaborationBackendStatus.LOCAL_ONLY_BACKEND_NOT_CONFIGURED) {
                        "Local-first Room v4 mode active. Messages queue safely in the idempotent offline outbox until you deploy backend/supabase/ SQL RLS & configure project keys. RBAC is enforced locally and mirrored in PostgreSQL RLS."
                    } else {
                        "Connected to configured Realtime collaboration backend with server-enforced RLS."
                    },
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
        }

        if (isBusy) {
            LoadingSkeleton(lines = 2)
        }

        errorBanner?.let { err ->
            val isDenied = err.contains("PERMISSION_DENIED", ignoreCase = true)
            ErrorState(
                title = if (isDenied) "Permission Denied" else "Collaboration Action Failed",
                message = err,
                retryLabel = "Dismiss",
                onRetry = { errorBanner = null },
            )
        }

        statusMessage?.let { msg ->
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = msg,
                        style = typography.secondary,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { statusMessage = null }) {
                        Text("OK")
                    }
                }
            }
        }

        // Section selector chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CollabTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.label, maxLines = 1) },
                )
            }
        }

        when (activeTab) {
            CollabTab.WORKSPACES -> {
                var newWsName by rememberSaveable { mutableStateOf("") }
                var newWsDesc by rememberSaveable { mutableStateOf("") }
                var newWsType by rememberSaveable { mutableStateOf(WorkspaceType.TEAM) }

                GlassCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Create Workspace", style = typography.sectionTitle, color = colors.textPrimary)
                        OutlinedTextField(
                            value = newWsName,
                            onValueChange = { newWsName = it },
                            label = { Text("Workspace name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = newWsDesc,
                            onValueChange = { newWsDesc = it },
                            label = { Text("Description (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                WorkspaceType.PERSONAL,
                                WorkspaceType.TEAM,
                                WorkspaceType.PROJECT,
                                WorkspaceType.SHARED_AI,
                            ).forEach { wsType ->
                                FilterChip(
                                    selected = newWsType == wsType,
                                    onClick = { newWsType = wsType },
                                    label = { Text(wsType.wireName) },
                                )
                            }
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    isBusy = true
                                    errorBanner = null
                                    manager.createWorkspace(
                                        name = newWsName,
                                        type = newWsType,
                                        description = newWsDesc,
                                        ownerUserId = LOCAL_DEFAULT_USER_ID,
                                        ownerDisplayName = LOCAL_DEFAULT_USER_NAME,
                                    ).onSuccess { created ->
                                        selectedWorkspaceId = created.id
                                        newWsName = ""
                                        newWsDesc = ""
                                        statusMessage = "Workspace '${created.name}' created with default #general channel."
                                    }.onFailure { err ->
                                        errorBanner = err.message ?: "Unable to create workspace"
                                    }
                                    isBusy = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Create Workspace")
                        }
                    }
                }

                if (workspaces.isEmpty()) {
                    EmptyState(
                        title = "No Workspaces Yet",
                        description = "Create a Personal, Team, Project, or Shared AI workspace above to start collaborating.",
                    )
                } else {
                    workspaces.forEach { ws ->
                        val isSelected = ws.id == effectiveWorkspaceId
                        GlassCard(
                            elevated = isSelected,
                            onClick = {
                                selectedWorkspaceId = ws.id
                                selectedChannelId = null
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(text = ws.name, style = typography.sectionTitle, color = colors.textPrimary)
                                    Text(
                                        text = ws.description.ifBlank { "Type: ${ws.type.wireName}" },
                                        style = typography.secondary,
                                        color = colors.textSecondary,
                                    )
                                }
                                StatusPill(
                                    label = if (isSelected) "Active" else ws.type.wireName,
                                    tone = if (isSelected) StatusTone.Success else StatusTone.Info,
                                )
                            }
                        }
                    }
                }

                // Read receipt & presence privacy controls
                GlassCard {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(text = "Presence & Privacy Controls", style = typography.sectionTitle, color = colors.textPrimary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Send read receipts", style = typography.secondary, color = colors.textPrimary)
                            Switch(
                                checked = privacy.sendReadReceipts,
                                onCheckedChange = { enabled ->
                                    manager.updatePrivacySettings(privacy.copy(sendReadReceipts = enabled))
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Broadcast typing indicators", style = typography.secondary, color = colors.textPrimary)
                            Switch(
                                checked = privacy.broadcastTypingIndicators,
                                onCheckedChange = { enabled ->
                                    manager.updatePrivacySettings(privacy.copy(broadcastTypingIndicators = enabled))
                                },
                            )
                        }
                    }
                }
            }

            CollabTab.CHANNELS -> {
                if (effectiveWorkspaceId == null) {
                    EmptyState(
                        title = "Select or Create a Workspace",
                        description = "Channels and direct messages belong to an explicit workspace scope.",
                    )
                } else {
                    var newChannelName by rememberSaveable { mutableStateOf("") }
                    var newChannelType by rememberSaveable { mutableStateOf(ChannelType.CHANNEL) }
                    var composerText by rememberSaveable { mutableStateOf("") }
                    var searchQuery by rememberSaveable { mutableStateOf("") }
                    var searchCountText by remember { mutableStateOf<String?>(null) }

                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Channels in ${activeWorkspace?.name ?: "Workspace"}",
                                style = typography.sectionTitle,
                                color = colors.textPrimary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                channels.forEach { ch ->
                                    FilterChip(
                                        selected = ch.id == effectiveChannelId,
                                        onClick = { selectedChannelId = ch.id },
                                        label = { Text("#${ch.name}") },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = newChannelName,
                                    onValueChange = { newChannelName = it },
                                    label = { Text("New channel or DM") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            manager.createChannel(
                                                workspaceId = effectiveWorkspaceId,
                                                actorUserId = LOCAL_DEFAULT_USER_ID,
                                                name = newChannelName,
                                                type = newChannelType,
                                            ).onSuccess { created ->
                                                selectedChannelId = created.id
                                                newChannelName = ""
                                            }.onFailure { errorBanner = it.message }
                                        }
                                    },
                                ) {
                                    Text("Add")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(ChannelType.CHANNEL, ChannelType.DIRECT, ChannelType.GROUP).forEach { ct ->
                                    FilterChip(
                                        selected = newChannelType == ct,
                                        onClick = { newChannelType = ct },
                                        label = { Text(ct.wireName) },
                                    )
                                }
                            }
                        }
                    }

                    // Search bar
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                label = { Text("Search workspace messages") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        manager.searchWorkspaceMessages(
                                            workspaceId = effectiveWorkspaceId,
                                            actorUserId = LOCAL_DEFAULT_USER_ID,
                                            query = searchQuery,
                                        ).onSuccess { hits ->
                                            searchCountText = "${hits.size} match(es) found for '$searchQuery'"
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                            ) {
                                Text("Search")
                            }
                        }
                        searchCountText?.let {
                            Text(text = it, style = typography.label, color = colors.textSecondary)
                        }
                    }

                    if (effectiveChannelId != null) {
                        if (messages.isEmpty()) {
                            EmptyState(
                                title = "No Messages in #${activeChannel?.name}",
                                description = "Send a message below. Messages persist with unique idempotency keys in the offline-safe queue.",
                            )
                        } else {
                            messages.forEach { msg ->
                                GlassCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = msg.senderName + if (msg.isEdited) " (edited)" else "",
                                                style = typography.label,
                                                color = colors.textPrimary,
                                            )
                                            StatusPill(
                                                label = when {
                                                    msg.isPinned -> "Pinned"
                                                    msg.syncState == MessageSyncState.SYNCED -> "Synced"
                                                    else -> "Queued Offline"
                                                },
                                                tone = if (msg.syncState == MessageSyncState.SYNCED) {
                                                    StatusTone.Success
                                                } else {
                                                    StatusTone.Warning
                                                },
                                            )
                                        }
                                        Text(
                                            text = msg.bodyText,
                                            style = typography.body,
                                            color = colors.textPrimary,
                                        )
                                        if (msg.reactions.isNotEmpty()) {
                                            Text(
                                                text = msg.reactions.entries.joinToString("  ") { "${it.key} ${it.value.size}" },
                                                style = typography.label,
                                                color = colors.textSecondary,
                                            )
                                        }
                                        if (!msg.isDeleted) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                OutlinedButton(
                                                    onClick = {
                                                        scope.launch {
                                                            manager.toggleReaction(
                                                                effectiveWorkspaceId,
                                                                msg.id,
                                                                LOCAL_DEFAULT_USER_ID,
                                                                "👍",
                                                            ).onFailure { errorBanner = it.message }
                                                        }
                                                    },
                                                ) { Text("👍") }
                                                OutlinedButton(
                                                    onClick = {
                                                        scope.launch {
                                                            manager.togglePinMessage(
                                                                effectiveWorkspaceId,
                                                                msg.id,
                                                                LOCAL_DEFAULT_USER_ID,
                                                            ).onFailure { errorBanner = it.message }
                                                        }
                                                    },
                                                ) { Text(if (msg.isPinned) "Unpin" else "Pin") }
                                                OutlinedButton(
                                                    onClick = {
                                                        scope.launch {
                                                            manager.deleteMessage(
                                                                effectiveWorkspaceId,
                                                                msg.id,
                                                                LOCAL_DEFAULT_USER_ID,
                                                            ).onFailure { errorBanner = it.message }
                                                        }
                                                    },
                                                ) { Text("Delete") }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Composer
                        GlassCard {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = composerText,
                                    onValueChange = { composerText = it },
                                    label = { Text("Message #${activeChannel?.name}") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = {
                                        scope.launch {
                                            manager.sendMessage(
                                                workspaceId = effectiveWorkspaceId,
                                                channelId = effectiveChannelId,
                                                senderUserId = LOCAL_DEFAULT_USER_ID,
                                                senderName = LOCAL_DEFAULT_USER_NAME,
                                                bodyText = composerText,
                                            ).onSuccess {
                                                composerText = ""
                                            }.onFailure { errorBanner = it.message }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Send Message")
                                }
                            }
                        }
                    }
                }
            }

            CollabTab.MEMBERS -> {
                if (effectiveWorkspaceId == null) {
                    EmptyState(
                        title = "No Active Workspace",
                        description = "Create or select a workspace first to manage roles and invitations.",
                    )
                } else {
                    var inviteeInput by rememberSaveable { mutableStateOf("") }
                    var inviteRole by rememberSaveable { mutableStateOf(WorkspaceRole.MEMBER) }
                    var generatedToken by remember { mutableStateOf<String?>(null) }
                    var acceptTokenInput by rememberSaveable { mutableStateOf("") }

                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "Invite Member (SHA-256 One-Time Token)", style = typography.sectionTitle, color = colors.textPrimary)
                            OutlinedTextField(
                                value = inviteeInput,
                                onValueChange = { inviteeInput = it },
                                label = { Text("Invitee email or handle") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    WorkspaceRole.ADMIN,
                                    WorkspaceRole.MODERATOR,
                                    WorkspaceRole.MEMBER,
                                    WorkspaceRole.GUEST,
                                ).forEach { role ->
                                    FilterChip(
                                        selected = inviteRole == role,
                                        onClick = { inviteRole = role },
                                        label = { Text(role.wireName) },
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        manager.inviteMember(
                                            workspaceId = effectiveWorkspaceId,
                                            actorUserId = LOCAL_DEFAULT_USER_ID,
                                            inviteeIdentifier = inviteeInput,
                                            assignedRole = inviteRole,
                                        ).onSuccess { inv ->
                                            generatedToken = inv.oneTimeInviteToken
                                            inviteeInput = ""
                                            statusMessage = "Expiring invite issued (only SHA-256 digest stored in DB)."
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Generate Expiring Invite")
                            }
                            generatedToken?.let { token ->
                                Text(
                                    text = "One-time token (share securely; never stored in plaintext): $token",
                                    style = typography.label,
                                    color = colors.accentCobalt,
                                )
                            }
                        }
                    }

                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "Accept Invitation Token", style = typography.sectionTitle, color = colors.textPrimary)
                            OutlinedTextField(
                                value = acceptTokenInput,
                                onValueChange = { acceptTokenInput = it },
                                label = { Text("Paste orb_inv_... token") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        manager.respondToInvitation(
                                            oneTimeInviteToken = acceptTokenInput,
                                            userId = "invited_${System.currentTimeMillis() % 10000}",
                                            displayName = "Invited Collaborator",
                                            accept = true,
                                        ).onSuccess { joined ->
                                            acceptTokenInput = ""
                                            statusMessage = "Invitation accepted as ${joined?.role?.wireName}."
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Accept Invite")
                            }
                        }
                    }

                    members.forEach { member ->
                        GlassCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = member.displayName, style = typography.sectionTitle, color = colors.textPrimary)
                                    Text(text = "Role: ${member.role.wireName}", style = typography.secondary, color = colors.textSecondary)
                                }
                                if (member.role != WorkspaceRole.OWNER) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                manager.removeMember(
                                                    workspaceId = effectiveWorkspaceId,
                                                    actorUserId = LOCAL_DEFAULT_USER_ID,
                                                    targetUserId = member.userId,
                                                ).onFailure { errorBanner = it.message }
                                            }
                                        },
                                    ) {
                                        Text("Remove")
                                    }
                                } else {
                                    StatusPill(label = "Owner", tone = StatusTone.Success)
                                }
                            }
                        }
                    }
                }
            }

            CollabTab.SHARED_AI -> {
                if (effectiveWorkspaceId == null) {
                    EmptyState(
                        title = "No Active Workspace",
                        description = "Private AI conversations stay strictly owner-only. Select a workspace to create an explicitly scoped Shared AI session.",
                    )
                } else {
                    var sessionTitle by rememberSaveable { mutableStateOf("") }
                    var selectedScope by rememberSaveable { mutableStateOf(AiConversationPermissionScope.WORKSPACE_MEMBERS) }
                    var commentDraft by rememberSaveable { mutableStateOf("") }

                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "New Shared AI Conversation", style = typography.sectionTitle, color = colors.textPrimary)
                            Text(
                                text = "Explicit workspace scope required. Private conversations are NEVER exposed automatically.",
                                style = typography.secondary,
                                color = colors.textSecondary,
                            )
                            OutlinedTextField(
                                value = sessionTitle,
                                onValueChange = { sessionTitle = it },
                                label = { Text("Session title (e.g., Q3 Architecture Review)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    AiConversationPermissionScope.WORKSPACE_MEMBERS,
                                    AiConversationPermissionScope.WORKSPACE_MODERATORS_PLUS,
                                    AiConversationPermissionScope.EXPLICIT_COLLABORATORS,
                                ).forEach { sc ->
                                    FilterChip(
                                        selected = selectedScope == sc,
                                        onClick = { selectedScope = sc },
                                        label = { Text(sc.wireName) },
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        manager.createSharedAiConversation(
                                            workspaceId = effectiveWorkspaceId,
                                            actorUserId = LOCAL_DEFAULT_USER_ID,
                                            title = sessionTitle,
                                            allowedProviderKeys = listOf("openai", "gemini", "claude", "deepseek"),
                                            scope = selectedScope,
                                        ).onSuccess {
                                            sessionTitle = ""
                                            statusMessage = "Shared AI session created under ${selectedScope.wireName}."
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Create Shared AI Session")
                            }
                        }
                    }

                    if (sharedAiSessions.isEmpty()) {
                        EmptyState(
                            title = "No Shared AI Sessions",
                            description = "Create a shared AI session above to collaborate on prompts, responses, comments, and follow-up tasks.",
                        )
                    } else {
                        sharedAiSessions.forEach { sess ->
                            GlassCard {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(text = sess.title, style = typography.sectionTitle, color = colors.textPrimary)
                                        StatusPill(label = sess.permissionScope.wireName, tone = StatusTone.Info)
                                    }
                                    Text(
                                        text = "Permitted providers: ${sess.allowedProviderKeys.joinToString(", ")} · Entries: ${sess.entries.size} · Tasks: ${sess.followUpTasks.size}",
                                        style = typography.label,
                                        color = colors.textSecondary,
                                    )
                                    sess.entries.takeLast(3).forEach { entry ->
                                        Text(
                                            text = "[${entry.kind}] ${entry.authorName}: ${entry.content}",
                                            style = typography.secondary,
                                            color = colors.textPrimary,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedTextField(
                                            value = commentDraft,
                                            onValueChange = { commentDraft = it },
                                            label = { Text("Add comment or prompt") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                        )
                                        OutlinedButton(
                                            onClick = {
                                                if (commentDraft.isNotBlank()) {
                                                    scope.launch {
                                                        manager.appendSharedAiEntry(
                                                            conversationId = sess.id,
                                                            actorUserId = LOCAL_DEFAULT_USER_ID,
                                                            actorName = LOCAL_DEFAULT_USER_NAME,
                                                            kind = "comment",
                                                            content = commentDraft,
                                                        ).onSuccess { commentDraft = "" }
                                                            .onFailure { errorBanner = it.message }
                                                    }
                                                }
                                            },
                                        ) { Text("Post") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
