package com.orbitdesk.feature.collaboration

import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity
import com.orbitdesk.feature.collaboration.engine.CollaborationWorkspaceManager
import com.orbitdesk.feature.collaboration.model.AiConversationPermissionScope
import com.orbitdesk.feature.collaboration.model.ChannelType
import com.orbitdesk.feature.collaboration.model.ChatMessage
import com.orbitdesk.feature.collaboration.model.CollaborationBackendPort
import com.orbitdesk.feature.collaboration.model.CollaborationBackendStatus
import com.orbitdesk.feature.collaboration.model.MessageSyncState
import com.orbitdesk.feature.collaboration.model.WorkspaceRole
import com.orbitdesk.feature.collaboration.model.WorkspaceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryCollaborationDao : CollaborationDao {
    val workspaces = LinkedHashMap<String, WorkspaceEntity>()
    val members = mutableListOf<WorkspaceMemberEntity>()
    val invitations = LinkedHashMap<String, WorkspaceInvitationEntity>()
    val channels = LinkedHashMap<String, ChannelEntity>()
    val messages = LinkedHashMap<String, ChatMessageEntity>()
    val aiConvs = LinkedHashMap<String, SharedAiConversationEntity>()

    override fun observeWorkspaces(): Flow<List<WorkspaceEntity>> = MutableStateFlow(workspaces.values.toList())
    override suspend fun findWorkspaceById(workspaceId: String): WorkspaceEntity? = workspaces[workspaceId]
    override suspend fun upsertWorkspace(workspace: WorkspaceEntity) { workspaces[workspace.id] = workspace }
    override suspend fun deleteWorkspaceById(workspaceId: String) { workspaces.remove(workspaceId) }

    override fun observeMembers(workspaceId: String): Flow<List<WorkspaceMemberEntity>> =
        MutableStateFlow(members.filter { it.workspaceId == workspaceId })
    override suspend fun findMembers(workspaceId: String): List<WorkspaceMemberEntity> =
        members.filter { it.workspaceId == workspaceId }
    override suspend fun findMember(workspaceId: String, userId: String): WorkspaceMemberEntity? =
        members.firstOrNull { it.workspaceId == workspaceId && it.userId == userId }
    override suspend fun upsertMember(member: WorkspaceMemberEntity) {
        members.removeAll { it.workspaceId == member.workspaceId && it.userId == member.userId }
        members += member
    }
    override suspend fun deleteMember(workspaceId: String, userId: String) {
        members.removeAll { it.workspaceId == workspaceId && it.userId == userId }
    }

    override suspend fun findInvitations(workspaceId: String): List<WorkspaceInvitationEntity> =
        invitations.values.filter { it.workspaceId == workspaceId }
    override suspend fun findInvitationByDigest(digest: String): WorkspaceInvitationEntity? =
        invitations.values.firstOrNull { it.inviteDigestSha256 == digest }
    override suspend fun upsertInvitation(invitation: WorkspaceInvitationEntity) { invitations[invitation.id] = invitation }

    override fun observeChannels(workspaceId: String): Flow<List<ChannelEntity>> =
        MutableStateFlow(channels.values.filter { it.workspaceId == workspaceId })
    override suspend fun findChannels(workspaceId: String): List<ChannelEntity> =
        channels.values.filter { it.workspaceId == workspaceId }
    override suspend fun findChannelById(channelId: String): ChannelEntity? = channels[channelId]
    override suspend fun upsertChannel(channel: ChannelEntity) { channels[channel.id] = channel }

    override fun observeMessages(channelId: String): Flow<List<ChatMessageEntity>> =
        MutableStateFlow(messages.values.filter { it.channelId == channelId })
    override suspend fun findMessages(channelId: String): List<ChatMessageEntity> =
        messages.values.filter { it.channelId == channelId }
    override suspend fun findMessagesPage(channelId: String, beforeTimestampMs: Long, limit: Int): List<ChatMessageEntity> =
        messages.values
            .filter { it.channelId == channelId && it.createdAtMs < beforeTimestampMs }
            .sortedByDescending { it.createdAtMs }
            .take(limit)
    override suspend fun findMessageById(messageId: String): ChatMessageEntity? = messages[messageId]
    override suspend fun findMessageByIdempotencyKey(idempotencyKey: String): ChatMessageEntity? =
        messages.values.firstOrNull { it.idempotencyKey == idempotencyKey }
    override suspend fun findQueuedOfflineMessages(): List<ChatMessageEntity> =
        messages.values.filter { it.syncState == "queued_offline" }
    override suspend fun searchMessages(workspaceId: String, query: String): List<ChatMessageEntity> =
        messages.values.filter { it.workspaceId == workspaceId && !it.isDeleted && it.bodyText.contains(query, ignoreCase = true) }
    override suspend fun upsertMessage(message: ChatMessageEntity) { messages[message.id] = message }

    override fun observeWorkspaceSharedAiConversations(workspaceId: String): Flow<List<SharedAiConversationEntity>> =
        MutableStateFlow(findWorkspaceSharedAiSync(workspaceId))
    override suspend fun findWorkspaceSharedAiConversations(workspaceId: String): List<SharedAiConversationEntity> =
        findWorkspaceSharedAiSync(workspaceId)
    override suspend fun findPrivateAiConversations(ownerUserId: String): List<SharedAiConversationEntity> =
        aiConvs.values.filter { it.ownerUserId == ownerUserId && it.workspaceId == null && it.permissionScope == "private_owner_only" }
    override suspend fun findSharedAiConversationById(conversationId: String): SharedAiConversationEntity? = aiConvs[conversationId]
    override suspend fun upsertSharedAiConversation(conversation: SharedAiConversationEntity) { aiConvs[conversation.id] = conversation }

    private fun findWorkspaceSharedAiSync(workspaceId: String) =
        aiConvs.values.filter { it.workspaceId == workspaceId && it.permissionScope != "private_owner_only" }
}

