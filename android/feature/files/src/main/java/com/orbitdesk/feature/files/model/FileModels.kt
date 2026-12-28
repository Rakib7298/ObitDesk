package com.orbitdesk.feature.files.model

import kotlinx.serialization.Serializable

@Serializable
enum class FileCategory(val wireName: String) {
    IMAGE("image"),
    PDF("pdf"),
    DOCX("docx"),
    XLSX("xlsx"),
    PPTX("pptx"),
    TXT("txt"),
    CSV("csv"),
    AUDIO("audio"),
    VIDEO("video"),
    ZIP("zip"),
    OTHER("other"),
}

@Serializable
enum class UploadState(val wireName: String) {
    PENDING("pending"),
    UPLOADING("uploading"),
    INTERRUPTED("interrupted"),
    UPLOADED("uploaded"),
    FAILED("failed"),
}

@Serializable
enum class MalwareScanStatus(val wireName: String) {
    NOT_SCANNED("not_scanned"),
    CLEAN("clean"),
    QUARANTINED("quarantined"),
}

enum class FileStorageBackendStatus(val label: String) {
    LOCAL_PRIVATE_ONLY("Local Private Storage (Supabase Storage Not Configured)"),
    CONNECTED("Private Cloud Storage Connected"),
    OFFLINE("Offline (Upload Recovery Queued)"),
}

data class SharedFile(
    val id: String,
    val workspaceId: String,
    val folderPath: String,
    val sanitizedName: String,
    val category: FileCategory,
    val mimeType: String,
    val byteSize: Long,
    val sha256Hex: String,
    val storagePath: String,
    val uploadState: UploadState,
    val uploadedBytes: Long,
    val ownerUserId: String,
    val isPrivate: Boolean,
    val malwareScanStatus: MalwareScanStatus,
    val retentionExpiresAtMs: Long?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val progressFraction: Float
        get() = if (byteSize <= 0L) 0f else (uploadedBytes.toFloat() / byteSize.toFloat()).coerceIn(0f, 1f)
}

data class FileVersion(
    val id: String,
    val fileId: String,
    val versionNumber: Int,
    val byteSize: Long,
    val sha256Hex: String,
    val storagePath: String,
    val uploadedByUserId: String,
    val createdAtMs: Long,
)

data class ExpiringShareLink(
    val permissionId: String,
    val fileId: String,
    /** Shown once to the creator; ONLY its SHA-256 digest is stored in Room / PostgreSQL. */
    val oneTimeShareToken: String,
    val expiresAtMs: Long,
    val allowDownload: Boolean,
)

data class SignedDownloadGrant(
    val fileId: String,
    val sanitizedName: String,
    val mimeType: String,
    val signedUrlOrLocalUri: String,
    val isShortLivedRemoteSignedUrl: Boolean,
    val expiresAtMs: Long,
)

data class StorageUsageSummary(
    val workspaceId: String,
    val totalFiles: Int,
    val totalBytes: Long,
    val quotaBytes: Long,
)

data class ValidatedFileDescriptor(
    val sanitizedName: String,
    val normalizedFolderPath: String,
    val detectedMimeType: String,
    val category: FileCategory,
    val byteSize: Long,
    val sha256Hex: String,
)

/**
 * Private cloud storage port (Supabase Storage private bucket + Edge Function signed URLs).
 * Never exposes permanent public URLs.
 */
interface FileStorageBackendPort {
    val status: FileStorageBackendStatus
    suspend fun uploadPrivateObject(
        workspaceId: String,
        storagePath: String,
        mimeType: String,
        payload: ByteArray,
    ): Result<Unit>

    suspend fun mintShortLivedSignedUrl(
        workspaceId: String,
        storagePath: String,
        ttlSeconds: Long,
    ): Result<String>

    suspend fun deletePrivateObject(storagePath: String): Result<Unit>
}

class UnconfiguredFileStorageBackendPort : FileStorageBackendPort {
    override val status: FileStorageBackendStatus = FileStorageBackendStatus.LOCAL_PRIVATE_ONLY

    override suspend fun uploadPrivateObject(
        workspaceId: String,
        storagePath: String,
        mimeType: String,
        payload: ByteArray,
    ): Result<Unit> = Result.failure(IllegalStateException("ERR_STORAGE_BACKEND_NOT_CONFIGURED"))

    override suspend fun mintShortLivedSignedUrl(
        workspaceId: String,
        storagePath: String,
        ttlSeconds: Long,
    ): Result<String> = Result.failure(IllegalStateException("ERR_STORAGE_BACKEND_NOT_CONFIGURED"))

    override suspend fun deletePrivateObject(storagePath: String): Result<Unit> = Result.success(Unit)
}
