package com.orbitdesk.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.orbitdesk.core.database.entity.ChatAttachmentEntity
import com.orbitdesk.core.database.entity.FilePermissionEntity
import com.orbitdesk.core.database.entity.FileVersionEntity
import com.orbitdesk.core.database.entity.SharedFileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FileSharingDao {
    @Query("SELECT * FROM shared_files WHERE workspace_id = :workspaceId ORDER BY updated_at_ms DESC")
    fun observeWorkspaceFiles(workspaceId: String): Flow<List<SharedFileEntity>>

    @Query("SELECT * FROM shared_files WHERE workspace_id = :workspaceId ORDER BY updated_at_ms DESC")
    suspend fun findWorkspaceFiles(workspaceId: String): List<SharedFileEntity>

    @Query("SELECT * FROM shared_files WHERE id = :fileId LIMIT 1")
    suspend fun findFileById(fileId: String): SharedFileEntity?

    @Query(
        "SELECT * FROM shared_files WHERE workspace_id = :workspaceId AND sanitized_name LIKE '%' || :query || '%' ORDER BY updated_at_ms DESC LIMIT 50",
    )
    suspend fun searchWorkspaceFiles(workspaceId: String, query: String): List<SharedFileEntity>

    @Query("SELECT * FROM shared_files WHERE upload_state IN ('pending', 'interrupted') ORDER BY updated_at_ms ASC")
    suspend fun findRecoverableUploads(): List<SharedFileEntity>

    @Query("SELECT COALESCE(SUM(byte_size), 0) FROM shared_files WHERE workspace_id = :workspaceId")
    suspend fun sumWorkspaceBytes(workspaceId: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFile(file: SharedFileEntity)

    @Query("DELETE FROM shared_files WHERE id = :fileId")
    suspend fun deleteFileById(fileId: String)

    // Versions
    @Query("SELECT * FROM file_versions WHERE file_id = :fileId ORDER BY version_number DESC")
    suspend fun findVersions(fileId: String): List<FileVersionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVersion(version: FileVersionEntity)

    // Permissions & Expiring Share Links
    @Query("SELECT * FROM file_permissions WHERE file_id = :fileId ORDER BY created_at_ms DESC")
    suspend fun findPermissions(fileId: String): List<FilePermissionEntity>

    @Query("SELECT * FROM file_permissions WHERE share_link_digest_sha256 = :digest LIMIT 1")
    suspend fun findPermissionByShareDigest(digest: String): FilePermissionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPermission(permission: FilePermissionEntity)

    @Query("DELETE FROM file_permissions WHERE id = :permissionId")
    suspend fun deletePermissionById(permissionId: String)

    // Chat Attachments
    @Query("SELECT * FROM chat_attachments WHERE message_id = :messageId ORDER BY created_at_ms ASC")
    suspend fun findAttachmentsForMessage(messageId: String): List<ChatAttachmentEntity>

    @Query("SELECT * FROM chat_attachments WHERE message_id = :messageId ORDER BY created_at_ms ASC")
    fun observeAttachmentsForMessage(messageId: String): Flow<List<ChatAttachmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChatAttachment(attachment: ChatAttachmentEntity)
}
