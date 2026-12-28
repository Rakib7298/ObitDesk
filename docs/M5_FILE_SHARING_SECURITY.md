# OrbitDesk 1.0 — M5.5 Secure File Sharing Architecture & Security Baseline

## 1. Security Invariants
OrbitDesk's `:feature:files` module and `backend/supabase/` storage migrations enforce fail-closed private file sharing:
1. **Private by Default:** Every uploaded file is marked `is_private = true`, stored locally in app-private storage (`filesDir/orbit_shared_files/<workspaceId>/<fileId>/`), and mapped in Supabase to private bucket `orbitdesk-private-files` (`public = false`). Permanent public URLs are never generated.
2. **Magic-Byte MIME Verification (Never Trust Extensions):** [FileSecurityValidator.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/files/src/main/java/com/orbitdesk/feature/files/security/FileSecurityValidator.kt) inspects actual file headers (`%PDF-`, PNG, JPEG, WEBP, ZIP/OOXML, OGG, MP3, MP4, WAV, WebM, strict UTF-8 text) and blocks dangerous executable/script signatures (`ELF`, `PE/MZ`, `DEX`, `Mach-O`, `#!/`, `<script`, HTML) even when renamed `.pdf` or `.png`.
3. **Path-Traversal & Size Protection:** Strips `../`, `/`, `\`, NUL bytes, and control characters from filenames (`<= 120` chars); rejects empty files (`0 B`) and oversized files (`> 25 MiB` default, configurable).
4. **Short-Lived Signed Download URLs:** [file-sign-url/index.ts](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/functions/file-sign-url/index.ts) validates caller JWT + workspace membership (or a valid, non-expired SHA-256 share link digest) on the server and mints a short-lived signed URL capped at `<= 300s`.
5. **Hashed Expiring Share Links:** `file_permissions` stores **ONLY** `share_link_digest_sha256` + `share_link_expires_at_ms`; raw share tokens are shown once at creation and never persisted.
6. **Interrupted Upload Recovery:** Local private staging + `UploadState.INTERRUPTED` + AndroidX WorkManager [FileUploadRecoveryWorker.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/files/src/main/java/com/orbitdesk/feature/files/worker/FileUploadRecoveryWorker.kt) recover pending uploads on network reconnect or app restart.
7. **Versioning, Deletion & Audit Trail:** Supports immutable `file_versions` (`v1`, `v2`, ...), physical blob purging + DB cascade on deletion, malware-quarantine download blocking (`malware_scan_status = 'quarantined'`), retention expiry enforcement, and redacted access audit events (`FILE_UPLOADED`, `FILE_DOWNLOAD_AUTHORIZED`, `FILE_ACCESS_DENIED`, `FILE_SHARE_LINK_CREATED`, `FILE_DELETED`) without logging file contents.

## 2. Deployable Cloud Artifacts
- [002_orbitdesk_m5_files_and_storage_rls.sql](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/migrations/002_orbitdesk_m5_files_and_storage_rls.sql)
- [file-sign-url/index.ts](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/functions/file-sign-url/index.ts)

## 3. Known Limitations
- Antivirus / malware scanning hook (`malware_scan_status`) is modeled and fail-closed on `quarantined` files; actual server-side ClamAV / cloud AV scanning requires deploying an external scanner webhook on your Supabase backend.
- Live cloud signed URLs activate once you deploy the SQL migrations + Edge Function and configure Supabase project credentials; until then, files remain strictly private on-device (`LOCAL_PRIVATE_ONLY`).
