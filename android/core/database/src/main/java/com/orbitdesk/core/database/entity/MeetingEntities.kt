package com.orbitdesk.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "meetings",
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
        Index(value = ["host_user_id"]),
        Index(value = ["room_name"], unique = true),
        Index(value = ["state"]),
    ],
)
data class MeetingEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "host_user_id")
    val hostUserId: String,
    @ColumnInfo(name = "room_name")
    val roomName: String,
    @ColumnInfo(name = "mode")
    val mode: String, // audio_only | video
    @ColumnInfo(name = "state")
    val state: String, // scheduled | lobby | active | reconnecting | ended
    @ColumnInfo(name = "scheduled_start_ms")
    val scheduledStartMs: Long?,
    @ColumnInfo(name = "started_at_ms")
    val startedAtMs: Long?,
    @ColumnInfo(name = "ended_at_ms")
    val endedAtMs: Long?,
    @ColumnInfo(name = "is_locked")
    val isLocked: Boolean,
    @ColumnInfo(name = "waiting_room_enabled")
    val waitingRoomEnabled: Boolean,
    /** Recording MUST default to false; never silently enabled. */
    @ColumnInfo(name = "recording_enabled")
    val recordingEnabled: Boolean,
    /** Transcription MUST default to false; requires explicit participant consent. */
    @ColumnInfo(name = "transcription_enabled")
    val transcriptionEnabled: Boolean,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,
)

@Entity(
    tableName = "meeting_participants",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meeting_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["meeting_id"]),
        Index(value = ["meeting_id", "user_id"], unique = true),
    ],
)
data class MeetingParticipantEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meeting_id")
    val meetingId: String,
    @ColumnInfo(name = "user_id")
    val userId: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "role")
    val role: String, // host | co_host | participant | waiting | removed
    @ColumnInfo(name = "is_muted")
    val isMuted: Boolean,
    @ColumnInfo(name = "is_camera_on")
    val isCameraOn: Boolean,
    @ColumnInfo(name = "is_screen_sharing")
    val isScreenSharing: Boolean,
    @ColumnInfo(name = "hand_raised")
    val handRaised: Boolean,
    @ColumnInfo(name = "network_quality")
    val networkQuality: String, // excellent | good | poor | reconnecting
    @ColumnInfo(name = "recording_consent_granted")
    val recordingConsentGranted: Boolean,
    @ColumnInfo(name = "joined_at_ms")
    val joinedAtMs: Long,
    @ColumnInfo(name = "left_at_ms")
    val leftAtMs: Long?,
)

@Entity(
    tableName = "meeting_invitations",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meeting_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["meeting_id"]),
        Index(value = ["invite_digest_sha256"], unique = true),
    ],
)
data class MeetingInvitationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meeting_id")
    val meetingId: String,
    @ColumnInfo(name = "invitee_label")
    val inviteeLabel: String,
    /** Only SHA-256 digest of the external invite link token is persisted; never raw token. */
    @ColumnInfo(name = "invite_digest_sha256")
    val inviteDigestSha256: String,
    @ColumnInfo(name = "allow_external_guest")
    val allowExternalGuest: Boolean,
    @ColumnInfo(name = "status")
    val status: String, // active | revoked | expired
    @ColumnInfo(name = "expires_at_ms")
    val expiresAtMs: Long,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)

@Entity(
    tableName = "meeting_events",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meeting_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["meeting_id", "created_at_ms"]),
    ],
)
data class MeetingEventEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meeting_id")
    val meetingId: String,
    @ColumnInfo(name = "event_type")
    val eventType: String,
    @ColumnInfo(name = "actor_user_id")
    val actorUserId: String,
    @ColumnInfo(name = "summary")
    val summary: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)

@Entity(
    tableName = "meeting_transcripts",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meeting_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["meeting_id", "created_at_ms"]),
    ],
)
data class MeetingTranscriptEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meeting_id")
    val meetingId: String,
    @ColumnInfo(name = "speaker_name")
    val speakerName: String,
    @ColumnInfo(name = "language_code")
    val languageCode: String,
    @ColumnInfo(name = "text_segment")
    val textSegment: String,
    @ColumnInfo(name = "stt_provider_key")
    val sttProviderKey: String,
    @ColumnInfo(name = "consent_verified")
    val consentVerified: Boolean,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)

@Entity(
    tableName = "meeting_summaries",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meeting_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["meeting_id"]),
    ],
)
data class MeetingSummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "meeting_id")
    val meetingId: String,
    @ColumnInfo(name = "assistant_mode")
    val assistantMode: String,
    @ColumnInfo(name = "summary_markdown")
    val summaryMarkdown: String,
    @ColumnInfo(name = "action_items_json")
    val actionItemsJson: String,
    @ColumnInfo(name = "decisions_json")
    val decisionsJson: String,
    @ColumnInfo(name = "provider_key")
    val providerKey: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)
