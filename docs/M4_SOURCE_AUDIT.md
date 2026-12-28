# OrbitDesk M4 — Repository Source Audit

- **Audit Date:** 2026-12-27
- **Repository:** `/data/user/0/ai.antigem/files/home/ObitDesk` (`GPL-3.0-or-later`)
- **Authoritative Version:** `1.0.0` (`versionCode=10000`, `UNIFFI_CONTRACT_VERSION=1`)

## 1. Existing Android Gradle Modules

| Module | Path | Role (M1–M3) | Impact in M4 |
| :--- | :--- | :--- | :--- |
| `:app` | `android/app/` | `com.orbitdesk.app`, `OrbitDeskApplication`, `MainActivity` (`FragmentActivity`), Compose `OrbitNavHost` (20 screens), `OrbitSettingsRepository` | Wire M4 `:platform:webview` manager, isolated session POC/diagnostics UI, and fail-closed capability banner |
| `:core:common` | `android/core/common/` | `OrbitVersionMetadata`, `OrbitDispatchers` | Reuse dispatchers for serialized session operations |
| `:core:database` | `android/core/database/` | Room `OrbitDatabase` v1 (`14 tables`, `10 FKs`, `33 indexes`, `PRAGMA foreign_keys = ON`, exported `1.json`) | Already includes `accounts`, `session_profiles`, `secret_metadata`, and `audit_events` — inspect & extend DAOs cleanly without destructive migration |
| `:core:design` | `android/core/design/` | Carbon Dark / Creamy Blue Light theme, 23 Compose components | Reuse `GlassCard`, `StatusPill`, `ErrorState`, `EmptyState` for M4 session diagnostics |
| `:core:rustbridge` | `android/core/rustbridge/` | UniFFI `0.28.3` Kotlin wrapper (`liborbit_uniffi.so`, 16KB-aligned ARM64) | Reuse `redactDiagnosticText` for all M4 diagnostic event logs |
| `:core:security` | `android/core/security/` | `OrbitKeystoreCipher`, `OrbitSecretVault`, `OrbitPinLockManager` | Preserve strict vault boundary; zero cookies/tokens in Room or plaintext prefs |
| `:platform:biometrics` | `android/platform/biometrics/` | `OrbitBiometricAuthenticator` (`BIOMETRIC_STRONG`) | Preserved untouched |
| `:platform:webview` *(New in M4)* | `android/platform/webview/` | Dedicated multi-profile WebView session isolation layer | Net-new M4 module |

## 2. SDK, Build & Dependency Configuration

- **Compile SDK:** `35`
- **Target SDK:** `35`
- **Min SDK:** `24` (Android 7.0)
- **AGP:** `8.7.3`, **Kotlin:** `2.1.0`, **KSP:** `2.1.0-1.0.29`, **Gradle:** `8.11.1`
- **AndroidX WebKit:** Not yet declared in `android/gradle/libs.versions.toml`. Will add pinned `androidx.webkit:webkit:1.18.0` (verified `minCompileSdk=33`, `minAndroidGradlePluginVersion=7.2.0`, Apache-2.0).

## 3. Existing WebView & Security Posture Inspection

- **Existing WebView Code:** None in OrbitDesk (clean slate; zero legacy `LegacyCookieVault` or `SharedPreferences` cookie hacks exist).
- **AndroidManifest & Backup (`android/app/src/main/AndroidManifest.xml`):**
  - `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `android:dataExtractionRules="@xml/data_extraction_rules"` excluding `root`, `file`, `database`, `sharedpref`, and `external` from both `cloud-backup` and `device-transfer`.
  - **Audit Verdict:** Strong baseline — no WebView profile directories or Room metadata leak via Android Auto Backup.
- **Network Security Config (`android/app/src/main/res/xml/network_security_config.xml`):**
  - `<base-config cleartextTrafficPermitted="false" />` globally; cleartext permitted strictly for `127.0.0.1` and `localhost` (loopback).
  - **Audit Verdict:** Safe for production; for M4 local HTTPS isolation testing, our test harness uses a local self-signed TLS server (`127.0.0.1`) with explicit test-only trust or loopback test harness, NEVER weakening production TLS validation (`SslErrorHandler.cancel()` enforced in production `WebViewClient`).
- **WebView Debugging (`WebView.setWebContentsDebuggingEnabled`):**
  - Not enabled anywhere; in M4 production code we explicitly keep `setWebContentsDebuggingEnabled(false)` in non-debuggable builds and never enable it silently.

## 4. Existing Account, Session & Audit Entities (`OrbitEntities.kt`)

Inspected `android/core/database/src/main/java/com/orbitdesk/core/database/entity/OrbitEntities.kt`:
- `accounts`: UUID `id`, `provider_id`, `alias`, `category`, `account_state`, timestamps.
- `session_profiles`:
  - `id` (UUID PK)
  - `account_id` (unique FK -> `accounts.id`, `ON DELETE CASCADE`)
  - `profile_handle` (unique opaque handle string)
  - `isolation_mode` (`"webview_multi_profile"`, `"official_api"`, `"disabled_unsupported"`)
  - `isolation_verified` (`Boolean`)
  - `origin_url` (`String?`)
  - `last_verified_at_ms` (`Long?`)
  - `created_at_ms`, `updated_at_ms`
- `SessionProfileDao` currently has `findByAccountId`, `upsert`, `deleteByAccountId`.
  - **Gap identified:** M4 requires reverse lookup (`findByProfileHandle`), listing all persisted profiles (`findAll`), and status/state persistence (`updateState` / `markDeleting`) for crash recovery and orphan reconciliation! We can add clean DAO queries (`findByProfileHandle`, `findAll`) without changing schema v1 columns (zero destructive migration needed!), using `isolation_mode` + `isolation_verified` + `last_verified_at_ms` + dedicated lifecycle status tracking (or non-destructive v1->v2 migration if extra persistent columns are needed — let's check whether v1->v2 migration is cleaner: adding `profile_state`, `provider_version`, `last_error_code` via an explicit tested `MIGRATION_1_2` also directly proves our non-destructive Room migration gate!).
- `audit_events`: Already exists with `event_type`, `severity`, `redacted_summary`, `actor_scope`, `created_at_ms` — maps directly to all 11 mandatory M4 redacted diagnostic events!

## 5. Dependency Injection & Lifecycle Observations

- Current DI convention: Explicit constructor injection assembled in `OrbitDeskApplication` (no Hilt/Koin reflection overhead), passing runtime interfaces cleanly into Compose screens and tests. M4 will strictly preserve this clean, explicit DI pattern.
- `MainActivity` extends `FragmentActivity` with `enableEdgeToEdge()`. WebView instances MUST NOT retain `Activity` context across configuration changes without safe detach/rebind or explicit lifecycle destruction to prevent `Activity` leaks.
