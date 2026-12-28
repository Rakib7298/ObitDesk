package com.orbitdesk.feature.execution.files

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.feature.execution.model.AiFileAccountStrategy
import com.orbitdesk.feature.execution.model.AiFileAnalysisPlan
import com.orbitdesk.feature.execution.model.AiFileAttachmentInput
import com.orbitdesk.feature.execution.model.AiFileExternalConsent
import com.orbitdesk.feature.providers.account.MultiAccountManager
import com.orbitdesk.feature.providers.model.AiAccount
import java.security.MessageDigest
import java.util.UUID

/**
 * Enforces explicit user consent, MIME/size validation, and local text extraction fallback
 * before sharing any document or file with external AI provider accounts (M5 Section 11).
 */
class AiFileAnalysisCoordinator(
    private val accountManager: MultiAccountManager,
    private val auditEventDao: AuditEventDao? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * Inspects file size/type + every selected account's provider capability and prepares an
     * explicit consent summary (never transmitting anything yet).
     */
    suspend fun preparePlan(
        file: AiFileAttachmentInput,
        targetAccountIds: List<String>,
    ): Result<AiFileAnalysisPlan> {
        if (file.bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("ERR_FILE_EMPTY"))
        }
        if (file.bytes.size > MAX_FILE_BYTES) {
            return Result.failure(IllegalArgumentException("ERR_FILE_TOO_LARGE"))
        }
        val cleanName = sanitizeFilename(file.displayName)
        val detectedMime = detectSafeMime(file.bytes, file.mimeType, cleanName)
            ?: return Result.failure(SecurityException("ERR_UNSUPPORTED_OR_SPOOFED_MIME"))

        val sha256 = sha256Hex(file.bytes)
        val extracted = extractLocalTextIfPossible(file.bytes, detectedMime)

        val strategies = targetAccountIds.mapNotNull { accId ->
            val acc: AiAccount = accountManager.getAccount(accId) ?: return@mapNotNull null
            val caps = accountManager.inspectCapabilities(accId).getOrNull()
            val nativeSupported = when {
                detectedMime.startsWith("image/") -> caps?.supportsImageInput == true
                else -> caps?.supportsFileUpload == true
            }
            val strategy = when {
                caps == null || !caps.supportsParallelAutoDispatch ->
                    "Unsupported for automated file dispatch (${caps?.capabilityState?.wireName ?: "unknown"})"
                nativeSupported ->
                    "Native provider upload supported (requires explicit user confirmation)"
                extracted != null ->
                    "Provider lacks native upload for $detectedMime; will send locally extracted text after confirmation"
                else ->
                    "Provider does not natively support $detectedMime and local text extraction is unavailable"
            }
            AiFileAccountStrategy(
                accountId = acc.id,
                accountAlias = acc.alias,
                providerKey = acc.providerKey,
                nativeUploadSupported = nativeSupported,
                strategySummary = strategy,
            )
        }

        return Result.success(
            AiFileAnalysisPlan(
                fileDisplayName = cleanName,
                normalizedMimeType = detectedMime,
                sizeBytes = file.bytes.size.toLong(),
                sha256Hex = sha256,
                extractedLocalPreview = extracted?.take(MAX_EXTRACTED_CHARS),
                perAccountStrategies = strategies,
                requiresExplicitConsent = true,
            ),
        )
    }

    /**
     * Validates explicit user consent before building an augmented prompt for external AI dispatch.
     * Fails closed if consent is absent, file digest mismatches, or any target account wasn't confirmed.
     */
    suspend fun buildConsentedPrompt(
        userPrompt: String,
        plan: AiFileAnalysisPlan,
        targetAccountIds: Set<String>,
        consent: AiFileExternalConsent?,
    ): Result<String> {
        if (consent == null || !consent.userConfirmedExternalTransmission) {
            return Result.failure(SecurityException("ERR_EXTERNAL_FILE_CONSENT_REQUIRED"))
        }
        if (consent.fileSha256Hex != plan.sha256Hex) {
            return Result.failure(SecurityException("ERR_CONSENT_FILE_MISMATCH"))
        }
        if (!consent.confirmedAccountIds.containsAll(targetAccountIds) || targetAccountIds.isEmpty()) {
            return Result.failure(SecurityException("ERR_CONSENT_ACCOUNT_MISMATCH"))
        }
        val extracted = plan.extractedLocalPreview
            ?: return Result.failure(IllegalStateException("ERR_NO_EXTRACTABLE_TEXT_FOR_PROMPT"))

        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = "AI_FILE_ANALYSIS_CONFIRMED",
                severity = "info",
                redactedSummary = "User confirmed external AI file analysis (${plan.normalizedMimeType}, ${plan.sizeBytes}B) for ${targetAccountIds.size} account(s)",
                actorScope = "feature.execution",
                createdAtMs = clockMs(),
            ),
        )

        val augmented = buildString {
            appendLine(userPrompt.trim())
            appendLine()
            appendLine("[Attached Document: ${plan.fileDisplayName} | MIME: ${plan.normalizedMimeType} | SHA-256: ${plan.sha256Hex.take(12)}]")
            appendLine(extracted)
        }
        return Result.success(augmented)
    }

    companion object {
        const val MAX_FILE_BYTES: Int = 15 * 1024 * 1024 // 15 MB hard cap
        const val MAX_EXTRACTED_CHARS: Int = 12_000

        private val ALLOWED_MIMES = setOf(
            "text/plain",
            "text/csv",
            "text/markdown",
            "application/json",
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "image/png",
            "image/jpeg",
            "image/webp",
        )

        fun sanitizeFilename(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(Regex("[^A-Za-z0-9._\\- ]"), "_").take(120)
            return cleaned.ifBlank { "attachment.bin" }
        }

        /**
         * Validates magic bytes rather than trusting filename extension alone.
         */
        fun detectSafeMime(bytes: ByteArray, declaredMime: String, filename: String): String? {
            // Reject executables / ELF / PE / APK/DEX magic immediately
            if (bytes.size >= 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                val b3 = bytes[3].toInt() and 0xFF
                if (b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46) return null // ELF
                if (b0 == 0x4D && b1 == 0x5A) return null // Windows PE/EXE
                if (b0 == 0x64 && b1 == 0x65 && b2 == 0x78 && b3 == 0x0A) return null // Android DEX
                // PDF magic: %PDF
                if (b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) return "application/pdf"
                // PNG magic
                if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "image/png"
                // JPEG magic
                if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "image/jpeg"
                // ZIP container (Office OOXML DOCX/XLSX/PPTX only if declared matches)
                if (b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04) {
                    val norm = declaredMime.lowercase().trim()
                    return if (norm in ALLOWED_MIMES && norm.startsWith("application/vnd.openxmlformats")) norm else null
                }
            }
            // Text / CSV / Markdown / JSON heuristic: reject binary NUL bytes
            val hasNul = bytes.take(4096).any { it == 0.toByte() }
            if (hasNul) return null
            val norm = declaredMime.lowercase().trim()
            if (norm in ALLOWED_MIMES && (norm.startsWith("text/") || norm == "application/json")) {
                return norm
            }
            return when {
                filename.endsWith(".csv", ignoreCase = true) -> "text/csv"
                filename.endsWith(".md", ignoreCase = true) -> "text/markdown"
                filename.endsWith(".json", ignoreCase = true) -> "application/json"
                filename.endsWith(".txt", ignoreCase = true) -> "text/plain"
                else -> null
            }
        }

        fun extractLocalTextIfPossible(bytes: ByteArray, mimeType: String): String? = when {
            mimeType.startsWith("text/") || mimeType == "application/json" ->
                bytes.toString(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            mimeType == "application/pdf" -> {
                // Lightweight local printable text extraction from uncompressed PDF text operators `( ... ) Tj`
                val raw = bytes.toString(Charsets.ISO_8859_1)
                val extracted = Regex("\\(([^()]{3,200})\\)\\s*Tj")
                    .findAll(raw)
                    .map { it.groupValues[1].replace("\\n", " ").replace("\\r", " ") }
                    .joinToString(" ")
                    .trim()
                extracted.ifEmpty { null }
            }
            else -> null
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
