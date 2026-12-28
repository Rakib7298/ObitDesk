package com.orbitdesk.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 1. `providers` — Verified capability registry entries and custom OpenAI-compatible providers.
 */
@Entity(
    tableName = "providers",
    indices = [
        Index(value = ["provider_key"], unique = true),
        Index(value = ["availability_status"]),
    ],
)
data class ProviderEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "provider_key") val providerKey: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "short_name") val shortName: String,
    @ColumnInfo(name = "integration_mode") val integrationMode: String,
    @ColumnInfo(name = "availability_status") val availabilityStatus: String,
    @ColumnInfo(name = "entry_url") val entryUrl: String?,
    @ColumnInfo(name = "supports_streaming") val supportsStreaming: Boolean,
    @ColumnInfo(name = "supports_attachments") val supportsAttachments: Boolean,
    @ColumnInfo(name = "supports_cancellation") val supportsCancellation: Boolean,
    @ColumnInfo(name = "supports_model_selection") val supportsModelSelection: Boolean,
    @ColumnInfo(name = "supports_proxy") val supportsProxy: Boolean,
    @ColumnInfo(name = "is_custom") val isCustom: Boolean,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "last_compatibility_check_ms") val lastCompatibilityCheckMs: Long?,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 2. `accounts` — Multi-account entries linked to a provider (never stores raw credentials).
 */
@Entity(
    tableName = "accounts",
    foreignKeys = [
        ForeignKey(
            entity = ProviderEntity::class,
            parentColumns = ["id"],
            childColumns = ["provider_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["provider_id"]),
        Index(value = ["category"]),
        Index(value = ["account_state"]),
        Index(value = ["sort_order"]),
    ],
)
data class AccountEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "alias") val alias: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "avatar_token") val avatarToken: String,
    @ColumnInfo(name = "account_state") val accountState: String,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "selected_model") val selectedModel: String?,
    @ColumnInfo(name = "last_validated_at_ms") val lastValidatedAtMs: Long?,
    @ColumnInfo(name = "last_opened_at_ms") val lastOpenedAtMs: Long?,
    @ColumnInfo(name = "description", defaultValue = "''") val description: String = "",
    @ColumnInfo(name = "color_hex", defaultValue = "'#3B82F6'") val colorHex: String = "#3B82F6",
    @ColumnInfo(name = "labels_csv", defaultValue = "''") val labelsCsv: String = "",
    @ColumnInfo(name = "is_enabled", defaultValue = "1") val isEnabled: Boolean = true,
    @ColumnInfo(name = "is_paused", defaultValue = "0") val isPaused: Boolean = false,
    @ColumnInfo(name = "is_preferred", defaultValue = "0") val isPreferred: Boolean = false,
    @ColumnInfo(name = "priority", defaultValue = "100") val priority: Int = 100,
    @ColumnInfo(name = "auth_expires_at_ms") val authExpiresAtMs: Long? = null,
    @ColumnInfo(name = "credential_secret_id") val credentialSecretId: String? = null,
    @ColumnInfo(name = "custom_endpoint_url") val customEndpointUrl: String? = null,
    @ColumnInfo(name = "last_error_code") val lastErrorCode: String? = null,
    @ColumnInfo(name = "quota_summary_json") val quotaSummaryJson: String? = null,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 3. `session_profiles` — Isolated Android WebView MULTI_PROFILE or API session binding metadata.
 */
@Entity(
    tableName = "session_profiles",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["account_id"], unique = true),
        Index(value = ["profile_handle"], unique = true),
    ],
)
data class SessionProfileEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "profile_handle") val profileHandle: String,
    @ColumnInfo(name = "isolation_mode") val isolationMode: String,
    @ColumnInfo(name = "isolation_verified") val isolationVerified: Boolean,
    @ColumnInfo(name = "origin_url") val originUrl: String?,
    @ColumnInfo(name = "last_verified_at_ms") val lastVerifiedAtMs: Long?,
    @ColumnInfo(name = "profile_state", defaultValue = "'INITIALIZING'") val profileState: String = "INITIALIZING",
    @ColumnInfo(name = "webview_provider_version") val webviewProviderVersion: String? = null,
    @ColumnInfo(name = "last_error_code") val lastErrorCode: String? = null,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 4. `secret_metadata` — Opaque references to Android Keystore-encrypted vault blobs ONLY.
 * Raw API keys, cookies, tokens, proxy passwords, or VPN credentials are NEVER stored in Room.
 */
@Entity(
    tableName = "secret_metadata",
    indices = [
        Index(value = ["vault_key_id"], unique = true),
        Index(value = ["owner_type", "owner_id"]),
    ],
)
data class SecretMetadataEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "owner_type") val ownerType: String,
    @ColumnInfo(name = "owner_id") val ownerId: String,
    @ColumnInfo(name = "secret_kind") val secretKind: String,
    @ColumnInfo(name = "vault_key_id") val vaultKeyId: String,
    @ColumnInfo(name = "keystore_alias") val keystoreAlias: String,
    @ColumnInfo(name = "key_version") val keyVersion: Int,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 5. `prompt_templates` — Reusable offline prompt templates with categories and variables.
 */
