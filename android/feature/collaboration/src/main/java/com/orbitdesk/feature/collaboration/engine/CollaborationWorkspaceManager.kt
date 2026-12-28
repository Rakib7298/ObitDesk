package com.orbitdesk.feature.collaboration.engine

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.FileSharingDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatAttachmentEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity
import com.orbitdesk.feature.collaboration.model.AiConversationPermissionScope
import com.orbitdesk.feature.collaboration.model.Channel
import com.orbitdesk.feature.collaboration.model.ChannelType
import com.orbitdesk.feature.collaboration.model.ChatMessage
import com.orbitdesk.feature.collaboration.model.CollaborationBackendPort
import com.orbitdesk.feature.collaboration.model.CollaborationBackendStatus
import com.orbitdesk.feature.collaboration.model.CreatedInvitation
import com.orbitdesk.feature.collaboration.model.FollowUpTaskItem
import com.orbitdesk.feature.collaboration.model.MessageSyncState
import com.orbitdesk.feature.collaboration.model.ReadReceiptPrivacySettings
import com.orbitdesk.feature.collaboration.model.SharedAiConversation
import com.orbitdesk.feature.collaboration.model.SharedAiEntry
import com.orbitdesk.feature.collaboration.model.UnconfiguredCollaborationBackendPort
import com.orbitdesk.feature.collaboration.model.Workspace
import com.orbitdesk.feature.collaboration.model.WorkspaceAction
import com.orbitdesk.feature.collaboration.model.WorkspaceMember
import com.orbitdesk.feature.collaboration.model.WorkspaceRbacPolicy
import com.orbitdesk.feature.collaboration.model.WorkspaceRole
import com.orbitdesk.feature.collaboration.model.WorkspaceType
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Local-first, RBAC-enforced AI Collaboration Workspace engine.
 *
 * Security invariants:
 * - Every mutation enforces [WorkspaceRbacPolicy] before writing to Room (mirroring PostgreSQL RLS).
 * - Invitations persist ONLY SHA-256 token digests (`invite_digest_sha256`), never raw invite tokens.
 * - Private AI conversations strictly require `workspaceId == null` and `PRIVATE_OWNER_ONLY` and
 *   NEVER appear in workspace queries or become accessible to other members automatically.
 * - Messages use unique `idempotencyKey` and an offline outbox queue (`QUEUED_OFFLINE`), syncing
 *   cleanly once a real Supabase backend is configured.
 */
