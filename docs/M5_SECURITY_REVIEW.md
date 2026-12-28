# OrbitDesk 1.0 — M5 Security & Privacy Review

- **Audit Date:** 2026-12-28
- **Scope:** Full M5 surface (`:feature:providers`, `:feature:execution`, `:feature:collaboration`, `:feature:files`, `:feature:meetings`, `:core:database` `v6`, `rust/crates/orbit-execution`, `backend/supabase/`, `:app` wiring) + preservation of M0–M4 security baseline.
- **License Verification:** `GPL-3.0-or-later`; all added dependencies (`OkHttp`, `kotlinx-serialization`, `DataStore`, `WorkManager`, LiveKit SFU architecture) are `Apache-2.0` / `MIT` compatible. `sing-box` remains **DEFERRED** (0 binaries, 0 dependencies introduced).

## 1. Automated Static & Architectural Security Audit Results

| Security Control | Verification Method | Result |
| :--- | :--- | :---: |
| **No privileged server secrets in Android APK** | `grep` for `SERVICE_ROLE_KEY`, `LIVEKIT_API_SECRET`, `service_role` in `android/` | **PASS (0 matches)** |
| **Zero raw secret columns in Room (`v6`, 30 tables)** | `OrbitDatabaseSchemaContractTest` over exported `6.json` (`api_key`, `password`, `cookie`, `access_token`, `refresh_token`, `raw_secret`, `pin_hash`, `private_key`) | **PASS (0 matches)** |
| **Android Keystore AES-256-GCM vault for account credentials** | `KeystoreAccountCredentialStore` stores only opaque `credential_secret_id` in Room | **PASS** |
| **Zero Gemini API key in URL query string** | `grep` for `?key=` in `android/feature/`; `GeminiProviderAdapter` uses `x-goog-api-key` header only | **PASS (0 matches)** |
| **No TLS bypass (`SslErrorHandler.proceed()`)** | `grep` for `.proceed(` across `android/` | **PASS (0 matches)** |
| **Cleartext traffic blocked globally** | `android/app/src/main/res/xml/network_security_config.xml` (`cleartextTrafficPermitted="false"`, loopback-only exception) | **PASS** |
| **Backup & device transfer exclusion** | `AndroidManifest.xml` (`allowBackup="false"`, `fullBackupContent="false"`) + `data_extraction_rules.xml` excluding all domains | **PASS** |
| **No unconditional WebView debugging** | `grep` for `setWebContentsDebuggingEnabled(true)` across `android/` | **PASS (0 matches)** |
| **M4 WebView Multi-Profile Isolation preserved** | `WebSessionIsolationSecurityTest` (`16/16`) + hardware-verified M4 release gate (`PASS WITH NON-BLOCKING FINDINGS`) | **PASS** |
| **RBAC + Server-Side PostgreSQL RLS** | `WorkspaceRbacPolicy` mirrored in `backend/supabase/migrations/001..003` + server-only Deno Edge Functions | **PASS** |
| **Hashed one-time tokens (Invites & File Share Links)** | `workspace_invitations`, `file_permissions`, `meeting_invitations` persist ONLY SHA-256 digests | **PASS** |
| **Strict Private vs. Shared AI Isolation** | `createPrivateAiConversation` enforces `workspace_id = NULL` & `private_owner_only`; DB constraint + domain check | **PASS** |
| **Magic-Byte File Validation & Private Storage** | `FileSecurityValidator` blocks ELF/PE/DEX/Mach-O/HTML-script spoofing, path traversal (`../`), and oversized files; `public = false` bucket; `<= 300s` signed URLs | **PASS** |
| **Meeting Recording & AI Consent Gate** | `recordingEnabled = false` and `transcriptionEnabled = false` by default; requires unanimous active participant consent; instant halt on withdrawal (`0` bytes sent to STT without consent) | **PASS** |
| **No `sing-box` introduced in M5** | `grep` across Gradle, `android/`, and `rust/` | **PASS (0 matches)** |

## 2. Findings Summary
- **Critical:** `0`
- **High:** `0`
- **Medium:** `0`
- **Low / Informational:**
  1. **`INFO-M5-01` (`:app` Lint Warnings):** `:app:lintDebug` reports `0 errors` and `60` non-blocking warnings (primarily AGP/library update suggestions and one deprecated `Icons.Outlined.CompareArrows` reference). All 12 core/feature/platform library modules have **0 errors, 0 warnings**.
  2. **`INFO-M5-02` (Cloud Provisioning Pending):** Live Supabase RLS enforcement, private cloud bucket signed URLs, antivirus scanning webhook, and LiveKit SFU media encryption activate once the user provisions Supabase + LiveKit credentials and deploys `backend/supabase/`. All unconfigured paths fail closed truthfully without faking connections.
  3. **`INFO-M5-03` (Device Instrumentation on Room `v6`):** Room `v1 → v6` migration contract is verified by exported schemas (`1.json`–`6.json`) and `OrbitDatabaseSchemaContractTest`; running `OrbitDatabaseMigrationTest` on physical hardware is recommended once the user installs the updated test APK.
