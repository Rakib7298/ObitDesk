package com.orbitdesk.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.orbitdesk.core.database.dao.AccountDao
import com.orbitdesk.core.database.dao.AppSettingDao
import com.orbitdesk.core.database.dao.AttachmentDao
import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.FileSharingDao
import com.orbitdesk.core.database.dao.MeetingDao
import com.orbitdesk.core.database.dao.NoteDao
import com.orbitdesk.core.database.dao.PromptTemplateDao
import com.orbitdesk.core.database.dao.ProviderDao
import com.orbitdesk.core.database.dao.ProxyDao
import com.orbitdesk.core.database.dao.SecretMetadataDao
import com.orbitdesk.core.database.dao.SessionProfileDao
import com.orbitdesk.core.database.dao.TaskDao
import com.orbitdesk.core.database.dao.VpnProfileDao
import com.orbitdesk.core.database.entity.AccountEntity
import com.orbitdesk.core.database.entity.AccountProxyAssignmentEntity
import com.orbitdesk.core.database.entity.AppSettingEntity
import com.orbitdesk.core.database.entity.AttachmentEntity
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatAttachmentEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.FilePermissionEntity
import com.orbitdesk.core.database.entity.FileVersionEntity
import com.orbitdesk.core.database.entity.MeetingEntity
import com.orbitdesk.core.database.entity.MeetingEventEntity
import com.orbitdesk.core.database.entity.MeetingInvitationEntity
import com.orbitdesk.core.database.entity.MeetingParticipantEntity
import com.orbitdesk.core.database.entity.MeetingSummaryEntity
import com.orbitdesk.core.database.entity.MeetingTranscriptEntity
import com.orbitdesk.core.database.entity.NoteEntity
import com.orbitdesk.core.database.entity.PromptTemplateEntity
import com.orbitdesk.core.database.entity.ProviderEntity
import com.orbitdesk.core.database.entity.ProxyProfileEntity
import com.orbitdesk.core.database.entity.SecretMetadataEntity
import com.orbitdesk.core.database.entity.SessionProfileEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.SharedFileEntity
import com.orbitdesk.core.database.entity.TaskEntity
import com.orbitdesk.core.database.entity.TaskTargetEntity
import com.orbitdesk.core.database.entity.VpnProfileEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity

@Database(
    entities = [
        ProviderEntity::class,
        AccountEntity::class,
        SessionProfileEntity::class,
        SecretMetadataEntity::class,
        PromptTemplateEntity::class,
        NoteEntity::class,
        TaskEntity::class,
        TaskTargetEntity::class,
        ProxyProfileEntity::class,
        AccountProxyAssignmentEntity::class,
        VpnProfileEntity::class,
        AppSettingEntity::class,
        AttachmentEntity::class,
        AuditEventEntity::class,
        WorkspaceEntity::class,
        WorkspaceMemberEntity::class,
        WorkspaceInvitationEntity::class,
        ChannelEntity::class,
        ChatMessageEntity::class,
        SharedAiConversationEntity::class,
        SharedFileEntity::class,
        FileVersionEntity::class,
        FilePermissionEntity::class,
        ChatAttachmentEntity::class,
        MeetingEntity::class,
        MeetingParticipantEntity::class,
        MeetingInvitationEntity::class,
        MeetingEventEntity::class,
        MeetingTranscriptEntity::class,
        MeetingSummaryEntity::class,
    ],
    version = OrbitDatabase.SCHEMA_VERSION,
    exportSchema = true,
)
abstract class OrbitDatabase : RoomDatabase() {
    abstract fun providerDao(): ProviderDao
    abstract fun accountDao(): AccountDao
    abstract fun sessionProfileDao(): SessionProfileDao
    abstract fun secretMetadataDao(): SecretMetadataDao
    abstract fun promptTemplateDao(): PromptTemplateDao
    abstract fun noteDao(): NoteDao
    abstract fun taskDao(): TaskDao
    abstract fun proxyDao(): ProxyDao
    abstract fun vpnProfileDao(): VpnProfileDao
    abstract fun appSettingDao(): AppSettingDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun auditEventDao(): AuditEventDao
    abstract fun collaborationDao(): CollaborationDao
    abstract fun fileSharingDao(): FileSharingDao
    abstract fun meetingDao(): MeetingDao

