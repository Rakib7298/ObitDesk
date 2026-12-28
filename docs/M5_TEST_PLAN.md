# OrbitDesk 1.0 — M5 Test Plan

## 1. Test Pyramid & Automated Coverage

| Layer | Suite / Module | Scope Covered |
| :--- | :--- | :--- |
| **Version & Contract Gate** | `scripts/verify-versions.py` | Single authoritative `version.properties` (`1.0.0`, `10000`, UniFFI `v1`) across Rust & Android |
| **Rust Core Engine** | `cargo test --workspace` + `cargo clippy -D warnings` + `cargo fmt --check` | `orbit-domain`, `orbit-diagnostics` (secret redaction), `orbit-vault-crypto` (AES-256-GCM + Argon2id), `orbit-execution` (bounded jittered backoff, order-independent idempotency key, non-fabricated comparison analysis), `orbit-uniffi` |
| **Database Schema & Migrations** | `OrbitDatabaseSchemaContractTest` (JVM) + `OrbitDatabaseMigrationTest` (AndroidTest) | 30 approved tables in `6.json`, zero raw-secret columns, foreign keys & indexes, non-destructive `MIGRATION_1_2` → `MIGRATION_5_6` |
| **M4 WebView Session Isolation** | `WebSessionIsolationSecurityTest` (16 JVM) + `MultiProfileWebViewInstrumentationTest` (3 device) + `RealProcessDeathIsolationTest` (2 device) | Fail-closed capability detection, cookie/localStorage/IndexedDB/Cache/SW isolation, real `am force-stop` cold-start cleanup |
| **M5.2 Providers & Multi-Account** | `ProviderRegistryAndMultiAccountTest` (5 JVM) | 9 provider families, honest Meta AI & Muse AI capability matrices, unlimited accounts per provider, 11-state lifecycle, Keystore vault refs, non-secret JSON export, crash recovery |
| **M5.3 Parallel AI Execution & File Analysis** | `ParallelExecutionAndFileAnalysisTest` (3 JVM) | Bounded concurrency (global=4, per-provider=2, per-account Mutex), SSE streaming, 429 `Retry-After` backoff, partial failure isolation, cancellation, magic-byte AI file validation & explicit consent gate |
| **M5.4 Collaboration & M5.5 Messaging** | `CollaborationWorkspaceSecurityTest` (3 JVM) | 5-role RBAC enforcement, SHA-256 expiring invitations, strict private vs. shared AI isolation, permitted provider filtering, offline outbox reconnect sync, idempotency deduplication, cursor pagination |
| **M5.5 Secure File Sharing** | `SecureFileSharingSecurityTest` (2 JVM) | Spoofed ELF-as-PDF & text-as-PNG blocking, oversized blocking, path-traversal filename sanitization, interrupted upload recovery, version history (`v1 → v2`), unauthorized download rejection + audit log, expiring SHA-256 share link enforcement, physical blob + metadata purge |
| **M5.6 Meetings & M5.7 AI Assistant** | `MeetingLifecycleAndSecurityTest` (2 JVM) + `AiMeetingAssistantPrivacyTest` (1 JVM) | Group meetings, waiting room, host lock, SHA-256 external invites, participant removal ban, audio-only camera block, mic/camera/screen-share permission denial fail-closed, network drop & ICE reconnect, unanimous consent gate (`0` STT calls without consent), Bangla `bn-BD` + English `en-US` STT, instant halt on withdrawal with call continuity, retention purge |
| **Static Analysis & APK Packaging** | Android Lint (all 13 modules) + `assembleDebug` + `apksigner verify` + `unzip -l` native `.so` check | Zero lint errors across all modules, `arm64-v8a/liborbit_uniffi.so` bundled, valid APK v2 signature |
