package com.orbitdesk.feature.files.engine

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.FileSharingDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.FilePermissionEntity
import com.orbitdesk.core.database.entity.FileVersionEntity
import com.orbitdesk.core.database.entity.SharedFileEntity
import com.orbitdesk.feature.collaboration.model.WorkspaceAction
import com.orbitdesk.feature.collaboration.model.WorkspaceRbacPolicy
import com.orbitdesk.feature.collaboration.model.WorkspaceRole
import com.orbitdesk.feature.files.model.ExpiringShareLink
import com.orbitdesk.feature.files.model.FileCategory
import com.orbitdesk.feature.files.model.FileStorageBackendPort
import com.orbitdesk.feature.files.model.FileStorageBackendStatus
import com.orbitdesk.feature.files.model.FileVersion
import com.orbitdesk.feature.files.model.MalwareScanStatus
import com.orbitdesk.feature.files.model.SharedFile
import com.orbitdesk.feature.files.model.SignedDownloadGrant
import com.orbitdesk.feature.files.model.StorageUsageSummary
import com.orbitdesk.feature.files.model.UnconfiguredFileStorageBackendPort
import com.orbitdesk.feature.files.model.UploadState
import com.orbitdesk.feature.files.security.FileSecurityValidator
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Secure, private-by-default file sharing engine for OrbitDesk M5.5.
 *
 * Security invariants:
 * - Private storage by default (`is_private = true`); never emits permanent public URLs.
 * - Magic-byte MIME + size + filename traversal validation via [FileSecurityValidator].
 * - Workspace RBAC authorization verified on every upload, download, rename, share, and delete.
 * - Expiring share links persist ONLY their SHA-256 digest (`share_link_digest_sha256`).
 * - Access audit events are written to Room `audit_events` without ever logging file contents.
 * - Supports interrupted upload recovery and physical local blob cleanup on deletion.
 */