    companion object {
        const val DATABASE_NAME: String = "orbitdesk_v1.db"
        const val SCHEMA_VERSION: Int = 6

        /**
         * Authoritative list of the 30 approved OrbitDesk Room tables
         * (14 M3/M4 base + 6 M5.4 collaboration + 4 M5.5 files + 6 M5.6/M5.7 meetings).
         */
        val APPROVED_TABLE_NAMES: Set<String> = setOf(
            "providers",
            "accounts",
            "session_profiles",
            "secret_metadata",
            "prompt_templates",
            "notes",
            "tasks",
            "task_targets",
            "proxy_profiles",
            "account_proxy_assignments",
            "vpn_profiles",
            "app_settings",
            "attachments",
            "audit_events",
            "workspaces",
            "workspace_members",
            "workspace_invitations",
            "channels",
            "chat_messages",
            "shared_ai_conversations",
            "shared_files",
            "file_versions",
            "file_permissions",
            "chat_attachments",
            "meetings",
            "meeting_participants",
            "meeting_invitations",
            "meeting_events",
            "meeting_transcripts",
            "meeting_summaries",
        )

        /**
         * Non-destructive migration v1 -> v2 adding persistent M4 WebView session lifecycle columns
         * (`profile_state`, `webview_provider_version`, `last_error_code`) to `session_profiles`.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE session_profiles ADD COLUMN profile_state TEXT NOT NULL DEFAULT 'INITIALIZING'",
                )
                db.execSQL(
                    "ALTER TABLE session_profiles ADD COLUMN webview_provider_version TEXT",
                )
                db.execSQL(
                    "ALTER TABLE session_profiles ADD COLUMN last_error_code TEXT",
                )
            }
        }

        /**
         * Non-destructive migration v2 -> v3 adding M5 multi-account metadata, lifecycle, priority,
         * and opaque Keystore vault credential references (zero plaintext secrets in Room).
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN description TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN color_hex TEXT NOT NULL DEFAULT '#3B82F6'")
                db.execSQL("ALTER TABLE accounts ADD COLUMN labels_csv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN is_enabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE accounts ADD COLUMN is_paused INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE accounts ADD COLUMN is_preferred INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE accounts ADD COLUMN priority INTEGER NOT NULL DEFAULT 100")
                db.execSQL("ALTER TABLE accounts ADD COLUMN auth_expires_at_ms INTEGER")
                db.execSQL("ALTER TABLE accounts ADD COLUMN credential_secret_id TEXT")
                db.execSQL("ALTER TABLE accounts ADD COLUMN custom_endpoint_url TEXT")
                db.execSQL("ALTER TABLE accounts ADD COLUMN last_error_code TEXT")
                db.execSQL("ALTER TABLE accounts ADD COLUMN quota_summary_json TEXT")
            }
        }

        /**
         * Non-destructive migration v3 -> v4 adding M5.4 local-first Collaboration Workspace,
         * RBAC membership, hashed invitations, channels, idempotent messages, and scoped Shared AI tables.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspaces` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `workspace_type` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `owner_user_id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workspaces_owner_user_id` ON `workspaces` (`owner_user_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workspaces_workspace_type` ON `workspaces` (`workspace_type`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspace_members` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `user_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `joined_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_members_workspace_id` ON `workspace_members` (`workspace_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_members_user_id` ON `workspace_members` (`user_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_workspace_members_workspace_id_user_id` ON `workspace_members` (`workspace_id`, `user_id`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspace_invitations` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `invitee_identifier` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `invite_digest_sha256` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `expires_at_ms` INTEGER NOT NULL,
                        `created_by_user_id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_invitations_workspace_id` ON `workspace_invitations` (`workspace_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_workspace_invitations_invite_digest_sha256` ON `workspace_invitations` (`invite_digest_sha256`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `channels` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `channel_type` TEXT NOT NULL,
                        `is_private` INTEGER NOT NULL,
                        `topic` TEXT NOT NULL,
                        `unread_count` INTEGER NOT NULL,
                        `created_by_user_id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_workspace_id` ON `channels` (`workspace_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_channels_channel_type` ON `channels` (`channel_type`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_messages` (
                        `id` TEXT NOT NULL,
                        `channel_id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `sender_user_id` TEXT NOT NULL,
                        `sender_name` TEXT NOT NULL,
                        `body_text` TEXT NOT NULL,
                        `reply_to_message_id` TEXT,
                        `reactions_json` TEXT NOT NULL,
                        `is_pinned` INTEGER NOT NULL,
                        `is_edited` INTEGER NOT NULL,
                        `is_deleted` INTEGER NOT NULL,
                        `idempotency_key` TEXT NOT NULL,
                        `sync_state` TEXT NOT NULL,
                        `server_timestamp_ms` INTEGER,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`channel_id`) REFERENCES `channels`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_channel_id_created_at_ms` ON `chat_messages` (`channel_id`, `created_at_ms`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_workspace_id` ON `chat_messages` (`workspace_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chat_messages_idempotency_key` ON `chat_messages` (`idempotency_key`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_sync_state` ON `chat_messages` (`sync_state`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shared_ai_conversations` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT,
                        `channel_id` TEXT,
                        `title` TEXT NOT NULL,
                        `owner_user_id` TEXT NOT NULL,
                        `allowed_provider_keys_csv` TEXT NOT NULL,
                        `permission_scope` TEXT NOT NULL,
                        `collaborator_user_ids_csv` TEXT NOT NULL,
                        `entries_json` TEXT NOT NULL,
                        `follow_up_tasks_json` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_ai_conversations_workspace_id` ON `shared_ai_conversations` (`workspace_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_ai_conversations_owner_user_id` ON `shared_ai_conversations` (`owner_user_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_ai_conversations_permission_scope` ON `shared_ai_conversations` (`permission_scope`)")
            }
        }

        /**
         * Non-destructive migration v4 -> v5 adding M5.5 private-by-default file sharing,
         * version history, hashed expiring share permissions, and chat message attachments.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shared_files` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `folder_path` TEXT NOT NULL,
                        `sanitized_name` TEXT NOT NULL,
                        `file_category` TEXT NOT NULL,
                        `mime_type` TEXT NOT NULL,
                        `byte_size` INTEGER NOT NULL,
                        `sha256_hex` TEXT NOT NULL,
                        `storage_path` TEXT NOT NULL,
                        `upload_state` TEXT NOT NULL,
                        `uploaded_bytes` INTEGER NOT NULL,
                        `owner_user_id` TEXT NOT NULL,
                        `is_private` INTEGER NOT NULL,
                        `malware_scan_status` TEXT NOT NULL,
                        `retention_expires_at_ms` INTEGER,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_files_workspace_id` ON `shared_files` (`workspace_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_files_owner_user_id` ON `shared_files` (`owner_user_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_files_folder_path` ON `shared_files` (`folder_path`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_shared_files_upload_state` ON `shared_files` (`upload_state`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_versions` (
                        `id` TEXT NOT NULL,
                        `file_id` TEXT NOT NULL,
                        `version_number` INTEGER NOT NULL,
                        `byte_size` INTEGER NOT NULL,
                        `sha256_hex` TEXT NOT NULL,
                        `storage_path` TEXT NOT NULL,
                        `uploaded_by_user_id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`file_id`) REFERENCES `shared_files`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_versions_file_id` ON `file_versions` (`file_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_file_versions_file_id_version_number` ON `file_versions` (`file_id`, `version_number`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_permissions` (
                        `id` TEXT NOT NULL,
                        `file_id` TEXT NOT NULL,
                        `grantee_user_id` TEXT,
                        `grantee_role` TEXT,
                        `can_view` INTEGER NOT NULL,
                        `can_download` INTEGER NOT NULL,
                        `can_share` INTEGER NOT NULL,
                        `can_delete` INTEGER NOT NULL,
                        `share_link_digest_sha256` TEXT,
                        `share_link_expires_at_ms` INTEGER,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`file_id`) REFERENCES `shared_files`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_permissions_file_id` ON `file_permissions` (`file_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_permissions_grantee_user_id` ON `file_permissions` (`grantee_user_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_file_permissions_share_link_digest_sha256` ON `file_permissions` (`share_link_digest_sha256`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_attachments` (
                        `id` TEXT NOT NULL,
                        `message_id` TEXT NOT NULL,
                        `file_id` TEXT,
                        `attachment_kind` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `mime_type` TEXT NOT NULL,
                        `byte_size` INTEGER NOT NULL,
                        `duration_ms` INTEGER,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`message_id`) REFERENCES `chat_messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`file_id`) REFERENCES `shared_files`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_attachments_message_id` ON `chat_attachments` (`message_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_attachments_file_id` ON `chat_attachments` (`file_id`)")
            }
        }

        /**
         * Non-destructive migration v5 -> v6 adding M5.6/M5.7 Voice & Video Meetings,
         * participants, hashed external invite links, events, and consent-gated transcripts/summaries.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meetings` (
                        `id` TEXT NOT NULL,
                        `workspace_id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `host_user_id` TEXT NOT NULL,
                        `room_name` TEXT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `state` TEXT NOT NULL,
                        `scheduled_start_ms` INTEGER,
                        `started_at_ms` INTEGER,
                        `ended_at_ms` INTEGER,
                        `is_locked` INTEGER NOT NULL,
                        `waiting_room_enabled` INTEGER NOT NULL,
                        `recording_enabled` INTEGER NOT NULL,
                        `transcription_enabled` INTEGER NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`workspace_id`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meetings_workspace_id` ON `meetings` (`workspace_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meetings_host_user_id` ON `meetings` (`host_user_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meetings_room_name` ON `meetings` (`room_name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meetings_state` ON `meetings` (`state`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meeting_participants` (
                        `id` TEXT NOT NULL,
                        `meeting_id` TEXT NOT NULL,
                        `user_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `is_muted` INTEGER NOT NULL,
                        `is_camera_on` INTEGER NOT NULL,
                        `is_screen_sharing` INTEGER NOT NULL,
                        `hand_raised` INTEGER NOT NULL,
                        `network_quality` TEXT NOT NULL,
                        `recording_consent_granted` INTEGER NOT NULL,
                        `joined_at_ms` INTEGER NOT NULL,
                        `left_at_ms` INTEGER,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`meeting_id`) REFERENCES `meetings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meeting_participants_meeting_id` ON `meeting_participants` (`meeting_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meeting_participants_meeting_id_user_id` ON `meeting_participants` (`meeting_id`, `user_id`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meeting_invitations` (
                        `id` TEXT NOT NULL,
                        `meeting_id` TEXT NOT NULL,
                        `invitee_label` TEXT NOT NULL,
                        `invite_digest_sha256` TEXT NOT NULL,
                        `allow_external_guest` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `expires_at_ms` INTEGER NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`meeting_id`) REFERENCES `meetings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meeting_invitations_meeting_id` ON `meeting_invitations` (`meeting_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_meeting_invitations_invite_digest_sha256` ON `meeting_invitations` (`invite_digest_sha256`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meeting_events` (
                        `id` TEXT NOT NULL,
                        `meeting_id` TEXT NOT NULL,
                        `event_type` TEXT NOT NULL,
                        `actor_user_id` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`meeting_id`) REFERENCES `meetings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meeting_events_meeting_id_created_at_ms` ON `meeting_events` (`meeting_id`, `created_at_ms`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meeting_transcripts` (
                        `id` TEXT NOT NULL,
                        `meeting_id` TEXT NOT NULL,
                        `speaker_name` TEXT NOT NULL,
                        `language_code` TEXT NOT NULL,
                        `text_segment` TEXT NOT NULL,
                        `stt_provider_key` TEXT NOT NULL,
                        `consent_verified` INTEGER NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`meeting_id`) REFERENCES `meetings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meeting_transcripts_meeting_id_created_at_ms` ON `meeting_transcripts` (`meeting_id`, `created_at_ms`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `meeting_summaries` (
                        `id` TEXT NOT NULL,
                        `meeting_id` TEXT NOT NULL,
                        `assistant_mode` TEXT NOT NULL,
                        `summary_markdown` TEXT NOT NULL,
                        `action_items_json` TEXT NOT NULL,
                        `decisions_json` TEXT NOT NULL,
                        `provider_key` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`meeting_id`) REFERENCES `meetings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_meeting_summaries_meeting_id` ON `meeting_summaries` (`meeting_id`)")
            }
        }

        /**
         * Explicit forward-only non-destructive migrations.
         * Destructive migrations are strictly prohibited by the OrbitDesk data contract.
         */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
        )

        fun create(context: Context): OrbitDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                OrbitDatabase::class.java,
                DATABASE_NAME,
            )
                .addMigrations(*ALL_MIGRATIONS)
                .addCallback(
                    object : Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            db.execSQL("PRAGMA foreign_keys = ON;")
                        }
                    },
                )
                .build()
    }
}