@Entity(
    tableName = "prompt_templates",
    indices = [
        Index(value = ["category"]),
        Index(value = ["shortcut"]),
        Index(value = ["is_favorite"]),
    ],
)
data class PromptTemplateEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "shortcut") val shortcut: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "body_markdown") val bodyMarkdown: String,
    @ColumnInfo(name = "variables_json") val variablesJson: String,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 6. `notes` — Offline Markdown notebook with tags, pinning, and AI response attribution.
 */
@Entity(
    tableName = "notes",
    indices = [
        Index(value = ["is_pinned"]),
        Index(value = ["updated_at_ms"]),
    ],
)
data class NoteEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "body_markdown") val bodyMarkdown: String,
    @ColumnInfo(name = "tags_csv") val tagsCsv: String,
    @ColumnInfo(name = "is_pinned") val isPinned: Boolean,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "source_task_id") val sourceTaskId: String?,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 7. `tasks` — Authoritative persisted AI workflow tasks (chat turn, broadcast, compare).
 */
@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["task_type"]),
        Index(value = ["status"]),
        Index(value = ["created_at_ms"]),
    ],
)
data class TaskEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_type") val taskType: String,
    @ColumnInfo(name = "prompt_text") val promptText: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "dispatch_idempotency_key") val dispatchIdempotencyKey: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 8. `task_targets` — Per-account execution state and output for Broadcast/Compare/Workspace tasks.
 */
@Entity(
    tableName = "task_targets",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["account_id"]),
        Index(value = ["task_id", "account_id"], unique = true),
    ],
)
data class TaskTargetEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "model_label") val modelLabel: String?,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "response_text") val responseText: String,
    @ColumnInfo(name = "error_message") val errorMessage: String?,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long?,
    @ColumnInfo(name = "sequence_no") val sequenceNo: Int,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 9. `proxy_profiles` — Per-account HTTP/HTTPS/SOCKS5 proxy definitions (auth referenced via vault).
 */
@Entity(
    tableName = "proxy_profiles",
    foreignKeys = [
        ForeignKey(
            entity = SecretMetadataEntity::class,
            parentColumns = ["id"],
            childColumns = ["auth_secret_metadata_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["auth_secret_metadata_id"]),
        Index(value = ["is_enabled"]),
    ],
)
data class ProxyProfileEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "scheme") val scheme: String,
    @ColumnInfo(name = "host") val host: String,
    @ColumnInfo(name = "port") val port: Int,
    @ColumnInfo(name = "auth_secret_metadata_id") val authSecretMetadataId: String?,
    @ColumnInfo(name = "is_enabled") val isEnabled: Boolean,
    @ColumnInfo(name = "last_latency_ms") val lastLatencyMs: Long?,
    @ColumnInfo(name = "last_health_status") val lastHealthStatus: String?,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 10. `account_proxy_assignments` — Explicit per-account proxy binding (1 active proxy per account).
 */
@Entity(
    tableName = "account_proxy_assignments",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ProxyProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["proxy_profile_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["account_id"], unique = true),
        Index(value = ["proxy_profile_id"]),
    ],
)
data class AccountProxyAssignmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "proxy_profile_id") val proxyProfileId: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 11. `vpn_profiles` — Full-device Android VpnService + sing-box profiles (credentials in vault).
 */
@Entity(
    tableName = "vpn_profiles",
    foreignKeys = [
        ForeignKey(
            entity = SecretMetadataEntity::class,
            parentColumns = ["id"],
            childColumns = ["config_secret_metadata_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["config_secret_metadata_id"]),
        Index(value = ["is_active"]),
    ],
)
data class VpnProfileEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "protocol_family") val protocolFamily: String,
    @ColumnInfo(name = "dns_mode") val dnsMode: String,
    @ColumnInfo(name = "enable_ipv6") val enableIpv6: Boolean,
    @ColumnInfo(name = "config_secret_metadata_id") val configSecretMetadataId: String?,
    @ColumnInfo(name = "is_active") val isActive: Boolean,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 12. `app_settings` — Non-secret application preferences (theme, reduced motion, onboarding).
 */
@Entity(
    tableName = "app_settings",
    indices = [Index(value = ["setting_key"], unique = true)],
)
data class AppSettingEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "setting_key") val settingKey: String,
    @ColumnInfo(name = "setting_value") val settingValue: String,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/**
 * 13. `attachments` — Local metadata for attachments linked to tasks or notes.
 */
@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = NoteEntity::class,
            parentColumns = ["id"],
            childColumns = ["note_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["note_id"]),
    ],
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "note_id") val noteId: String?,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "local_uri") val localUri: String,
    @ColumnInfo(name = "sha256_hex") val sha256Hex: String?,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
)

/**
 * 14. `audit_events` — Redacted security, vault, and lifecycle audit trail.
 */
@Entity(
    tableName = "audit_events",
    indices = [
        Index(value = ["event_type"]),
        Index(value = ["severity"]),
        Index(value = ["created_at_ms"]),
    ],
)
data class AuditEventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "event_type") val eventType: String,
    @ColumnInfo(name = "severity") val severity: String,
    @ColumnInfo(name = "redacted_summary") val redactedSummary: String,
    @ColumnInfo(name = "actor_scope") val actorScope: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
)
