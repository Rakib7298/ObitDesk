package com.orbitdesk.feature.collaboration.model

import kotlinx.serialization.Serializable

@Serializable
enum class WorkspaceType(val wireName: String) {
    PERSONAL("personal"),
    TEAM("team"),
    PROJECT("project"),
    PRIVATE("private"),
    SHARED_AI("shared_ai"),
}

@Serializable
enum class WorkspaceRole(val wireName: String, val rank: Int) {
    OWNER("owner", 5),
    ADMIN("admin", 4),
    MODERATOR("moderator", 3),
    MEMBER("member", 2),
    GUEST("guest", 1),
}

enum class WorkspaceAction {
    VIEW_WORKSPACE,
    DELETE_WORKSPACE,
    INVITE_MEMBER,
    REMOVE_MEMBER,
    ASSIGN_ROLE,
    CREATE_CHANNEL,
    SEND_MESSAGE,
    PIN_OR_MODERATE_MESSAGE,
    CREATE_SHARED_AI_SESSION,
    CONTRIBUTE_SHARED_AI_SESSION,
}

/**
 * Authoritative client-side mirror of PostgreSQL RLS policy (`001_orbitdesk_m5_collaboration_rls.sql`).
 * Note: UI button hiding is NEVER authorization — both this domain policy and PostgreSQL RLS
 * independently enforce every action.
 */
object WorkspaceRbacPolicy {
    fun canPerform(actorRole: WorkspaceRole?, action: WorkspaceAction): Boolean {
        if (actorRole == null) return false
        return when (action) {
            WorkspaceAction.VIEW_WORKSPACE -> actorRole.rank >= WorkspaceRole.GUEST.rank
            WorkspaceAction.SEND_MESSAGE,
            WorkspaceAction.CREATE_CHANNEL,
            WorkspaceAction.CREATE_SHARED_AI_SESSION,
            WorkspaceAction.CONTRIBUTE_SHARED_AI_SESSION,
            -> actorRole.rank >= WorkspaceRole.MEMBER.rank
            WorkspaceAction.PIN_OR_MODERATE_MESSAGE -> actorRole.rank >= WorkspaceRole.MODERATOR.rank
            WorkspaceAction.INVITE_MEMBER,
            WorkspaceAction.REMOVE_MEMBER,
            WorkspaceAction.ASSIGN_ROLE,
            -> actorRole.rank >= WorkspaceRole.ADMIN.rank
            WorkspaceAction.DELETE_WORKSPACE -> actorRole == WorkspaceRole.OWNER
        }
    }

    fun canChangeTargetRole(
        actorRole: WorkspaceRole?,
        targetCurrentRole: WorkspaceRole,
        targetNewRole: WorkspaceRole,
    ): Boolean {
        if (actorRole == null) return false
        if (targetCurrentRole == WorkspaceRole.OWNER || targetNewRole == WorkspaceRole.OWNER) {
            return false // Ownership cannot be silently reassigned via normal role change
        }
        return actorRole.rank > targetCurrentRole.rank && actorRole.rank >= WorkspaceRole.ADMIN.rank
    }
}

enum class CollaborationBackendStatus(val label: String) {
    LOCAL_ONLY_BACKEND_NOT_CONFIGURED("Local-First (Supabase Not Configured)"),
    CONNECTED("Realtime Connected"),
    OFFLINE("Offline (Outbox Queued)"),
    AUTH_REQUIRED("Sign-In Required"),
    ERROR("Backend Sync Error"),
}

@Serializable
enum class ChannelType(val wireName: String) {
    CHANNEL("channel"),
    DIRECT("direct"),
    GROUP("group"),
    SHARED_AI("shared_ai"),
}

@Serializable
enum class MessageSyncState(val wireName: String) {
    QUEUED_OFFLINE("queued_offline"),
    SYNCED("synced"),
    FAILED("failed"),
}

@Serializable
enum class AiConversationPermissionScope(val wireName: String) {
    PRIVATE_OWNER_ONLY("private_owner_only"),
    WORKSPACE_MEMBERS("workspace_members"),
    WORKSPACE_MODERATORS_PLUS("workspace_moderators_plus"),
    EXPLICIT_COLLABORATORS("explicit_collaborators"),
}

data class Workspace(
    val id: String,
    val name: String,
    val type: WorkspaceType,
    val description: String,
    val ownerUserId: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

data class WorkspaceMember(
    val id: String,
    val workspaceId: String,
    val userId: String,
    val displayName: String,
    val role: WorkspaceRole,
    val joinedAtMs: Long,
)

data class CreatedInvitation(
    val invitationId: String,
    val workspaceId: String,
    val inviteeIdentifier: String,
    val role: WorkspaceRole,
    /** Shown once to the inviter for sharing; ONLY its SHA-256 digest is persisted in DB! */
    val oneTimeInviteToken: String,
    val expiresAtMs: Long,
)

data class Channel(
    val id: String,
    val workspaceId: String,
    val name: String,
    val type: ChannelType,
    val isPrivate: Boolean,
    val topic: String,
    val unreadCount: Int,
    val createdByUserId: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

data class ChatMessage(
    val id: String,
    val channelId: String,
    val workspaceId: String,
    val senderUserId: String,
    val senderName: String,
    val bodyText: String,
    val replyToMessageId: String?,
    val reactions: Map<String, List<String>>,
    val isPinned: Boolean,
    val isEdited: Boolean,
    val isDeleted: Boolean,
    val idempotencyKey: String,
    val syncState: MessageSyncState,
    val serverTimestampMs: Long?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Serializable
data class SharedAiEntry(
    val id: String,
    val authorUserId: String,
    val authorName: String,
    val kind: String, // "prompt" | "ai_response" | "comment"
    val providerKey: String? = null,
    val content: String,
    val createdAtMs: Long,
)

@Serializable
data class FollowUpTaskItem(
    val id: String,
    val title: String,
    val assigneeUserId: String?,
    val completed: Boolean = false,
    val createdAtMs: Long,
)

data class SharedAiConversation(
    val id: String,
    val workspaceId: String?,
    val channelId: String?,
    val title: String,
    val ownerUserId: String,
    val allowedProviderKeys: List<String>,
    val permissionScope: AiConversationPermissionScope,
    val collaboratorUserIds: List<String>,
    val entries: List<SharedAiEntry>,
    val followUpTasks: List<FollowUpTaskItem>,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

data class ReadReceiptPrivacySettings(
    val sendReadReceipts: Boolean = false,
    val broadcastTypingIndicators: Boolean = true,
    val showOnlinePresence: Boolean = true,
)

/**
 * Remote collaboration backend port (Supabase Auth + Postgres RLS + Realtime).
 * Fails closed cleanly when no cloud project URL/anon key is configured.
 */
interface CollaborationBackendPort {
    val status: CollaborationBackendStatus
    suspend fun pushQueuedMessage(message: ChatMessage): Result<Long>
}

class UnconfiguredCollaborationBackendPort : CollaborationBackendPort {
    override val status: CollaborationBackendStatus = CollaborationBackendStatus.LOCAL_ONLY_BACKEND_NOT_CONFIGURED

    override suspend fun pushQueuedMessage(message: ChatMessage): Result<Long> =
        Result.failure(IllegalStateException("ERR_BACKEND_NOT_CONFIGURED"))
}