class CollaborationWorkspaceSecurityTest {

    @Test
    fun rbacEnforcesAllFiveRolesAndHashedExpiringInvitations() = runTest {
        val dao = InMemoryCollaborationDao()
        var nowMs = 100_000L
        val mgr = CollaborationWorkspaceManager(dao = dao, clockMs = { nowMs })
        assertEquals(CollaborationBackendStatus.LOCAL_ONLY_BACKEND_NOT_CONFIGURED, mgr.backendStatus)

        val ws = mgr.createWorkspace("Research Team", WorkspaceType.TEAM, "Core AI ops", "u_owner", "Owner").getOrThrow()

        // Owner invites Member & Guest -> verify raw invite token NEVER stored in DB!
        val memberInv = mgr.inviteMember(ws.id, "u_owner", "alice@team", WorkspaceRole.MEMBER).getOrThrow()
        val guestInv = mgr.inviteMember(ws.id, "u_owner", "bob@guest", WorkspaceRole.GUEST).getOrThrow()
        dao.invitations.values.forEach { stored ->
            assertFalse("Raw invite token must NEVER be stored in DB!", stored.inviteDigestSha256.contains(memberInv.oneTimeInviteToken))
            assertEquals(64, stored.inviteDigestSha256.length)
        }

        // Accept member & guest invitations
        mgr.respondToInvitation(memberInv.oneTimeInviteToken, "u_member", "Alice", accept = true).getOrThrow()
        mgr.respondToInvitation(guestInv.oneTimeInviteToken, "u_guest", "Bob", accept = true).getOrThrow()

        // Reuse of consumed invitation MUST fail!
        assertTrue(mgr.respondToInvitation(memberInv.oneTimeInviteToken, "u_evil", "Evil", accept = true).isFailure)

        // Expired invitation MUST fail!
        val expiringInv = mgr.inviteMember(ws.id, "u_owner", "late@user", WorkspaceRole.MEMBER, ttlMs = 60_000L).getOrThrow()
        nowMs += 120_000L
        assertEquals(
            "ERR_INVITATION_EXPIRED",
            mgr.respondToInvitation(expiringInv.oneTimeInviteToken, "u_late", "Late", accept = true).exceptionOrNull()?.message,
        )

        // Guest CANNOT send messages, create channels, or invite members
        val generalCh = dao.findChannels(ws.id).first()
        assertTrue(mgr.sendMessage(ws.id, generalCh.id, "u_guest", "Bob", "Unauthorized").isFailure)
        assertTrue(mgr.createChannel(ws.id, "u_guest", "secret", ChannelType.CHANNEL).isFailure)
        assertTrue(mgr.inviteMember(ws.id, "u_guest", "x@y", WorkspaceRole.MEMBER).isFailure)

        // Member CAN send messages & create channels, CANNOT pin or remove members or delete workspace
        val msg = mgr.sendMessage(ws.id, generalCh.id, "u_member", "Alice", "Hello team!", idempotencyKey = "k-1").getOrThrow()
        assertEquals(MessageSyncState.QUEUED_OFFLINE, msg.syncState)
        // Idempotent duplicate returns exact same message ID!
        val dup = mgr.sendMessage(ws.id, generalCh.id, "u_member", "Alice", "Hello team!", idempotencyKey = "k-1").getOrThrow()
        assertEquals(msg.id, dup.id)
        assertTrue(mgr.togglePinMessage(ws.id, msg.id, "u_member").isFailure)
        assertTrue(mgr.removeMember(ws.id, "u_member", "u_guest").isFailure)
        assertTrue(mgr.deleteWorkspace(ws.id, "u_member").isFailure)

        // Promote Member -> Admin; Admin CAN pin & remove Guest, CANNOT demote/remove Owner or delete workspace!
        mgr.assignMemberRole(ws.id, "u_owner", "u_member", WorkspaceRole.ADMIN).getOrThrow()
        assertTrue(mgr.togglePinMessage(ws.id, msg.id, "u_member").getOrThrow().isPinned)
        assertTrue(mgr.assignMemberRole(ws.id, "u_member", "u_owner", WorkspaceRole.MEMBER).isFailure)
        assertTrue(mgr.removeMember(ws.id, "u_member", "u_owner").isFailure)
        assertTrue(mgr.deleteWorkspace(ws.id, "u_member").isFailure)
        assertTrue(mgr.removeMember(ws.id, "u_member", "u_guest").isSuccess)
        assertNull(dao.findMember(ws.id, "u_guest"))
    }

