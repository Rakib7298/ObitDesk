package com.orbitdesk.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CollaborationDao {
    // Workspaces
    @Query("SELECT * FROM workspaces ORDER BY updated_at_ms DESC")
    fun observeWorkspaces(): Flow<List<WorkspaceEntity>>

    @Query("SELECT * FROM workspaces WHERE id = :workspaceId LIMIT 1")
    suspend fun findWorkspaceById(workspaceId: String): WorkspaceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkspace(workspace: WorkspaceEntity)

    @Query("DELETE FROM workspaces WHERE id = :workspaceId")
    suspend fun deleteWorkspaceById(workspaceId: String)

    // Members
    @Query("SELECT * FROM workspace_members WHERE workspace_id = :workspaceId ORDER BY joined_at_ms ASC")
    fun observeMembers(workspaceId: String): Flow<List<WorkspaceMemberEntity>>

    @Query("SELECT * FROM workspace_members WHERE workspace_id = :workspaceId ORDER BY joined_at_ms ASC")
    suspend fun findMembers(workspaceId: String): List<WorkspaceMemberEntity>

    @Query("SELECT * FROM workspace_members WHERE workspace_id = :workspaceId AND user_id = :userId LIMIT 1")
    suspend fun findMember(workspaceId: String, userId: String): WorkspaceMemberEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMember(member: WorkspaceMemberEntity)

    @Query("DELETE FROM workspace_members WHERE workspace_id = :workspaceId AND user_id = :userId")
    suspend fun deleteMember(workspaceId: String, userId: String)

    // Invitations
    @Query("SELECT * FROM workspace_invitations WHERE workspace_id = :workspaceId ORDER BY created_at_ms DESC")
    suspend fun findInvitations(workspaceId: String): List<WorkspaceInvitationEntity>

    @Query("SELECT * FROM workspace_invitations WHERE invite_digest_sha256 = :digest LIMIT 1")
    suspend fun findInvitationByDigest(digest: String): WorkspaceInvitationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertInvitation(invitation: WorkspaceInvitationEntity)

    // Channels
    @Query("SELECT * FROM channels WHERE workspace_id = :workspaceId ORDER BY updated_at_ms DESC")
    fun observeChannels(workspaceId: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE workspace_id = :workspaceId ORDER BY updated_at_ms DESC")
    suspend fun findChannels(workspaceId: String): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE id = :channelId LIMIT 1")
    suspend fun findChannelById(channelId: String): ChannelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChannel(channel: ChannelEntity)

    // Chat Messages
    @Query("SELECT * FROM chat_messages WHERE channel_id = :channelId ORDER BY created_at_ms ASC")
    fun observeMessages(channelId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE channel_id = :channelId ORDER BY created_at_ms ASC")
    suspend fun findMessages(channelId: String): List<ChatMessageEntity>

    @Query(
        "SELECT * FROM chat_messages WHERE channel_id = :channelId AND created_at_ms < :beforeTimestampMs ORDER BY created_at_ms DESC LIMIT :limit",
    )
    suspend fun findMessagesPage(channelId: String, beforeTimestampMs: Long, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :messageId LIMIT 1")
    suspend fun findMessageById(messageId: String): ChatMessageEntity?

    @Query("SELECT * FROM chat_messages WHERE idempotency_key = :idempotencyKey LIMIT 1")
    suspend fun findMessageByIdempotencyKey(idempotencyKey: String): ChatMessageEntity?

    @Query("SELECT * FROM chat_messages WHERE sync_state = 'queued_offline' ORDER BY created_at_ms ASC")
    suspend fun findQueuedOfflineMessages(): List<ChatMessageEntity>

    @Query(
        "SELECT * FROM chat_messages WHERE workspace_id = :workspaceId AND is_deleted = 0 AND body_text LIKE '%' || :query || '%' ORDER BY created_at_ms DESC LIMIT 50",
    )
    suspend fun searchMessages(workspaceId: String, query: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: ChatMessageEntity)

    // Shared vs Private AI Conversations (STRICT ISOLATION QUERIES)
    @Query(
        "SELECT * FROM shared_ai_conversations WHERE workspace_id = :workspaceId AND permission_scope != 'private_owner_only' ORDER BY updated_at_ms DESC",
    )
    fun observeWorkspaceSharedAiConversations(workspaceId: String): Flow<List<SharedAiConversationEntity>>

    @Query(
        "SELECT * FROM shared_ai_conversations WHERE workspace_id = :workspaceId AND permission_scope != 'private_owner_only' ORDER BY updated_at_ms DESC",
    )
    suspend fun findWorkspaceSharedAiConversations(workspaceId: String): List<SharedAiConversationEntity>

    @Query(
        "SELECT * FROM shared_ai_conversations WHERE owner_user_id = :ownerUserId AND workspace_id IS NULL AND permission_scope = 'private_owner_only' ORDER BY updated_at_ms DESC",
    )
    suspend fun findPrivateAiConversations(ownerUserId: String): List<SharedAiConversationEntity>

    @Query("SELECT * FROM shared_ai_conversations WHERE id = :conversationId LIMIT 1")
    suspend fun findSharedAiConversationById(conversationId: String): SharedAiConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSharedAiConversation(conversation: SharedAiConversationEntity)
}
