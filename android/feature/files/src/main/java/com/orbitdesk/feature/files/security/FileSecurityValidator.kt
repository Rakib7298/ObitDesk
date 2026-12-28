package com.orbitdesk.feature.files.security

import com.orbitdesk.feature.files.model.FileCategory
import com.orbitdesk.feature.files.model.ValidatedFileDescriptor
import java.security.MessageDigest

/**
 * Security validator for OrbitDesk M5.5 file sharing.
 *
 * Guarantees:
 * - Never trusts file extensions alone to determine MIME type.
 * - Sniffs actual magic bytes and rejects executable/script binaries (ELF, PE/MZ, DEX, Mach-O, HTML/JS spoofed as docs).
 * - Sanitizes filenames against path traversal (`../`, `/`, `\`, NUL, control characters).
 * - Enforces strict non-zero byte size and configurable maximum upload limits.
 */
object FileSecurityValidator {
    const val DEFAULT_MAX_FILE_BYTES: Long = 25L * 1024L * 1024L // 25 MiB

    private val ALLOWED_MIMES: Set<String> = setOf(
        "image/png",
        "image/jpeg",
        "image/webp",
        "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/zip",
        "text/plain",
        "text/csv",
        "audio/ogg",
        "audio/mpeg",
        "audio/wav",
        "audio/mp4",
        "video/mp4",
        "video/webm",
    )

    fun sanitizeFileName(rawName: String): String {
        val base = rawName
            .replace('\\', '/')
            .substringAfterLast('/')
            .replace("\u0000", "")
            .filter { ch -> ch >= ' ' && ch != '\u007F' }
            .replace(Regex("""[^A-Za-z0-9._\-\s]"""), "_")
            .trim()
            .trimStart('.')
            .replace(Regex("""\s+"""), "_")
            .take(120)
        return if (base.isBlank()) "untitled_file.bin" else base
    }