class SecureFileSharingManager(
    private val fileDao: FileSharingDao,
    private val collaborationDao: CollaborationDao,
    private val privateStorageRoot: File,
    private val auditEventDao: AuditEventDao? = null,
    private val backendPort: FileStorageBackendPort = UnconfiguredFileStorageBackendPort(),
    private val maxFileBytes: Long = FileSecurityValidator.DEFAULT_MAX_FILE_BYTES,
    private val workspaceQuotaBytes: Long = 500L * 1024L * 1024L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val secureRandom = SecureRandom()

    val backendStatus: FileStorageBackendStatus
        get() = backendPort.status

    fun observeWorkspaceFiles(workspaceId: String): Flow<List<SharedFile>> =
        fileDao.observeWorkspaceFiles(workspaceId).map { list -> list.map { it.toDomain() } }

    suspend fun uploadFile(
        workspaceId: String,
        actorUserId: String,
        rawFileName: String,
        folderPath: String = "/",
        declaredMimeType: String? = null,
        payload: ByteArray,
        simulateInterruptAtBytes: Long? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Result<SharedFile> = mutex.withLock {
        val role = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.SEND_MESSAGE)) {
            recordAudit("FILE_ACCESS_DENIED", "warn", "Unauthorized file upload blocked")
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }

        val validated = FileSecurityValidator.validate(
            rawFileName = rawFileName,
            rawFolderPath = folderPath,
            declaredMimeType = declaredMimeType,
            payload = payload,
            maxBytes = maxFileBytes,
        ).getOrElse { err ->
            recordAudit("FILE_VALIDATION_REJECTED", "warn", "Rejected file upload (${err.message})")
            return@withLock Result.failure(err)
        }

        val currentUsage = fileDao.sumWorkspaceBytes(workspaceId)
        if (currentUsage + validated.byteSize > workspaceQuotaBytes) {
            return@withLock Result.failure(IllegalStateException("ERR_WORKSPACE_STORAGE_QUOTA_EXCEEDED"))
        }

        val now = clockMs()
        val fileId = "fil_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val blobDir = File(privateStorageRoot, "$workspaceId/$fileId").apply { mkdirs() }
        val localBlob = File(blobDir, "v1_${validated.sanitizedName}")
        val relativeStoragePath = "$workspaceId/$fileId/v1_${validated.sanitizedName}"

        // Always persist private local staging blob so interrupted uploads can safely resume.
        localBlob.writeBytes(payload)

        if (simulateInterruptAtBytes != null && simulateInterruptAtBytes < validated.byteSize) {
            onProgress(simulateInterruptAtBytes, validated.byteSize)
            val interrupted = SharedFileEntity(
                id = fileId,
                workspaceId = workspaceId,
                folderPath = validated.normalizedFolderPath,
                sanitizedName = validated.sanitizedName,
                fileCategory = validated.category.wireName,
                mimeType = validated.detectedMimeType,
                byteSize = validated.byteSize,
                sha256Hex = validated.sha256Hex,
                storagePath = relativeStoragePath,
                uploadState = UploadState.INTERRUPTED.wireName,
                uploadedBytes = simulateInterruptAtBytes.coerceAtLeast(0L),
                ownerUserId = actorUserId,
                isPrivate = true,
                malwareScanStatus = MalwareScanStatus.NOT_SCANNED.wireName,
                retentionExpiresAtMs = null,
                createdAtMs = now,
                updatedAtMs = now,
            )
            fileDao.upsertFile(interrupted)
            recordAudit("FILE_UPLOAD_INTERRUPTED", "warn", "File upload interrupted; queued for recovery")
            return@withLock Result.success(interrupted.toDomain())
        }

        onProgress(validated.byteSize, validated.byteSize)

        val remoteResult = backendPort.uploadPrivateObject(
            workspaceId = workspaceId,
            storagePath = relativeStoragePath,
            mimeType = validated.detectedMimeType,
            payload = payload,
        )
        val finalState = if (remoteResult.isSuccess || backendPort.status == FileStorageBackendStatus.LOCAL_PRIVATE_ONLY) {
            UploadState.UPLOADED
        } else {
            UploadState.INTERRUPTED
        }

        val entity = SharedFileEntity(
            id = fileId,
            workspaceId = workspaceId,
            folderPath = validated.normalizedFolderPath,
            sanitizedName = validated.sanitizedName,
            fileCategory = validated.category.wireName,
            mimeType = validated.detectedMimeType,
            byteSize = validated.byteSize,
            sha256Hex = validated.sha256Hex,
            storagePath = relativeStoragePath,
            uploadState = finalState.wireName,
            uploadedBytes = if (finalState == UploadState.UPLOADED) validated.byteSize else 0L,
            ownerUserId = actorUserId,
            isPrivate = true,
            malwareScanStatus = MalwareScanStatus.NOT_SCANNED.wireName,
            retentionExpiresAtMs = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        fileDao.upsertFile(entity)
        fileDao.upsertVersion(
            FileVersionEntity(
                id = "fv_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                fileId = fileId,
                versionNumber = 1,
                byteSize = validated.byteSize,
                sha256Hex = validated.sha256Hex,
                storagePath = relativeStoragePath,
                uploadedByUserId = actorUserId,
                createdAtMs = now,
            ),
        )
        recordAudit("FILE_UPLOADED", "info", "Stored private file (${validated.category.wireName}, ${validated.byteSize}B)")
        Result.success(entity.toDomain())
    }

    suspend fun resumeInterruptedUploads(): Int = mutex.withLock {
        val pending = fileDao.findRecoverableUploads()
        var recovered = 0
        for (row in pending) {
            val localFile = File(privateStorageRoot, row.storagePath)
            if (!localFile.exists()) continue
            val payload = localFile.readBytes()
            val remote = backendPort.uploadPrivateObject(
                workspaceId = row.workspaceId,
                storagePath = row.storagePath,
                mimeType = row.mimeType,
                payload = payload,
            )
            if (remote.isSuccess || backendPort.status == FileStorageBackendStatus.LOCAL_PRIVATE_ONLY) {
                val now = clockMs()
                fileDao.upsertFile(
                    row.copy(
                        uploadState = UploadState.UPLOADED.wireName,
                        uploadedBytes = row.byteSize,
                        updatedAtMs = now,
                    ),
                )
                if (fileDao.findVersions(row.id).isEmpty()) {
                    fileDao.upsertVersion(
                        FileVersionEntity(
                            id = "fv_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                            fileId = row.id,
                            versionNumber = 1,
                            byteSize = row.byteSize,
                            sha256Hex = row.sha256Hex,
                            storagePath = row.storagePath,
                            uploadedByUserId = row.ownerUserId,
                            createdAtMs = now,
                        ),
                    )
                }
                recovered++
                recordAudit("FILE_UPLOAD_RECOVERED", "info", "Recovered interrupted private upload")
            }
        }
        recovered
    }

    suspend fun uploadNewVersion(
        fileId: String,
        actorUserId: String,
        payload: ByteArray,
    ): Result<FileVersion> = mutex.withLock {
        val existing = fileDao.findFileById(fileId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        val role = resolveRole(existing.workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val validated = FileSecurityValidator.validate(
            rawFileName = existing.sanitizedName,
            rawFolderPath = existing.folderPath,
            declaredMimeType = existing.mimeType,
            payload = payload,
            maxBytes = maxFileBytes,
        ).getOrElse { return@withLock Result.failure(it) }

        val versions = fileDao.findVersions(fileId)
        val nextNum = (versions.maxOfOrNull { it.versionNumber } ?: 0) + 1
        val now = clockMs()
        val relPath = "${existing.workspaceId}/$fileId/v${nextNum}_${existing.sanitizedName}"
        val blob = File(privateStorageRoot, relPath).apply { parentFile?.mkdirs() }
        blob.writeBytes(payload)

        val versionEntity = FileVersionEntity(
            id = "fv_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            fileId = fileId,
            versionNumber = nextNum,
            byteSize = validated.byteSize,
            sha256Hex = validated.sha256Hex,
            storagePath = relPath,
            uploadedByUserId = actorUserId,
            createdAtMs = now,
        )
        fileDao.upsertVersion(versionEntity)
        fileDao.upsertFile(
            existing.copy(
                byteSize = validated.byteSize,
                sha256Hex = validated.sha256Hex,
                storagePath = relPath,
                uploadedBytes = validated.byteSize,
                uploadState = UploadState.UPLOADED.wireName,
                updatedAtMs = now,
            ),
        )
        Result.success(versionEntity.toDomain())
    }

    suspend fun getFileVersions(fileId: String, actorUserId: String): Result<List<FileVersion>> {
        val existing = fileDao.findFileById(fileId)
            ?: return Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        val role = resolveRole(existing.workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.VIEW_WORKSPACE)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        return Result.success(fileDao.findVersions(fileId).map { it.toDomain() })
    }

    suspend fun renameFile(
        fileId: String,
        actorUserId: String,
        newRawName: String,
    ): Result<SharedFile> = mutex.withLock {
        val existing = fileDao.findFileById(fileId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        val role = resolveRole(existing.workspaceId, actorUserId)
        val allowed = existing.ownerUserId == actorUserId ||
            WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.PIN_OR_MODERATE_MESSAGE)
        if (!allowed) return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))

        val clean = FileSecurityValidator.sanitizeFileName(newRawName)
        val updated = existing.copy(sanitizedName = clean, updatedAtMs = clockMs())
        fileDao.upsertFile(updated)
        Result.success(updated.toDomain())
    }

    suspend fun createExpiringShareLink(
        fileId: String,
        actorUserId: String,
        ttlMs: Long = 3_600_000L,
        allowDownload: Boolean = true,
    ): Result<ExpiringShareLink> = mutex.withLock {
        val existing = fileDao.findFileById(fileId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        val role = resolveRole(existing.workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val tokenBytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        val oneTimeToken = "orb_shr_" + tokenBytes.joinToString("") { "%02x".format(it) }
        val digest = FileSecurityValidator.sha256Hex(oneTimeToken.toByteArray(Charsets.UTF_8))
        val now = clockMs()
        val boundedTtl = ttlMs.coerceIn(60_000L, 7L * 86_400_000L)
        val expiresAt = now + boundedTtl
        val permId = "fp_${UUID.randomUUID().toString().replace("-", "").take(12)}"

        fileDao.upsertPermission(
            FilePermissionEntity(
                id = permId,
                fileId = fileId,
                granteeUserId = null,
                granteeRole = null,
                canView = true,
                canDownload = allowDownload,
                canShare = false,
                canDelete = false,
                shareLinkDigestSha256 = digest,
                shareLinkExpiresAtMs = expiresAt,
                createdAtMs = now,
            ),
        )
        recordAudit("FILE_SHARE_LINK_CREATED", "info", "Created expiring file share link (ttlMs=$boundedTtl)")
        Result.success(
            ExpiringShareLink(
                permissionId = permId,
                fileId = fileId,
                oneTimeShareToken = oneTimeToken,
                expiresAtMs = expiresAt,
                allowDownload = allowDownload,
            ),
        )
    }

    suspend fun authorizeDownload(
        fileId: String,
        requestingUserId: String?,
        shareLinkToken: String? = null,
        signedUrlTtlSeconds: Long = 120L,
    ): Result<SignedDownloadGrant> {
        val existing = fileDao.findFileById(fileId)
            ?: return Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        if (existing.malwareScanStatus == MalwareScanStatus.QUARANTINED.wireName) {
            recordAudit("FILE_ACCESS_DENIED", "warn", "Blocked download of quarantined file")
            return Result.failure(SecurityException("ERR_FILE_QUARANTINED"))
        }
        val now = clockMs()
        val retentionExpiry = existing.retentionExpiresAtMs
        if (retentionExpiry != null && retentionExpiry <= now) {
            return Result.failure(IllegalStateException("ERR_FILE_RETENTION_EXPIRED"))
        }

        val authorized = if (!shareLinkToken.isNullOrBlank()) {
            val digest = FileSecurityValidator.sha256Hex(shareLinkToken.trim().toByteArray(Charsets.UTF_8))
            val perm = fileDao.findPermissionByShareDigest(digest)
            when {
                perm == null || perm.fileId != fileId -> {
                    recordAudit("FILE_ACCESS_DENIED", "warn", "Invalid share link token rejected")
                    return Result.failure(SecurityException("ERR_SHARE_LINK_INVALID"))
                }
                perm.shareLinkExpiresAtMs.let { exp -> exp == null || exp <= now } -> {
                    recordAudit("FILE_ACCESS_DENIED", "warn", "Expired share link token rejected")
                    return Result.failure(SecurityException("ERR_SHARE_LINK_EXPIRED"))
                }
                !perm.canDownload -> {
                    recordAudit("FILE_ACCESS_DENIED", "warn", "View-only share link download rejected")
                    return Result.failure(SecurityException("ERR_DOWNLOAD_NOT_PERMITTED"))
                }
                else -> true
            }
        } else {
            val uid = requestingUserId ?: ""
            val role = resolveRole(existing.workspaceId, uid)
            WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.VIEW_WORKSPACE)
        }

        if (!authorized) {
            recordAudit("FILE_ACCESS_DENIED", "warn", "Unauthorized file download rejected")
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }

        val clampedTtlSec = signedUrlTtlSeconds.coerceIn(30L, 300L)
        val remoteSigned = backendPort.mintShortLivedSignedUrl(
            workspaceId = existing.workspaceId,
            storagePath = existing.storagePath,
            ttlSeconds = clampedTtlSec,
        )
        val grant = if (remoteSigned.isSuccess) {
            SignedDownloadGrant(
                fileId = existing.id,
                sanitizedName = existing.sanitizedName,
                mimeType = existing.mimeType,
                signedUrlOrLocalUri = remoteSigned.getOrThrow(),
                isShortLivedRemoteSignedUrl = true,
                expiresAtMs = now + clampedTtlSec * 1_000L,
            )
        } else {
            val localFile = File(privateStorageRoot, existing.storagePath)
            if (!localFile.exists()) {
                return Result.failure(IllegalStateException("ERR_LOCAL_BLOB_MISSING"))
            }
            SignedDownloadGrant(
                fileId = existing.id,
                sanitizedName = existing.sanitizedName,
                mimeType = existing.mimeType,
                signedUrlOrLocalUri = localFile.absolutePath,
                isShortLivedRemoteSignedUrl = false,
                expiresAtMs = now + clampedTtlSec * 1_000L,
            )
        }
        recordAudit("FILE_DOWNLOAD_AUTHORIZED", "info", "Authorized short-lived file download (ttl=${clampedTtlSec}s)")
        return Result.success(grant)
    }

    suspend fun readAuthorizedPreviewText(
        fileId: String,
        requestingUserId: String,
        maxChars: Int = 4_000,
    ): Result<String> {
        val grant = authorizeDownload(fileId, requestingUserId).getOrElse { return Result.failure(it) }
        if (!grant.mimeType.startsWith("text/")) {
            return Result.failure(IllegalArgumentException("ERR_PREVIEW_ONLY_FOR_TEXT"))
        }
        val file = File(grant.signedUrlOrLocalUri)
        if (!file.exists()) return Result.failure(IllegalStateException("ERR_LOCAL_BLOB_MISSING"))
        return Result.success(file.readText(Charsets.UTF_8).take(maxChars))
    }

    suspend fun searchFiles(
        workspaceId: String,
        actorUserId: String,
        query: String,
    ): Result<List<SharedFile>> {
        val role = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.VIEW_WORKSPACE)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val clean = query.trim()
        if (clean.isEmpty()) return Result.success(emptyList())
        return Result.success(fileDao.searchWorkspaceFiles(workspaceId, clean).map { it.toDomain() })
    }

    suspend fun getStorageUsage(workspaceId: String, actorUserId: String): Result<StorageUsageSummary> {
        val role = resolveRole(workspaceId, actorUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.VIEW_WORKSPACE)) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val files = fileDao.findWorkspaceFiles(workspaceId)
        return Result.success(
            StorageUsageSummary(
                workspaceId = workspaceId,
                totalFiles = files.size,
                totalBytes = files.sumOf { it.byteSize },
                quotaBytes = workspaceQuotaBytes,
            ),
        )
    }

    suspend fun deleteFile(fileId: String, actorUserId: String): Result<Unit> = mutex.withLock {
        val existing = fileDao.findFileById(fileId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_FILE_NOT_FOUND"))
        val role = resolveRole(existing.workspaceId, actorUserId)
        val allowed = existing.ownerUserId == actorUserId ||
            WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.PIN_OR_MODERATE_MESSAGE)
        if (!allowed) {
            recordAudit("FILE_ACCESS_DENIED", "warn", "Unauthorized file delete blocked")
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }

        // Delete remote object + physical app-private folder + DB row (versions & permissions CASCADE).
        backendPort.deletePrivateObject(existing.storagePath)
        File(privateStorageRoot, "${existing.workspaceId}/${existing.id}").deleteRecursively()
        fileDao.deleteFileById(fileId)
        recordAudit("FILE_DELETED", "info", "Deleted private file and purged local storage")
        Result.success(Unit)
    }

    suspend fun purgeWorkspaceStorageDirectory(workspaceId: String) = mutex.withLock {
        File(privateStorageRoot, workspaceId).deleteRecursively()
        recordAudit("WORKSPACE_FILES_PURGED", "info", "Purged workspace private file storage directory")
    }

    private suspend fun resolveRole(workspaceId: String, userId: String): WorkspaceRole? {
        if (userId.isBlank()) return null
        val raw = collaborationDao.findMember(workspaceId, userId)?.role ?: return null
        return WorkspaceRole.entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: WorkspaceRole.GUEST
    }

    private suspend fun recordAudit(eventType: String, severity: String, summary: String) {
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = severity,
                redactedSummary = summary,
                actorScope = "feature.files",
                createdAtMs = clockMs(),
            ),
        )
    }

    private fun SharedFileEntity.toDomain() = SharedFile(
        id = id,
        workspaceId = workspaceId,
        folderPath = folderPath,
        sanitizedName = sanitizedName,
        category = FileCategory.entries.firstOrNull { it.wireName == fileCategory } ?: FileCategory.OTHER,
        mimeType = mimeType,
        byteSize = byteSize,
        sha256Hex = sha256Hex,
        storagePath = storagePath,
        uploadState = UploadState.entries.firstOrNull { it.wireName == uploadState } ?: UploadState.PENDING,
        uploadedBytes = uploadedBytes,
        ownerUserId = ownerUserId,
        isPrivate = isPrivate,
        malwareScanStatus = MalwareScanStatus.entries.firstOrNull { it.wireName == malwareScanStatus }
            ?: MalwareScanStatus.NOT_SCANNED,
        retentionExpiresAtMs = retentionExpiresAtMs,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    private fun FileVersionEntity.toDomain() = FileVersion(
        id = id,
        fileId = fileId,
        versionNumber = versionNumber,
        byteSize = byteSize,
        sha256Hex = sha256Hex,
        storagePath = storagePath,
        uploadedByUserId = uploadedByUserId,
        createdAtMs = createdAtMs,
    )
}