    @Test
    fun privateAiConversationsNeverLeakToWorkspaceAndScopedSharedAiEnforcesAllowedProviders() = runTest {
        val dao = InMemoryCollaborationDao()
        val mgr = CollaborationWorkspaceManager(dao = dao)
        val ws = mgr.createWorkspace("AI Lab", WorkspaceType.SHARED_AI, "Shared prompts", "u_owner", "Owner").getOrThrow()
        val inv = mgr.inviteMember(ws.id, "u_owner", "colleague", WorkspaceRole.MEMBER).getOrThrow()
        mgr.respondToInvitation(inv.oneTimeInviteToken, "u_colleague", "Colleague", accept = true).getOrThrow()

        // Create PRIVATE conversation for owner -> MUST NEVER appear in workspace listing or be readable by colleague!
        val privateConv = mgr.createPrivateAiConversation("u_owner", "My Secret Draft", listOf("openai")).getOrThrow()
        assertNull(privateConv.workspaceId)
        assertEquals(AiConversationPermissionScope.PRIVATE_OWNER_ONLY, privateConv.permissionScope)
        assertTrue(mgr.observeWorkspaceSharedAiConversations(ws.id).first().isEmpty())
        assertTrue(mgr.getAiConversationAuthorized(privateConv.id, "u_colleague").isFailure)
        assertTrue(mgr.getAiConversationAuthorized(privateConv.id, "u_owner").isSuccess)

        // Create SHARED AI conversation with explicit workspace scope & allowed providers
        val shared = mgr.createSharedAiConversation(
            workspaceId = ws.id,
            actorUserId = "u_owner",
            title = "Q4 Proposal Review",
            allowedProviderKeys = listOf("openai", "gemini"),
            scope = AiConversationPermissionScope.WORKSPACE_MEMBERS,
        ).getOrThrow()

        assertEquals(1, mgr.observeWorkspaceSharedAiConversations(ws.id).first().size)
        assertTrue(mgr.getAiConversationAuthorized(shared.id, "u_colleague").isSuccess)
        assertTrue(mgr.getAiConversationAuthorized(shared.id, "u_outsider").isFailure)

        // Permitted provider succeeds; unpermitted provider (`deepseek`) is rejected!
        assertTrue(mgr.appendSharedAiEntry(shared.id, "u_colleague", "Colleague", "ai_response", "Draft", providerKey = "openai").isSuccess)
        assertEquals(
            "ERR_PROVIDER_NOT_PERMITTED_IN_SESSION",
            mgr.appendSharedAiEntry(shared.id, "u_colleague", "Colleague", "ai_response", "Draft", providerKey = "deepseek").exceptionOrNull()?.message,
        )

        val withTask = mgr.addFollowUpTask(shared.id, "u_colleague", "Review compliance appendix", "u_owner").getOrThrow()
        assertEquals(1, withTask.followUpTasks.size)
    }

