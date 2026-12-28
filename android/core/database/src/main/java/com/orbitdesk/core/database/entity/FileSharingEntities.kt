package com.orbitdesk.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "shared_files",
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
        Index(value = ["folder_path"]),
        Index(value = ["upload_state"]),
    ],
)
data class SharedFileEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "workspace_id")
    val workspaceId: String,
    @ColumnInfo(name = "folder_path")
    val folderPath: String,
    @ColumnInfo(name = "sanitized_name")
    val sanitizedName: String,
    @ColumnInfo(name = "file_category")
    val fileCategory: String,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long,
    @ColumnInfo(name = "sha256_hex")
    val sha256Hex: String,
    @ColumnInfo(name = "storage_path")
    val storagePath: String,
    @ColumnInfo(name = "upload_state")
    val uploadState: String, // pending | uploading | interrupted | uploaded | failed
    @ColumnInfo(name = "uploaded_bytes")
    val uploadedBytes: Long,
    @ColumnInfo(name = "owner_user_id")
    val ownerUserId: String,
    @ColumnInfo(name = "is_private")
    val isPrivate: Boolean,
    @ColumnInfo(name = "malware_scan_status")
    val malwareScanStatus: String, // not_scanned | clean | quarantined
    @ColumnInfo(name = "retention_expires_at_ms")
    val retentionExpiresAtMs: Long?,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,
)

@Entity(
    tableName = "file_versions",
    foreignKeys = [
        ForeignKey(
            entity = SharedFileEntity::class,
            parentColumns = ["id"],
            childColumns = ["file_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["file_id"]),
        Index(value = ["file_id", "version_number"], unique = true),
    ],
)
data class FileVersionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "file_id")
    val fileId: String,
    @ColumnInfo(name = "version_number")
    val versionNumber: Int,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long,
    @ColumnInfo(name = "sha256_hex")
    val sha256Hex: String,
    @ColumnInfo(name = "storage_path")
    val storagePath: String,
    @ColumnInfo(name = "uploaded_by_user_id")
    val uploadedByUserId: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)

@Entity(
    tableName = "file_permissions",
    foreignKeys = [
        ForeignKey(
            entity = SharedFileEntity::class,
            parentColumns = ["id"],
            childColumns = ["file_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["file_id"]),
        Index(value = ["grantee_user_id"]),
        Index(value = ["share_link_digest_sha256"], unique = true),
    ],
)
data class FilePermissionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "file_id")
    val fileId: String,
    @ColumnInfo(name = "grantee_user_id")
    val granteeUserId: String?,
    @ColumnInfo(name = "grantee_role")
    val granteeRole: String?,
    @ColumnInfo(name = "can_view")
    val canView: Boolean,
    @ColumnInfo(name = "can_download")
    val canDownload: Boolean,
    @ColumnInfo(name = "can_share")
    val canShare: Boolean,
    @ColumnInfo(name = "can_delete")
    val canDelete: Boolean,
    /** Only the SHA-256 digest of an expiring share link token is stored; never the raw token. */
    @ColumnInfo(name = "share_link_digest_sha256")
    val shareLinkDigestSha256: String?,
    @ColumnInfo(name = "share_link_expires_at_ms")
    val shareLinkExpiresAtMs: Long?,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)

@Entity(
    tableName = "chat_attachments",
    foreignKeys = [
        ForeignKey(
            entity = ChatMessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SharedFileEntity::class,
            parentColumns = ["id"],
            childColumns = ["file_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["message_id"]),
        Index(value = ["file_id"]),
    ],
)
data class ChatAttachmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "message_id")
    val messageId: String,
    @ColumnInfo(name = "file_id")
    val fileId: String?,
    @ColumnInfo(name = "attachment_kind")
    val attachmentKind: String, // image | document | voice | video | archive
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long?,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)