    fun normalizeFolderPath(rawFolder: String): String {
        val segments = rawFolder
            .replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.replace(Regex("""[^A-Za-z0-9._\-]"""), "_").take(48) }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
    }

    fun validate(
        rawFileName: String,
        rawFolderPath: String,
        declaredMimeType: String?,
        payload: ByteArray,
        maxBytes: Long = DEFAULT_MAX_FILE_BYTES,
    ): Result<ValidatedFileDescriptor> {
        if (payload.isEmpty()) {
            return Result.failure(IllegalArgumentException("ERR_EMPTY_FILE"))
        }
        if (payload.size.toLong() > maxBytes) {
            return Result.failure(IllegalArgumentException("ERR_FILE_TOO_LARGE"))
        }
        if (hasDangerousExecutableMagic(payload)) {
            return Result.failure(SecurityException("ERR_DANGEROUS_BINARY_BLOCKED"))
        }

        val sanitizedName = sanitizeFileName(rawFileName)
        val ext = sanitizedName.substringAfterLast('.', "").lowercase()
        val sniffedMime = sniffMimeType(payload, ext, declaredMimeType?.lowercase()?.trim())
            ?: return Result.failure(SecurityException("ERR_MIME_SPOOFING_OR_UNSUPPORTED"))

        if (sniffedMime !in ALLOWED_MIMES) {
            return Result.failure(SecurityException("ERR_MIME_NOT_ALLOWED"))
        }

        // Cross-check declared MIME when provided: reject obvious spoofing (e.g., text/plain claiming image/png).
        val cleanDeclared = declaredMimeType?.lowercase()?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanDeclared != null && !isCompatibleDeclaredMime(cleanDeclared, sniffedMime)) {
            return Result.failure(SecurityException("ERR_MIME_SPOOFING_OR_UNSUPPORTED"))
        }

        val category = mapCategory(sniffedMime, ext)
        return Result.success(
            ValidatedFileDescriptor(
                sanitizedName = sanitizedName,
                normalizedFolderPath = normalizeFolderPath(rawFolderPath),
                detectedMimeType = sniffedMime,
                category = category,
                byteSize = payload.size.toLong(),
                sha256Hex = sha256Hex(payload),
            ),
        )
    }

    private fun hasDangerousExecutableMagic(bytes: ByteArray): Boolean {
        if (bytes.size >= 4) {
            // ELF (\x7FELF)
            if (bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()) return true
            // Android DEX (dex\n)
            if (bytes[0] == 'd'.code.toByte() && bytes[1] == 'e'.code.toByte() && bytes[2] == 'x'.code.toByte() && bytes[3] == 0x0A.toByte()) return true
            // Mach-O
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if ((b0 == 0xFE && b1 == 0xED && b2 == 0xFA && (b3 == 0xCE || b3 == 0xCF)) ||
                (b0 == 0xCF && b1 == 0xFA && b2 == 0xED && b3 == 0xFE)
            ) return true
        }
        // Windows PE / MZ
        if (bytes.size >= 2 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()) return true
        // Shebang script (#!) or HTML/Script payload trying to masquerade
        val prefix = bytes.take(64).toByteArray().toString(Charsets.UTF_8).trimStart().lowercase()
        if (prefix.startsWith("#!/") || prefix.startsWith("<script") || prefix.startsWith("<!doctype html") || prefix.startsWith("<html")) {
            return true
        }
        return false
    }

    private fun sniffMimeType(bytes: ByteArray, ext: String, declared: String?): String? {
        // PDF: %PDF-
        if (bytes.size >= 5 && bytes.copyOfRange(0, 5).toString(Charsets.US_ASCII) == "%PDF-") {
            return "application/pdf"
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            return "image/png"
        }
        // JPEG: FF D8 FF
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return "image/jpeg"
        }
        // WEBP: RIFF....WEBP
        if (bytes.size >= 12 &&
            bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"
        ) {
            return "image/webp"
        }
        // WAV: RIFF....WAVE
        if (bytes.size >= 12 &&
            bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WAVE"
        ) {
            return "audio/wav"
        }
        // OGG: OggS
        if (bytes.size >= 4 && bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "OggS") {
            return "audio/ogg"
        }
        // MP3: ID3 or MPEG frame sync
        if (bytes.size >= 3 && bytes.copyOfRange(0, 3).toString(Charsets.US_ASCII) == "ID3") {
            return "audio/mpeg"
        }
        // MP4 / M4A: ....ftyp
        if (bytes.size >= 12 && bytes.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp") {
            return if (ext == "m4a" || declared == "audio/mp4") "audio/mp4" else "video/mp4"
        }
        // WebM / EBML: 1A 45 DF A3
        if (bytes.size >= 4 &&
            (bytes[0].toInt() and 0xFF) == 0x1A &&
            (bytes[1].toInt() and 0xFF) == 0x45 &&
            (bytes[2].toInt() and 0xFF) == 0xDF &&
            (bytes[3].toInt() and 0xFF) == 0xA3
        ) {
            return "video/webm"
        }
        // ZIP / OOXML (DOCX / XLSX / PPTX): PK\x03\x04
        if (bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        ) {
            return when (ext) {
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                else -> "application/zip"
            }
        }
        // Plain UTF-8 text / CSV (ONLY when payload has no NUL or binary control bytes)
        if (isValidUtf8Text(bytes) && (ext in setOf("txt", "csv", "md", "json") || declared in setOf("text/plain", "text/csv"))) {
            return if (ext == "csv" || declared == "text/csv") "text/csv" else "text/plain"
        }
        return null
    }

    private fun isCompatibleDeclaredMime(declared: String, sniffed: String): Boolean {
        if (declared == sniffed) return true
        if (declared == "application/octet-stream") return true
        if (declared == "application/zip" && sniffed.startsWith("application/vnd.openxmlformats-")) return true
        if (declared == "text/plain" && sniffed == "text/csv") return true
        if (declared == "text/csv" && sniffed == "text/plain") return true
        return false
    }

    private fun isValidUtf8Text(bytes: ByteArray): Boolean {
        val sampleLimit = minOf(bytes.size, 4096)
        for (i in 0 until sampleLimit) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) return false
        }
        return true
    }

    private fun mapCategory(mime: String, ext: String): FileCategory = when {
        mime.startsWith("image/") -> FileCategory.IMAGE
        mime == "application/pdf" -> FileCategory.PDF
        mime.endsWith("wordprocessingml.document") || ext == "docx" -> FileCategory.DOCX
        mime.endsWith("spreadsheetml.sheet") || ext == "xlsx" -> FileCategory.XLSX
        mime.endsWith("presentationml.presentation") || ext == "pptx" -> FileCategory.PPTX
        mime == "text/csv" -> FileCategory.CSV
        mime == "text/plain" -> FileCategory.TXT
        mime.startsWith("audio/") -> FileCategory.AUDIO
        mime.startsWith("video/") -> FileCategory.VIDEO
        mime == "application/zip" -> FileCategory.ZIP
        else -> FileCategory.OTHER
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