    @Test
    fun offlineOutboxReconnectSyncAndCursorPaginationPreserveOrderingAndIdempotency() = runTest {
        val dao = InMemoryCollaborationDao()
        var now = 10_000L
        var backendOnline = false
        val syncedKeys = mutableListOf<String>()

        val switchableBackend = object : CollaborationBackendPort {
            override val status: CollaborationBackendStatus
                get() = if (backendOnline) CollaborationBackendStatus.CONNECTED else CollaborationBackendStatus.OFFLINE

            override suspend fun pushQueuedMessage(message: ChatMessage): Result<Long> {
                return if (backendOnline) {
                    syncedKeys += message.idempotencyKey
                    Result.success(now + 500L)
                } else {
                    Result.failure(IllegalStateException("ERR_OFFLINE"))
                }
            }
        }

        val mgr = CollaborationWorkspaceManager(dao = dao, backendPort = switchableBackend, clockMs = { now })
        val ws = mgr.createWorkspace("Sync Lab", WorkspaceType.TEAM, "Offline tests", "u_owner", "Owner").getOrThrow()
        val ch = dao.findChannels(ws.id).first()

        // Send 5 messages while offline
        for (i in 1..5) {
            now += 1_000L
            val sent = mgr.sendMessage(ws.id, ch.id, "u_owner", "Owner", "Msg #$i", idempotencyKey = "idem-$i").getOrThrow()
            assertEquals(MessageSyncState.QUEUED_OFFLINE, sent.syncState)
        }
        assertEquals(5, dao.findQueuedOfflineMessages().size)

        // Reconnect and flush outbox -> all 5 messages receive server-authoritative timestamps
        backendOnline = true
        val synced = mgr.flushOfflineOutbox()
        assertEquals(5, synced)
        assertEquals(0, dao.findQueuedOfflineMessages().size)
        assertEquals(listOf("idem-1", "idem-2", "idem-3", "idem-4", "idem-5"), syncedKeys)

        // Cursor pagination returns newest 2 chronologically, then previous 2
        val latestPage = mgr.loadMessagesPage(ws.id, ch.id, "u_owner", beforeTimestampMs = Long.MAX_VALUE, pageSize = 2).getOrThrow()
        assertEquals(listOf("Msg #4", "Msg #5"), latestPage.map { it.bodyText })
        val olderPage = mgr.loadMessagesPage(ws.id, ch.id, "u_owner", beforeTimestampMs = latestPage.first().createdAtMs, pageSize = 2).getOrThrow()
        assertEquals(listOf("Msg #2", "Msg #3"), olderPage.map { it.bodyText })
    }
}