class CollaborationWorkspaceManager(
    private val dao: CollaborationDao,
    private val fileSharingDao: FileSharingDao? = null,
    private val auditEventDao: AuditEventDao? = null,
    private val backendPort: CollaborationBackendPort = UnconfiguredCollaborationBackendPort(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val secureRandom = SecureRandom()

    private val _privacySettings = MutableStateFlow(ReadReceiptPrivacySettings())
    val privacySettings: StateFlow<ReadReceiptPrivacySettings> = _privacySettings.asStateFlow()

    val backendStatus: CollaborationBackendStatus
        get() = backendPort.status

    fun updatePrivacySettings(settings: ReadReceiptPrivacySettings) {
        _privacySettings.value = settings
    }

    fun observeWorkspaces(): Flow<List<Workspace>> =
        dao.observeWorkspaces().map { list -> list.map { it.toDomain() } }

    fun observeMembers(workspaceId: String): Flow<List<WorkspaceMember>> =
        dao.observeMembers(workspaceId).map { list -> list.map { it.toDomain() } }

    fun observeChannels(workspaceId: String): Flow<List<Channel>> =
        dao.observeChannels(workspaceId).map { list -> list.map { it.toDomain() } }

    fun observeMessages(channelId: String): Flow<List<ChatMessage>> =
        dao.observeMessages(channelId).map { list -> list.map { it.toDomain() } }

    fun observeWorkspaceSharedAiConversations(workspaceId: String): Flow<List<SharedAiConversation>> =
        dao.observeWorkspaceSharedAiConversations(workspaceId).map { list -> list.map { it.toDomain() } }

    suspend fun createWorkspace(
        name: String,
        type: WorkspaceType,
        description: String,
        ownerUserId: String,
        ownerDisplayName: String,
    ): Result<Workspace> = mutex.withLock {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return@withLock Result.failure(IllegalArgumentException("ERR_WORKSPACE_NAME_BLANK"))
        val now = clockMs()
        val wsId = "ws_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val ws = WorkspaceEntity(
            id = wsId,
            name = cleanName,
            workspaceType = type.wireName,
            description = description.trim(),
            ownerUserId = ownerUserId,
            createdAtMs = now,
            updatedAtMs = now,
        )
        dao.upsertWorkspace(ws)
        dao.upsertMember(
            WorkspaceMemberEntity(
                id = "mem_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                workspaceId = wsId,
                userId = ownerUserId,
                displayName = ownerDisplayName.trim().ifEmpty { "Owner" },
                role = WorkspaceRole.OWNER.wireName,
                joinedAtMs = now,
            ),
        )
        // Seed default #general channel
        dao.upsertChannel(
            ChannelEntity(
                id = "ch_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                workspaceId = wsId,
                name = "general",
                channelType = ChannelType.CHANNEL.wireName,
                isPrivate = type == WorkspaceType.PRIVATE,
                topic = "Workspace announcements & collaboration",
                unreadCount = 0,
                createdByUserId = ownerUserId,
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )
        recordAudit("WORKSPACE_CREATED", "Created ${type.wireName} workspace")
        Result.success(ws.toDomain())
    }

    suspend fun deleteWorkspace(workspaceId: String, actorUserId: String): Result<Unit> = mutex.withLock {
        val role = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.DELETE_WORKSPACE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        dao.deleteWorkspaceById(workspaceId)
        recordAudit("WORKSPACE_DELETED", "Owner deleted workspace")
        Result.success(Unit)
    }

    suspend fun inviteMember(
        workspaceId: String,
        actorUserId: String,
        inviteeIdentifier: String,
        assignedRole: WorkspaceRole,
        ttlMs: Long = 72L * 3_600_000L,
    ): Result<CreatedInvitation> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.INVITE_MEMBER)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        if (assignedRole == WorkspaceRole.OWNER) {
            return@withLock Result.failure(SecurityException("ERR_CANNOT_INVITE_AS_OWNER"))
        }
        val cleanInvitee = inviteeIdentifier.trim()
        if (cleanInvitee.isEmpty()) {
            return@withLock Result.failure(IllegalArgumentException("ERR_INVITEE_BLANK"))
        }

        val tokenBytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        val oneTimeToken = "orb_inv_" + tokenBytes.joinToString("") { "%02x".format(it) }
        val digest = sha256Hex(oneTimeToken)
        val now = clockMs()
        val expiresAt = now + ttlMs.coerceIn(60_000L, 14L * 86_400_000L)
        val invId = "inv_${UUID.randomUUID().toString().replace("-", "").take(12)}"

        dao.upsertInvitation(
            WorkspaceInvitationEntity(
                id = invId,
                workspaceId = workspaceId,
                inviteeIdentifier = cleanInvitee,
                role = assignedRole.wireName,
                inviteDigestSha256 = digest,
                status = "pending",
                expiresAtMs = expiresAt,
                createdByUserId = actorUserId,
                createdAtMs = now,
            ),
        )
        recordAudit("WORKSPACE_INVITE_CREATED", "Issued expiring invitation (role=${assignedRole.wireName})")
        Result.success(
            CreatedInvitation(
                invitationId = invId,
                workspaceId = workspaceId,
                inviteeIdentifier = cleanInvitee,
                role = assignedRole,
                oneTimeInviteToken = oneTimeToken,
                expiresAtMs = expiresAt,
            ),
        )
    }

    suspend fun respondToInvitation(
        oneTimeInviteToken: String,
        userId: String,
        displayName: String,
        accept: Boolean,
    ): Result<WorkspaceMember?> = mutex.withLock {
        val digest = sha256Hex(oneTimeInviteToken.trim())
        val invite = dao.findInvitationByDigest(digest)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_INVITATION_NOT_FOUND"))
        if (invite.status != "pending") {
            return@withLock Result.failure(IllegalStateException("ERR_INVITATION_ALREADY_CONSUMED"))
        }
        val now = clockMs()
        if (invite.expiresAtMs <= now) {
            dao.upsertInvitation(invite.copy(status = "expired"))
            return@withLock Result.failure(IllegalStateException("ERR_INVITATION_EXPIRED"))
        }
        if (!accept) {
            dao.upsertInvitation(invite.copy(status = "rejected"))
            return@withLock Result.success(null)
        }
        val member = WorkspaceMemberEntity(
            id = "mem_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            workspaceId = invite.workspaceId,
            userId = userId,
            displayName = displayName.trim().ifEmpty { "Member" },
            role = invite.role,
            joinedAtMs = now,
        )
        dao.upsertMember(member)
        dao.upsertInvitation(invite.copy(status = "accepted"))
        recordAudit("WORKSPACE_INVITE_ACCEPTED", "Member joined workspace as ${invite.role}")
        Result.success(member.toDomain())
    }

    suspend fun assignMemberRole(
        workspaceId: String,
        actorUserId: String,
        targetUserId: String,
        newRole: WorkspaceRole,
    ): Result<WorkspaceMember> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        val target = dao.findMember(workspaceId, targetUserId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEMBER_NOT_FOUND"))
        val currentTargetRole = parseRole(target.role)
        if (!WorkspaceRbacPolicy.canChangeTargetRole(actorRole, currentTargetRole, newRole)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val updated = target.copy(role = newRole.wireName)
        dao.upsertMember(updated)
        recordAudit("WORKSPACE_ROLE_UPDATED", "Updated member role to ${newRole.wireName}")
        Result.success(updated.toDomain())
    }

    suspend fun removeMember(
        workspaceId: String,
        actorUserId: String,
        targetUserId: String,
    ): Result<Unit> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        val target = dao.findMember(workspaceId, targetUserId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEMBER_NOT_FOUND"))
        val targetRole = parseRole(target.role)
        if (targetRole == WorkspaceRole.OWNER) {
            return@withLock Result.failure(SecurityException("ERR_CANNOT_REMOVE_OWNER"))
        }
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.REMOVE_MEMBER) ||
            (actorRole?.rank ?: 0) <= targetRole.rank
        ) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        dao.deleteMember(workspaceId, targetUserId)
        recordAudit("WORKSPACE_MEMBER_REMOVED", "Removed member from workspace")
        Result.success(Unit)
    }

    suspend fun createChannel(
        workspaceId: String,
        actorUserId: String,
        name: String,
        type: ChannelType,
        isPrivate: Boolean = false,
        topic: String = "",
    ): Result<Channel> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.CREATE_CHANNEL)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return@withLock Result.failure(IllegalArgumentException("ERR_CHANNEL_NAME_BLANK"))
        val now = clockMs()
        val ch = ChannelEntity(
            id = "ch_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            workspaceId = workspaceId,
            name = cleanName,
            channelType = type.wireName,
            isPrivate = isPrivate,
            topic = topic.trim(),
            unreadCount = 0,
            createdByUserId = actorUserId,
            createdAtMs = now,
            updatedAtMs = now,
        )
        dao.upsertChannel(ch)
        Result.success(ch.toDomain())
    }

    suspend fun sendMessage(
        workspaceId: String,
        channelId: String,
        senderUserId: String,
        senderName: String,
        bodyText: String,
        replyToMessageId: String? = null,
        idempotencyKey: String = "msg_${UUID.randomUUID().toString().replace("-", "")}",
    ): Result<ChatMessage> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, senderUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val cleanBody = bodyText.trim()
        if (cleanBody.isEmpty()) return@withLock Result.failure(IllegalArgumentException("ERR_EMPTY_MESSAGE"))

        // Idempotent deduplication
        dao.findMessageByIdempotencyKey(idempotencyKey)?.let { existing ->
            return@withLock Result.success(existing.toDomain())
        }

        val now = clockMs()
        val entity = ChatMessageEntity(
            id = "m_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            channelId = channelId,
            workspaceId = workspaceId,
            senderUserId = senderUserId,
            senderName = senderName.trim().ifEmpty { "Member" },
            bodyText = cleanBody,
            replyToMessageId = replyToMessageId,
            reactionsJson = "{}",
            isPinned = false,
            isEdited = false,
            isDeleted = false,
            idempotencyKey = idempotencyKey,
            syncState = MessageSyncState.QUEUED_OFFLINE.wireName,
            serverTimestampMs = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        dao.upsertMessage(entity)

        // Attempt immediate backend push if configured; stay honestly QUEUED_OFFLINE otherwise.
        val domain = entity.toDomain()
        val pushed = backendPort.pushQueuedMessage(domain)
        val finalEntity = pushed.fold(
            onSuccess = { serverTs ->
                entity.copy(
                    syncState = MessageSyncState.SYNCED.wireName,
                    serverTimestampMs = serverTs,
                    updatedAtMs = clockMs(),
                ).also { dao.upsertMessage(it) }
            },
            onFailure = { entity },
        )
        Result.success(finalEntity.toDomain())
    }

    suspend fun editMessage(
        workspaceId: String,
        messageId: String,
        actorUserId: String,
        newBodyText: String,
    ): Result<ChatMessage> = mutex.withLock {
        val existing = dao.findMessageById(messageId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MESSAGE_NOT_FOUND"))
        if (existing.workspaceId != workspaceId) return@withLock Result.failure(SecurityException("ERR_WORKSPACE_MISMATCH"))
        if (existing.senderUserId != actorUserId) return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        val updated = existing.copy(
            bodyText = newBodyText.trim(),
            isEdited = true,
            updatedAtMs = clockMs(),
        )
        dao.upsertMessage(updated)
        Result.success(updated.toDomain())
    }

    suspend fun deleteMessage(
        workspaceId: String,
        messageId: String,
        actorUserId: String,
    ): Result<ChatMessage> = mutex.withLock {
        val existing = dao.findMessageById(messageId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MESSAGE_NOT_FOUND"))
        if (existing.workspaceId != workspaceId) return@withLock Result.failure(SecurityException("ERR_WORKSPACE_MISMATCH"))
        val actorRole = resolveRole(workspaceId, actorUserId)
        val allowed = existing.senderUserId == actorUserId ||
            WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.PIN_OR_MODERATE_MESSAGE)
        if (!allowed) return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        val updated = existing.copy(
            bodyText = "[Message deleted]",
            isDeleted = true,
            updatedAtMs = clockMs(),
        )
        dao.upsertMessage(updated)
        Result.success(updated.toDomain())
    }

    suspend fun togglePinMessage(
        workspaceId: String,
        messageId: String,
        actorUserId: String,
    ): Result<ChatMessage> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.PIN_OR_MODERATE_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val existing = dao.findMessageById(messageId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MESSAGE_NOT_FOUND"))
        val updated = existing.copy(isPinned = !existing.isPinned, updatedAtMs = clockMs())
        dao.upsertMessage(updated)
        Result.success(updated.toDomain())
    }

    suspend fun toggleReaction(
        workspaceId: String,
        messageId: String,
        actorUserId: String,
        emoji: String,
    ): Result<ChatMessage> = mutex.withLock {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val existing = dao.findMessageById(messageId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MESSAGE_NOT_FOUND"))
        val currentMap = decodeReactions(existing.reactionsJson).toMutableMap()
        val users = currentMap[emoji].orEmpty().toMutableList()
        if (actorUserId in users) users.remove(actorUserId) else users.add(actorUserId)
        if (users.isEmpty()) currentMap.remove(emoji) else currentMap[emoji] = users
        val updated = existing.copy(
            reactionsJson = json.encodeToString(currentMap),
            updatedAtMs = clockMs(),
        )
        dao.upsertMessage(updated)
        Result.success(updated.toDomain())
    }

    suspend fun searchWorkspaceMessages(
        workspaceId: String,
        actorUserId: String,
        query: String,
    ): Result<List<ChatMessage>> {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.VIEW_WORKSPACE)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val clean = query.trim()
        if (clean.isEmpty()) return Result.success(emptyList())
        return Result.success(dao.searchMessages(workspaceId, clean).map { it.toDomain() })
    }

    suspend fun flushOfflineOutbox(): Int = mutex.withLock {
        val queued = dao.findQueuedOfflineMessages()
        var syncedCount = 0
        for (row in queued) {
            val res = backendPort.pushQueuedMessage(row.toDomain())
            res.onSuccess { serverTs ->
                dao.upsertMessage(
                    row.copy(
                        syncState = MessageSyncState.SYNCED.wireName,
                        serverTimestampMs = serverTs,
                        updatedAtMs = clockMs(),
                    ),
                )
                syncedCount++
            }
        }
        syncedCount
    }

    suspend fun loadMessagesPage(
        workspaceId: String,
        channelId: String,
        actorUserId: String,
        beforeTimestampMs: Long = Long.MAX_VALUE,
        pageSize: Int = 30,
    ): Result<List<ChatMessage>> {
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.VIEW_WORKSPACE)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val clampedLimit = pageSize.coerceIn(1, 100)
        // Room returns newest-first for cursor pagination; reverse for chronological display.
        val page = dao.findMessagesPage(channelId, beforeTimestampMs, clampedLimit)
            .map { it.toDomain() }
            .reversed()
        return Result.success(page)
    }

    suspend fun attachFileToMessage(
        workspaceId: String,
        messageId: String,
        actorUserId: String,
        fileId: String?,
        attachmentKind: String,
        displayName: String,
        mimeType: String,
        byteSize: Long,
        durationMs: Long? = null,
    ): Result<ChatAttachmentEntity> = mutex.withLock {
        val fDao = fileSharingDao
            ?: return@withLock Result.failure(IllegalStateException("ERR_FILE_DAO_UNAVAILABLE"))
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val msg = dao.findMessageById(messageId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MESSAGE_NOT_FOUND"))
        if (msg.workspaceId != workspaceId) {
            return@withLock Result.failure(SecurityException("ERR_WORKSPACE_MISMATCH"))
        }
        val attachment = ChatAttachmentEntity(
            id = "att_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            messageId = messageId,
            fileId = fileId,
            attachmentKind = attachmentKind,
            displayName = displayName.trim().take(120),
            mimeType = mimeType.trim(),
            byteSize = byteSize.coerceAtLeast(0L),
            durationMs = durationMs,
            createdAtMs = clockMs(),
        )
        fDao.upsertChatAttachment(attachment)
        Result.success(attachment)
    }

    suspend fun getMessageAttachments(messageId: String): List<ChatAttachmentEntity> =
        fileSharingDao?.findAttachmentsForMessage(messageId).orEmpty()

    // === Shared vs Private AI Conversations (STRICT ISOLATION) ===

    suspend fun createPrivateAiConversation(
        ownerUserId: String,
        title: String,
        allowedProviderKeys: List<String>,
    ): Result<SharedAiConversation> = mutex.withLock {
        val now = clockMs()
        val entity = SharedAiConversationEntity(
            id = "aic_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            workspaceId = null, // STRICT INVARIANT: private AI conversations are NEVER bound to a workspace!
            channelId = null,
            title = title.trim().ifEmpty { "Private AI Session" },
            ownerUserId = ownerUserId,
            allowedProviderKeysCsv = allowedProviderKeys.distinct().joinToString(","),
            permissionScope = AiConversationPermissionScope.PRIVATE_OWNER_ONLY.wireName,
            collaboratorUserIdsCsv = "",
            entriesJson = "[]",
            followUpTasksJson = "[]",
            createdAtMs = now,
            updatedAtMs = now,
        )
        dao.upsertSharedAiConversation(entity)
        Result.success(entity.toDomain())
    }

    suspend fun createSharedAiConversation(
        workspaceId: String,
        actorUserId: String,
        title: String,
        allowedProviderKeys: List<String>,
        scope: AiConversationPermissionScope,
        collaboratorUserIds: List<String> = emptyList(),
        channelId: String? = null,
    ): Result<SharedAiConversation> = mutex.withLock {
        if (scope == AiConversationPermissionScope.PRIVATE_OWNER_ONLY) {
            return@withLock Result.failure(IllegalArgumentException("ERR_USE_PRIVATE_API_FOR_PRIVATE_SCOPE"))
        }
        val actorRole = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(actorRole, WorkspaceAction.CREATE_SHARED_AI_SESSION)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val now = clockMs()
        val entity = SharedAiConversationEntity(
            id = "aic_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            workspaceId = workspaceId,
            channelId = channelId,
            title = title.trim().ifEmpty { "Shared AI Session" },
            ownerUserId = actorUserId,
            allowedProviderKeysCsv = allowedProviderKeys.distinct().joinToString(","),
            permissionScope = scope.wireName,
            collaboratorUserIdsCsv = (collaboratorUserIds + actorUserId).distinct().joinToString(","),
            entriesJson = "[]",
            followUpTasksJson = "[]",
            createdAtMs = now,
            updatedAtMs = now,
        )
        dao.upsertSharedAiConversation(entity)
        recordAudit("SHARED_AI_CREATED", "Created shared AI session (${scope.wireName})")
        Result.success(entity.toDomain())
    }

    suspend fun getAiConversationAuthorized(
        conversationId: String,
        requestingUserId: String,
    ): Result<SharedAiConversation> {
        val row = dao.findSharedAiConversationById(conversationId)
            ?: return Result.failure(IllegalArgumentException("ERR_CONVERSATION_NOT_FOUND"))
        val conv = row.toDomain()
        if (!canAccessAiConversation(conv, requestingUserId)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        return Result.success(conv)
    }

    suspend fun appendSharedAiEntry(
        conversationId: String,
        actorUserId: String,
        actorName: String,
        kind: String,
        content: String,
        providerKey: String? = null,
    ): Result<SharedAiConversation> = mutex.withLock {
        val row = dao.findSharedAiConversationById(conversationId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_CONVERSATION_NOT_FOUND"))
        val conv = row.toDomain()
        if (!canAccessAiConversation(conv, actorUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        if (providerKey != null && conv.allowedProviderKeys.isNotEmpty() && providerKey !in conv.allowedProviderKeys) {
            return@withLock Result.failure(SecurityException("ERR_PROVIDER_NOT_PERMITTED_IN_SESSION"))
        }
        val now = clockMs()
        val nextEntries = conv.entries + SharedAiEntry(
            id = "e_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            authorUserId = actorUserId,
            authorName = actorName,
            kind = kind,
            providerKey = providerKey,
            content = content.trim(),
            createdAtMs = now,
        )
        val updated = row.copy(
            entriesJson = json.encodeToString(nextEntries),
            updatedAtMs = now,
        )
        dao.upsertSharedAiConversation(updated)
        Result.success(updated.toDomain())
    }

    suspend fun addFollowUpTask(
        conversationId: String,
        actorUserId: String,
        title: String,
        assigneeUserId: String?,
    ): Result<SharedAiConversation> = mutex.withLock {
        val row = dao.findSharedAiConversationById(conversationId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_CONVERSATION_NOT_FOUND"))
        val conv = row.toDomain()
        if (!canAccessAiConversation(conv, actorUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val now = clockMs()
        val nextTasks = conv.followUpTasks + FollowUpTaskItem(
            id = "ft_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            title = title.trim(),
            assigneeUserId = assigneeUserId,
            completed = false,
            createdAtMs = now,
        )
        val updated = row.copy(
            followUpTasksJson = json.encodeToString(nextTasks),
            updatedAtMs = now,
        )
        dao.upsertSharedAiConversation(updated)
        Result.success(updated.toDomain())
    }

    private suspend fun canAccessAiConversation(conv: SharedAiConversation, userId: String): Boolean {
        return when (conv.permissionScope) {
            AiConversationPermissionScope.PRIVATE_OWNER_ONLY ->
                conv.workspaceId == null && conv.ownerUserId == userId
            AiConversationPermissionScope.EXPLICIT_COLLABORATORS ->
                conv.ownerUserId == userId || userId in conv.collaboratorUserIds
            AiConversationPermissionScope.WORKSPACE_MEMBERS -> {
                val wsId = conv.workspaceId ?: return false
                WorkspaceRbacPolicy.canPerform(resolveRole(wsId, userId), WorkspaceAction.CONTRIBUTE_SHARED_AI_SESSION)
            }
            AiConversationPermissionScope.WORKSPACE_MODERATORS_PLUS -> {
                val wsId = conv.workspaceId ?: return false
                WorkspaceRbacPolicy.canPerform(resolveRole(wsId, userId), WorkspaceAction.PIN_OR_MODERATE_MESSAGE)
            }
        }
    }

    private suspend fun resolveRole(workspaceId: String, userId: String): WorkspaceRole? =
        dao.findMember(workspaceId, userId)?.let { parseRole(it.role) }

    private suspend fun recordAudit(eventType: String, summary: String) {
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = "info",
                redactedSummary = summary,
                actorScope = "feature.collaboration",
                createdAtMs = clockMs(),
            ),
        )
    }

    private fun parseRole(raw: String): WorkspaceRole =
        WorkspaceRole.entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: WorkspaceRole.GUEST

    private fun decodeReactions(raw: String): Map<String, List<String>> =
        runCatching { json.decodeFromString<Map<String, List<String>>>(raw) }.getOrDefault(emptyMap())

    private fun WorkspaceEntity.toDomain() = Workspace(
        id = id,
        name = name,
        type = WorkspaceType.entries.firstOrNull { it.wireName == workspaceType } ?: WorkspaceType.TEAM,
        description = description,
        ownerUserId = ownerUserId,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    private fun WorkspaceMemberEntity.toDomain() = WorkspaceMember(
        id = id,
        workspaceId = workspaceId,
        userId = userId,
        displayName = displayName,
        role = parseRole(role),
        joinedAtMs = joinedAtMs,
    )

    private fun ChannelEntity.toDomain() = Channel(
        id = id,
        workspaceId = workspaceId,
        name = name,
        type = ChannelType.entries.firstOrNull { it.wireName == channelType } ?: ChannelType.CHANNEL,
        isPrivate = isPrivate,
        topic = topic,
        unreadCount = unreadCount,
        createdByUserId = createdByUserId,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    private fun ChatMessageEntity.toDomain() = ChatMessage(
        id = id,
        channelId = channelId,
        workspaceId = workspaceId,
        senderUserId = senderUserId,
        senderName = senderName,
        bodyText = bodyText,
        replyToMessageId = replyToMessageId,
        reactions = decodeReactions(reactionsJson),
        isPinned = isPinned,
        isEdited = isEdited,
        isDeleted = isDeleted,
        idempotencyKey = idempotencyKey,
        syncState = MessageSyncState.entries.firstOrNull { it.wireName == syncState } ?: MessageSyncState.QUEUED_OFFLINE,
        serverTimestampMs = serverTimestampMs,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    private fun SharedAiConversationEntity.toDomain() = SharedAiConversation(
        id = id,
        workspaceId = workspaceId,
        channelId = channelId,
        title = title,
        ownerUserId = ownerUserId,
        allowedProviderKeys = allowedProviderKeysCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        permissionScope = AiConversationPermissionScope.entries.firstOrNull { it.wireName == permissionScope }
            ?: AiConversationPermissionScope.PRIVATE_OWNER_ONLY,
        collaboratorUserIds = collaboratorUserIdsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        entries = runCatching { json.decodeFromString<List<SharedAiEntry>>(entriesJson) }.getOrDefault(emptyList()),
        followUpTasks = runCatching { json.decodeFromString<List<FollowUpTaskItem>>(followUpTasksJson) }.getOrDefault(emptyList()),
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun sha256Hex(raw: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
