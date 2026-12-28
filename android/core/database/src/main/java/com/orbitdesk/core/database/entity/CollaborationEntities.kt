package com.orbitdesk.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 15. `workspaces` — Personal, Team, Project, Private, and Shared AI collaboration workspaces.
 */
@Entity(
    tableName = "workspaces",
    indices = [
        Index(value = ["owner_user_id"]),
        Index(value = ["workspace_type"]),
    ],
)
data class WorkspaceEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "workspace_type") val workspaceType: String,
    @ColumnInfo(name = "description") val description: String,
    @ColumnInfo(name = "owner_user_id") val ownerUserId: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 16. `workspace_members` — Workspace membership with authoritative role (`owner`/`admin`/`moderator`/`member`/`guest`).
 */
@Entity(
    tableName = "workspace_members",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspace_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["workspace_id"]),
        Index(value = ["user_id"]),
        Index(value = ["workspace_id", "user_id"], unique = true),
    ],
)
data class WorkspaceMemberEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workspace_id") val workspaceId: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "role") val role: String,
    @ColumnInfo(name = "joined_at_ms") val joinedAtMs: Long,
)

/**
 * 17. `workspace_invitations` — Expiring invitations storing SHA-256 token digests ONLY (never raw tokens).
 */
@Entity(
    tableName = "workspace_invitations",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspace_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["workspace_id"]),
        Index(value = ["invite_digest_sha256"], unique = true),
    ],
)
data class WorkspaceInvitationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workspace_id") val workspaceId: String,
    @ColumnInfo(name = "invitee_identifier") val inviteeIdentifier: String,
    @ColumnInfo(name = "role") val role: String,
    @ColumnInfo(name = "invite_digest_sha256") val inviteDigestSha256: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "expires_at_ms") val expiresAtMs: Long,
    @ColumnInfo(name = "created_by_user_id") val createdByUserId: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
)

/**
 * 18. `channels` — Workspace channels, direct messages, group threads, and shared AI channels.
 */
@Entity(
    tableName = "channels",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspace_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["workspace_id"]),
        Index(value = ["channel_type"]),
    ],
)
data class ChannelEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workspace_id") val workspaceId: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "channel_type") val channelType: String,
    @ColumnInfo(name = "is_private") val isPrivate: Boolean,
    @ColumnInfo(name = "topic") val topic: String,
    @ColumnInfo(name = "unread_count") val unreadCount: Int,
    @ColumnInfo(name = "created_by_user_id") val createdByUserId: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 19. `chat_messages` — Idempotent, conflict-safe messages supporting offline outbox queue & sync.
 */
@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChannelEntity::class,
            parentColumns = ["id"],
            childColumns = ["channel_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspace_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["channel_id", "created_at_ms"]),
        Index(value = ["workspace_id"]),
        Index(value = ["idempotency_key"], unique = true),
        Index(value = ["sync_state"]),
    ],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "channel_id") val channelId: String,
    @ColumnInfo(name = "workspace_id") val workspaceId: String,
    @ColumnInfo(name = "sender_user_id") val senderUserId: String,
    @ColumnInfo(name = "sender_name") val senderName: String,
    @ColumnInfo(name = "body_text") val bodyText: String,
    @ColumnInfo(name = "reply_to_message_id") val replyToMessageId: String?,
    @ColumnInfo(name = "reactions_json") val reactionsJson: String,
    @ColumnInfo(name = "is_pinned") val isPinned: Boolean,
    @ColumnInfo(name = "is_edited") val isEdited: Boolean,
    @ColumnInfo(name = "is_deleted") val isDeleted: Boolean,
    @ColumnInfo(name = "idempotency_key") val idempotencyKey: String,
    @ColumnInfo(name = "sync_state") val syncState: String,
    @ColumnInfo(name = "server_timestamp_ms") val serverTimestampMs: Long?,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 20. `shared_ai_conversations` — Explicit-scope AI conversations.
 * SECURITY INVARIANT: Private conversations MUST have `workspace_id = NULL` and
 * `permission_scope = 'private_owner_only'` so they NEVER appear in any workspace query.
 */
@Entity(
    tableName = "shared_ai_conversations",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspace_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["workspace_id"]),
        Index(value = ["owner_user_id"]),
        Index(value = ["permission_scope"]),
    ],
)
data class SharedAiConversationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "workspace_id") val workspaceId: String?,
    @ColumnInfo(name = "channel_id") val channelId: String?,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "owner_user_id") val ownerUserId: String,
    @ColumnInfo(name = "allowed_provider_keys_csv") val allowedProviderKeysCsv: String,
    @ColumnInfo(name = "permission_scope") val permissionScope: String,
    @ColumnInfo(name = "collaborator_user_ids_csv") val collaboratorUserIdsCsv: String,
    @ColumnInfo(name = "entries_json") val entriesJson: String,
    @ColumnInfo(name = "follow_up_tasks_json") val followUpTasksJson: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)
