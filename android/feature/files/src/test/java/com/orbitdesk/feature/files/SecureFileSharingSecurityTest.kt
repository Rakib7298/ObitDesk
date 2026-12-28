package com.orbitdesk.feature.files

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.FileSharingDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatAttachmentEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.FilePermissionEntity
import com.orbitdesk.core.database.entity.FileVersionEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.SharedFileEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity
import com.orbitdesk.feature.files.engine.SecureFileSharingManager
import com.orbitdesk.feature.files.model.UploadState
import com.orbitdesk.feature.files.security.FileSecurityValidator
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureFileSharingSecurityTest {

    @Test
    fun blocksSpoofedMimeDangerousBinaryOversizedAndSanitizesTraversalFilename() = runTest {
        val tempDir = Files.createTempDirectory("orbit_files_sec_1").toFile()
        try {
            val (manager, collabDao, _, audits) = createFixture(tempDir)
            collabDao.seedMember("ws-1", "alice", "owner")

            // 1. Spoofed ELF binary renamed to report.pdf -> MUST BE BLOCKED
            val elfBytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x02, 0x01)
            val elfResult = manager.uploadFile(
                workspaceId = "ws-1",
                actorUserId = "alice",
                rawFileName = "report.pdf",
                declaredMimeType = "application/pdf",
                payload = elfBytes,
            )
            assertTrue("ELF binary masquerading as PDF must fail", elfResult.isFailure)
            assertTrue(elfResult.exceptionOrNull()?.message?.contains("DANGEROUS_BINARY") == true)

            // 2. Plain text masquerading as image/png -> MUST BE BLOCKED
            val spoofedPng = manager.uploadFile(
                workspaceId = "ws-1",
                actorUserId = "alice",
                rawFileName = "photo.png",
                declaredMimeType = "image/png",
                payload = "definitely not a png".toByteArray(),
            )
            assertTrue("Text masquerading as PNG must fail", spoofedPng.isFailure)

            // 3. Oversized file -> MUST BE BLOCKED
            val smallCapManager = createFixture(tempDir, maxBytes = 100L).first
            val oversized = smallCapManager.uploadFile(
                workspaceId = "ws-1",
                actorUserId = "alice",
                rawFileName = "big.txt",
                declaredMimeType = "text/plain",
                payload = ByteArray(150) { 'A'.code.toByte() },
            )
            // Note: smallCapManager has its own fake DAO, so seed member first via direct validator check too
            val validatorOversized = FileSecurityValidator.validate(
                rawFileName = "big.txt",
                rawFolderPath = "/",
                declaredMimeType = "text/plain",
                payload = ByteArray(150) { 'A'.code.toByte() },
                maxBytes = 100L,
            )
            assertTrue(validatorOversized.isFailure)
            assertEquals("ERR_FILE_TOO_LARGE", validatorOversized.exceptionOrNull()?.message)
            assertTrue(oversized.isFailure)

            // 4. Path traversal filename sanitized safely
            val clean = FileSecurityValidator.sanitizeFileName("../../etc/passwd\u0000.pdf")
            assertFalse(clean.contains(".."))
            assertFalse(clean.contains("/"))
            assertTrue(audits.events.any { it.eventType == "FILE_VALIDATION_REJECTED" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun enforcesPrivateAuthorizationExpiringShareLinksInterruptedRecoveryVersioningAndDeletion() = runTest {
        val tempDir = Files.createTempDirectory("orbit_files_sec_2").toFile()
        try {
            var now = 1_000_000L
            val (manager, collabDao, fileDao, audits) = createFixture(tempDir, clock = { now })
            collabDao.seedMember("ws-1", "alice", "owner")
            collabDao.seedMember("ws-1", "bob", "member")

            val pdfPayload = "%PDF-1.7\n1 0 obj\n<< /Title (OrbitDesk) >>\nendobj\n".toByteArray()

            // 1. Interrupted upload followed by recovery
            val interrupted = manager.uploadFile(
                workspaceId = "ws-1",
                actorUserId = "alice",
                rawFileName = "Proposal.pdf",
                folderPath = "/docs/2026",
                declaredMimeType = "application/pdf",
                payload = pdfPayload,
                simulateInterruptAtBytes = 10L,
            ).getOrThrow()
            assertEquals(UploadState.INTERRUPTED, interrupted.uploadState)
            assertEquals(10L, interrupted.uploadedBytes)

            val recoveredCount = manager.resumeInterruptedUploads()
            assertEquals(1, recoveredCount)
            assertEquals(UploadState.UPLOADED.wireName, fileDao.findFileById(interrupted.id)?.uploadState)

            // 2. Version history v2
            val v2 = manager.uploadNewVersion(
                fileId = interrupted.id,
                actorUserId = "alice",
                payload = "%PDF-1.7\n2 0 obj\n<< /Title (OrbitDesk v2) >>\nendobj\n".toByteArray(),
            ).getOrThrow()
            assertEquals(2, v2.versionNumber)
            assertEquals(2, manager.getFileVersions(interrupted.id, "bob").getOrThrow().size)

            // 3. Unauthorized outsider download -> REJECTED + logged
            val outsiderDownload = manager.authorizeDownload(interrupted.id, requestingUserId = "mallory")
            assertTrue("Non-member must not download private workspace file", outsiderDownload.isFailure)
            assertEquals("ERR_PERMISSION_DENIED", outsiderDownload.exceptionOrNull()?.message)

            // 4. Expiring share link works before expiry and FAILS CLOSED after expiry; only digest stored
            val share = manager.createExpiringShareLink(
                fileId = interrupted.id,
                actorUserId = "alice",
                ttlMs = 120_000L,
                allowDownload = true,
            ).getOrThrow()
            val storedPerms = fileDao.findPermissions(interrupted.id)
            assertTrue(storedPerms.none { it.shareLinkDigestSha256 == share.oneTimeShareToken })

            val validGrant = manager.authorizeDownload(
                fileId = interrupted.id,
                requestingUserId = null,
                shareLinkToken = share.oneTimeShareToken,
            )
            assertTrue("Valid share link should grant short-lived download", validGrant.isSuccess)

            // Advance clock past expiry
            now += 200_000L
            val expiredGrant = manager.authorizeDownload(
                fileId = interrupted.id,
                requestingUserId = null,
                shareLinkToken = share.oneTimeShareToken,
            )
            assertTrue("Expired share link MUST fail closed", expiredGrant.isFailure)
            assertEquals("ERR_SHARE_LINK_EXPIRED", expiredGrant.exceptionOrNull()?.message)

            // 5. File deletion removes metadata AND physical private blob
            val blobDir = File(tempDir, "ws-1/${interrupted.id}")
            assertTrue(blobDir.exists())
            assertTrue(manager.deleteFile(interrupted.id, "alice").isSuccess)
            assertFalse("Physical file blob must be purged on deletion", blobDir.exists())
            assertEquals(null, fileDao.findFileById(interrupted.id))
            assertTrue(audits.events.any { it.eventType == "FILE_ACCESS_DENIED" })
            assertTrue(audits.events.any { it.eventType == "FILE_DELETED" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private data class Fixture(
        val first: SecureFileSharingManager,
        val second: InMemoryCollabDao,
        val third: InMemoryFileDao,
        val fourth: InMemoryAuditDao,
    )

    private fun createFixture(
        root: File,
        maxBytes: Long = FileSecurityValidator.DEFAULT_MAX_FILE_BYTES,
        clock: () -> Long = { System.currentTimeMillis() },
    ): Fixture {
        val collabDao = InMemoryCollabDao()
        val fileDao = InMemoryFileDao()
        val auditDao = InMemoryAuditDao()
        val manager = SecureFileSharingManager(
            fileDao = fileDao,
            collaborationDao = collabDao,
            privateStorageRoot = root,
            auditEventDao = auditDao,
            maxFileBytes = maxBytes,
            clockMs = clock,
        )
        return Fixture(manager, collabDao, fileDao, auditDao)
    }

    private class InMemoryAuditDao : AuditEventDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = MutableStateFlow(events.takeLast(limit))
        override fun observeCount(): Flow<Int> = MutableStateFlow(events.size)
        override suspend fun insert(event: AuditEventEntity) {
            events += event
        }
    }

    private class InMemoryFileDao : FileSharingDao {
        private val files = MutableStateFlow<Map<String, SharedFileEntity>>(emptyMap())
        private val versions = mutableListOf<FileVersionEntity>()
        private val permissions = mutableListOf<FilePermissionEntity>()
        private val attachments = mutableListOf<ChatAttachmentEntity>()

        override fun observeWorkspaceFiles(workspaceId: String): Flow<List<SharedFileEntity>> =
            files.map { map -> map.values.filter { it.workspaceId == workspaceId } }

        override suspend fun findWorkspaceFiles(workspaceId: String): List<SharedFileEntity> =
            files.value.values.filter { it.workspaceId == workspaceId }

        override suspend fun findFileById(fileId: String): SharedFileEntity? = files.value[fileId]

        override suspend fun searchWorkspaceFiles(workspaceId: String, query: String): List<SharedFileEntity> =
            files.value.values.filter { it.workspaceId == workspaceId && it.sanitizedName.contains(query, ignoreCase = true) }

        override suspend fun findRecoverableUploads(): List<SharedFileEntity> =
            files.value.values.filter { it.uploadState == "pending" || it.uploadState == "interrupted" }

        override suspend fun sumWorkspaceBytes(workspaceId: String): Long =
            files.value.values.filter { it.workspaceId == workspaceId }.sumOf { it.byteSize }

        override suspend fun upsertFile(file: SharedFileEntity) {
            files.value = files.value + (file.id to file)
        }

        override suspend fun deleteFileById(fileId: String) {
            files.value = files.value - fileId
            versions.removeAll { it.fileId == fileId }
            permissions.removeAll { it.fileId == fileId }
        }

        override suspend fun findVersions(fileId: String): List<FileVersionEntity> =
            versions.filter { it.fileId == fileId }.sortedByDescending { it.versionNumber }

        override suspend fun upsertVersion(version: FileVersionEntity) {
            versions.removeAll { it.id == version.id }
            versions += version
        }

        override suspend fun findPermissions(fileId: String): List<FilePermissionEntity> =
            permissions.filter { it.fileId == fileId }

        override suspend fun findPermissionByShareDigest(digest: String): FilePermissionEntity? =
            permissions.firstOrNull { it.shareLinkDigestSha256 == digest }

        override suspend fun upsertPermission(permission: FilePermissionEntity) {
            permissions.removeAll { it.id == permission.id }
            permissions += permission
        }

        override suspend fun deletePermissionById(permissionId: String) {
            permissions.removeAll { it.id == permissionId }
        }

        override suspend fun findAttachmentsForMessage(messageId: String): List<ChatAttachmentEntity> =
            attachments.filter { it.messageId == messageId }

        override fun observeAttachmentsForMessage(messageId: String): Flow<List<ChatAttachmentEntity>> =
            MutableStateFlow(attachments.filter { it.messageId == messageId })

        override suspend fun upsertChatAttachment(attachment: ChatAttachmentEntity) {
            attachments.removeAll { it.id == attachment.id }
            attachments += attachment
        }
    }

    private class InMemoryCollabDao : CollaborationDao {
        private val members = mutableListOf<WorkspaceMemberEntity>()

        fun seedMember(workspaceId: String, userId: String, role: String) {
            members += WorkspaceMemberEntity(
                id = "m_${workspaceId}_$userId",
                workspaceId = workspaceId,
                userId = userId,
                displayName = userId,
                role = role,
                joinedAtMs = 1L,
            )
        }

        override fun observeWorkspaces(): Flow<List<WorkspaceEntity>> = MutableStateFlow(emptyList())
        override suspend fun findWorkspaceById(workspaceId: String): WorkspaceEntity? = null
        override suspend fun upsertWorkspace(workspace: WorkspaceEntity) {}
        override suspend fun deleteWorkspaceById(workspaceId: String) {}
        override fun observeMembers(workspaceId: String): Flow<List<WorkspaceMemberEntity>> = MutableStateFlow(members)
        override suspend fun findMembers(workspaceId: String): List<WorkspaceMemberEntity> = members
        override suspend fun findMember(workspaceId: String, userId: String): WorkspaceMemberEntity? =
            members.firstOrNull { it.workspaceId == workspaceId && it.userId == userId }
        override suspend fun upsertMember(member: WorkspaceMemberEntity) {}
        override suspend fun deleteMember(workspaceId: String, userId: String) {}
        override suspend fun findInvitations(workspaceId: String): List<WorkspaceInvitationEntity> = emptyList()
        override suspend fun findInvitationByDigest(digest: String): WorkspaceInvitationEntity? = null
        override suspend fun upsertInvitation(invitation: WorkspaceInvitationEntity) {}
        override fun observeChannels(workspaceId: String): Flow<List<ChannelEntity>> = MutableStateFlow(emptyList())
        override suspend fun findChannels(workspaceId: String): List<ChannelEntity> = emptyList()
        override suspend fun findChannelById(channelId: String): ChannelEntity? = null
        override suspend fun upsertChannel(channel: ChannelEntity) {}
        override fun observeMessages(channelId: String): Flow<List<ChatMessageEntity>> = MutableStateFlow(emptyList())
        override suspend fun findMessages(channelId: String): List<ChatMessageEntity> = emptyList()
        override suspend fun findMessagesPage(channelId: String, beforeTimestampMs: Long, limit: Int): List<ChatMessageEntity> = emptyList()
        override suspend fun findMessageById(messageId: String): ChatMessageEntity? = null
        override suspend fun findMessageByIdempotencyKey(idempotencyKey: String): ChatMessageEntity? = null
        override suspend fun findQueuedOfflineMessages(): List<ChatMessageEntity> = emptyList()
        override suspend fun searchMessages(workspaceId: String, query: String): List<ChatMessageEntity> = emptyList()
        override suspend fun upsertMessage(message: ChatMessageEntity) {}
        override fun observeWorkspaceSharedAiConversations(workspaceId: String): Flow<List<SharedAiConversationEntity>> = MutableStateFlow(emptyList())
        override suspend fun findWorkspaceSharedAiConversations(workspaceId: String): List<SharedAiConversationEntity> = emptyList()
        override suspend fun findPrivateAiConversations(ownerUserId: String): List<SharedAiConversationEntity> = emptyList()
        override suspend fun findSharedAiConversationById(conversationId: String): SharedAiConversationEntity? = null
        override suspend fun upsertSharedAiConversation(conversation: SharedAiConversationEntity) {}
    }
}
